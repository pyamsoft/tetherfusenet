/*
 * Copyright 2026 pyamsoft
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at:
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

@file:LintIgnoreTooManyFunctions

package com.pyamsoft.tetherfi.server.proxy.session.netty.handler

import androidx.annotation.CheckResult
import com.pyamsoft.pydroid.core.LintIgnoreTooManyFunctions
import com.pyamsoft.pydroid.util.AppDispatchers
import com.pyamsoft.tetherfi.core.Timber
import com.pyamsoft.tetherfi.server.ServerSocketTimeout
import com.pyamsoft.tetherfi.server.clients.TetherClient
import com.pyamsoft.tetherfi.server.isIpAddress
import io.netty.channel.Channel
import io.netty.channel.ChannelFuture
import io.netty.channel.ChannelFutureListener
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.util.AttributeKey
import io.netty.util.NetUtil
import io.netty.util.ReferenceCountUtil
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope

internal abstract class ProxyHandler
internal constructor(
    protected val isDebug: Boolean,
    protected val scope: CoroutineScope,
    protected val serverSocketTimeout: ServerSocketTimeout,
    protected val dispatchers: AppDispatchers,
) : ChannelInboundHandlerAdapter() {

  private val channelId = AtomicReference<String>(null)
  private val attached = AtomicBoolean(false)
  private val closeOnWriteFailureListener = AtomicReference<ChannelFutureListener>(null)

  private fun ensureActivated(ctx: ChannelHandlerContext) {
    if (attached.compareAndSet(false, true)) {
      ctx.attachIdleStateHandler(serverSocketTimeout)
    }

    onChannelActive(ctx)
  }

  private fun ensureChannelIdAtLeast(id: String): String {
    return channelId.updateAndGet { if (it.isNullOrBlank()) id else it }
  }

  private fun ensureChannelIdAtLeast(block: () -> String): String {
    return channelId.updateAndGet { if (it.isNullOrBlank()) block() else it }
  }

  protected fun applyChannelId(block: () -> String) {
    ensureChannelIdAtLeast(block)
  }

  @CheckResult
  protected fun getChannelId(): String {
    return ensureChannelIdAtLeast(NO_CHANNEL_ID)
  }

  protected fun setChannelId(id: String) {
    ensureChannelIdAtLeast(id)
  }

  /**
   * Re-use the same write failure listener instead of attaching a new one for every single write
   * attempt
   */
  protected fun ChannelFuture.closeOnWriteFailure(ctx: ChannelHandlerContext): ChannelFuture {
    val self = this

    val listener = closeOnWriteFailureListener.updateAndGet { prev ->
      if (prev == null) {
        return@updateAndGet ChannelFutureListener { future ->
          if (!future.isSuccess) {
            Timber.e(future.cause()) {
              "(${getChannelId()}) Write failed, close"
            }
            ctx.flushAndClose()
          }
        }
      }

      return@updateAndGet prev
    }

    return self.addListener(listener)
  }

  protected fun closeChannels(ctx: ChannelHandlerContext) {
    onCloseChannels(ctx)

    val channel = ctx.channel()
    channel.apply { attr(CLIENT).set(null) }

    channel.flushAndClose()
  }

  final override fun handlerAdded(ctx: ChannelHandlerContext) {
    try {
      // We were added to an already active pipeline
      if (ctx.channel().isActive) {
        ensureActivated(ctx)
      }
    } finally {
      super.handlerAdded(ctx)
    }
  }

  final override fun channelActive(ctx: ChannelHandlerContext) {
    try {
      ensureActivated(ctx)
    } finally {
      super.channelActive(ctx)
    }
  }

  final override fun userEventTriggered(ctx: ChannelHandlerContext, evt: Any) {
    try {
      val channelId = getChannelId()

      ctx.handleIdleState(evt) {
        Timber.d { "(${channelId}): Close channel after idle timeout" }
        closeChannels(ctx)
      }
    } finally {
      super.userEventTriggered(ctx, evt)
    }
  }

  final override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
    try {
      val channelId = getChannelId()
      var log = true

      // We don't care to log connection reset, they happen all the time
      if (cause is IOException) {
        if (cause.message == CONNECTION_RESET_MESSAGE) {
          log = false
        }
      }

      if (log) {
        Timber.e(cause) { "($channelId): Exception caught! Close channel" }
      }
    } finally {
      closeChannels(ctx)
    }
  }

  final override fun channelInactive(ctx: ChannelHandlerContext) {
    try {
      val channelId = getChannelId()

      Timber.d { "($channelId): Inactive! Close channel" }
      closeChannels(ctx)
    } finally {

      // Reset channel ID after inactive
      channelId.set(null)

      super.channelInactive(ctx)
    }
  }

  protected open fun onCloseChannels(ctx: ChannelHandlerContext) {}

  protected open fun onChannelActive(ctx: ChannelHandlerContext) {}

  protected abstract fun sendErrorAndClose(ctx: ChannelHandlerContext, msg: Any)

  /**
   * Drop any traffic we are not expecting to see
   *
   * We do NOT want to close the connection or it will actually kill legit clients just drop to
   * ignore the random traffic
   */
  protected fun dropPacket(msg: Any) {
    ReferenceCountUtil.release(msg)
  }

  companion object {

    private const val NO_CHANNEL_ID = "CHANNEL-UNKNOWN"
    private const val BYTES_SIZE_IPV4: Int = 4
    private const val BYTES_SIZE_IPV6: Int = 16

    private const val CONNECTION_RESET_MESSAGE = "Connection reset by peer"

    private const val IPV4_LOCALHOST_BYTE_IDENTIFIER = 127.toByte()
    private val IPV6_LOCALHOST_BYTE_ARRAY =
        byteArrayOf(
            // First four
            0,
            0,
            0,
            0,
            // Second four
            0,
            0,
            0,
            0,
            // third four
            0,
            0,
            0,
            0,
            // blah blah blah 1 right?
            0,
            0,
            0,
            1,
        )

    @JvmStatic protected val VALID_PORT_RANGE = 1..65535

    @CheckResult
    private fun isByteAddressLocalhostAddress(bytes: ByteArray): Boolean {
      if (bytes.contentEquals(NetUtil.LOCALHOST4.address)) {
        return true
      }

      if (bytes.contentEquals(NetUtil.LOCALHOST6.address)) {
        return true
      }

      return when (bytes.size) {
        // IPv4 - is this a 127.X.X.X
        BYTES_SIZE_IPV4 -> bytes[0] == IPV4_LOCALHOST_BYTE_IDENTIFIER
        // IPv6 - is this ::1 (covered by the if statement but just in case this logic changes in
        // the future?)
        BYTES_SIZE_IPV6 -> bytes.contentEquals(IPV6_LOCALHOST_BYTE_ARRAY)
        // What the fuck lol
        else -> false
      }
    }

    /** Block localhost and localdomain addressing */
    @CheckResult
    private fun isLocalBlockedAddress(ipLiteral: String): Boolean {
      val bytes = NetUtil.createByteArrayFromIpAddressString(ipLiteral)
      if (bytes == null) {
        // Was not a valid ip address
        Timber.w { "Not a valid IP address: $ipLiteral" }
        return false
      }

      // Fast compare
      if (isByteAddressLocalhostAddress(bytes)) {
        return true
      }

      // Otherwise slower compare
      // NON-BLOCKING :)
      val address = InetAddress.getByAddress(bytes)

      return isBlockedLocalAddress(address)
    }

    /** No loopback, no wildcard */
    @JvmStatic
    @CheckResult
    protected fun isBlockedLocalAddress(address: InetAddress): Boolean {
      return address.isBlockedLocalDestination()
    }

    /** Sending traffic to the localhost is NOT a valid destination */
    @JvmStatic
    @CheckResult
    protected fun isBlockedLocalAddress(hostOrIp: String): Boolean {
      // Reject "localhost"
      if (hostOrIp.equals("localhost", ignoreCase = true)) {
        return true
      }

      // Reject ".localdomain"
      if (hostOrIp.equals("localhost.localdomain", ignoreCase = true)) {
        return true
      }

      // Only check IP literals — hostname DNS resolution happens inside Netty at connect time
      val isLiteralIpAddress = isIpAddress(hostOrIp)
      if (isLiteralIpAddress) {
        return isLocalBlockedAddress(hostOrIp)
      }

      // TODO(Peter): Do we want to check hostnames here?
      //              Is there ever a situation where a client could be assigned a host name
      //              No? since we are just dealing with DNS
      //              Do we really care that much?
      return false
    }

    @JvmStatic
    @CheckResult
    protected fun getTetherClient(ctx: ChannelHandlerContext): TetherClient? {
      return ctx.channel().attr(CLIENT).get()
    }

    @JvmStatic
    private val CLIENT: AttributeKey<TetherClient> =
        AttributeKey.newInstance("${ProxyHandler::class.simpleName}-CLIENT")

    @JvmStatic
    protected fun applyChannelAttributes(
        channel: Channel,
        client: TetherClient,
    ) {
      channel.apply { attr(CLIENT).set(client) }
    }
  }
}
