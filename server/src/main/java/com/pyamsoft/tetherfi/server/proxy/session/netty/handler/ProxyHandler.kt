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
import kotlinx.coroutines.CoroutineScope

internal abstract class ProxyHandler
internal constructor(
    protected val isDebug: Boolean,
    protected val scope: CoroutineScope,
    protected val serverSocketTimeout: ServerSocketTimeout,
    protected val dispatchers: AppDispatchers,
) : ChannelInboundHandlerAdapter() {

  @Volatile private var channelId = ""
  @Volatile private var attached = false
  @Volatile private var closeOnWriteFailureListener: ChannelFutureListener? = null

  private fun ensureActivated(ctx: ChannelHandlerContext) {
    if (!attached) {
      attached = true
      ctx.attachIdleStateHandler(serverSocketTimeout)
    }

    onChannelActive(ctx)
  }

  protected fun applyChannelId(block: () -> String) {
    if (channelId.isBlank()) {
      channelId = block()
    }
  }

  @CheckResult
  protected fun getChannelId(): String {
    return channelId
  }

  protected fun setChannelId(id: String) {
    channelId = id
  }

  /**
   * Re-use the same write failure listener instead of attaching a new one for every single write
   * attempt
   */
  protected fun ChannelFuture.closeOnWriteFailure(ctx: ChannelHandlerContext): ChannelFuture {
    val self = this

    val listener =
        closeOnWriteFailureListener
            ?: ChannelFutureListener { future ->
              if (!future.isSuccess) {
                Timber.e(future.cause()) {
                  "(${getChannelId()}) Write failed, close"
                }
                ctx.flushAndClose()
              }
            }
                .also { closeOnWriteFailureListener = it }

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
      channelId = ""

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
    private const val CONNECTION_RESET_MESSAGE = "Connection reset by peer"

    @JvmStatic protected val VALID_PORT_RANGE = 1..65535

    @JvmStatic
    @CheckResult
    protected fun isBlockedLocalAddress(
        localAddress: InetAddress,
        remoteAddress: InetAddress,
    ): Boolean {
      //  Destination can not target localhost
      if (remoteAddress.isBlockedLocalDestination()) {
        return true
      }

      // Destination can not target the hotspot host itself
      if (isConnectedToHotspotHost(localAddress, remoteAddress)) {
        return true
      }

      // TODO(Peter): Do we want to check hostnames here?
      //              Is there ever a situation where a client could be assigned a host name
      //              No? since we are just dealing with DNS
      //              Do we really care that much?
      return false
    }

    @JvmStatic
    @CheckResult
    protected fun isBlockedLocalAddress(localAddress: InetAddress, dstHostOrIp: String): Boolean {
      val remoteAddress: InetAddress? = NetUtil.createInetAddressFromIpAddressString(dstHostOrIp)
      return remoteAddress != null && isBlockedLocalAddress(localAddress, remoteAddress)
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
