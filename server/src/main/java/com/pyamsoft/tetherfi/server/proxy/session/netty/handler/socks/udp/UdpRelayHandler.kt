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

package com.pyamsoft.tetherfi.server.proxy.session.netty.handler.socks.udp

import androidx.annotation.CheckResult
import com.pyamsoft.pydroid.util.AppDispatchers
import com.pyamsoft.tetherfi.core.Timber
import com.pyamsoft.tetherfi.server.ServerSocketTimeout
import com.pyamsoft.tetherfi.server.clients.AllowedClients
import com.pyamsoft.tetherfi.server.clients.BlockedClients
import com.pyamsoft.tetherfi.server.clients.ByteTransferReport
import com.pyamsoft.tetherfi.server.proxy.session.address
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.HandlerFactory
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.ProxyHandler
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.flushAndClose
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.zeroOrAmountAsLong
import com.pyamsoft.tetherfi.server.proxy.session.port
import io.netty.buffer.ByteBuf
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.socket.DatagramPacket
import io.netty.util.AttributeKey
import io.netty.util.ReferenceCountUtil
import java.net.InetSocketAddress
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class UdpRelayHandler
private constructor(
    isDebug: Boolean,
    scope: CoroutineScope,
    serverSocketTimeout: ServerSocketTimeout,
    private val allowedClients: AllowedClients,
    private val blockedClients: BlockedClients,
    dispatchers: AppDispatchers,
) :
    ProxyHandler(
        isDebug = isDebug,
        scope = scope,
        dispatchers = dispatchers,
        serverSocketTimeout = serverSocketTimeout,
    ) {

  private var byteCountJob: Job? = null

  private val destinationQueue =
      UdpDestinationQueue.create(
          scope = scope,
          dispatchers = dispatchers,
      )

  @CheckResult
  private fun getChannelTag(ctx: ChannelHandlerContext): String? {
    return ctx.channel().attr(TAG).get()
  }

  private fun setChannelTag(ctx: ChannelHandlerContext, tag: String) {
    ctx.channel().attr(TAG).set(tag)
  }

  private fun unwrapUdpRequest(
      ctx: ChannelHandlerContext,
      channelId: String,
      msg: DatagramPacket,
      association: UdpAssociation,
  ) {
    UDP.unwrap(
        channelId = channelId,
        msg = msg,
        onError = { sendErrorAndClose(ctx, it) },
        onUnwrapped = { retainedData, hostName, port ->
          destinationQueue.enqueue(
              ctx = ctx,
              channelId = channelId,
              data = retainedData,
              hostName = hostName,
              port = port,
              onFailed = { sendErrorAndClose(ctx, it) },
              onReady = { data, destination ->
                sendUdpToInternet(ctx, channelId, data, destination, association)
              },
          )
        },
    )
  }

  private fun sendUdpToInternet(
      ctx: ChannelHandlerContext,
      channelId: String,
      retainedData: ByteBuf,
      destination: InetSocketAddress,
      association: UdpAssociation,
  ) {
    if (isBlockedLocalAddress(destination.address)) {
      Timber.w { "($channelId) DROP: Blocked local address: $destination" }
      sendErrorAndClose(ctx, retainedData)
      return
    }

    val tag = "UDP-RELAY-${destination.address}:${destination.port}"

    // Replace the channel ID here now that we have evaluated the real upstream
    setChannelTag(ctx, tag)
    setChannelId(tag)

    // If the client is blocked we do not process any input
    if (blockedClients.isBlocked(association.client)) {
      Timber.w { "($channelId) DROP: client was blocked: ${association.client}" }
      sendErrorAndClose(ctx, retainedData)
      return
    }

    // This is from Proxy out to Internet
    association.addBytesOutbound(retainedData.readableBytes())

    // Write here claims the msg
    association
        .writeAndFlushUpstream(DatagramPacket(retainedData, destination))
        .closeOnWriteFailure(ctx)
  }

  private fun ensureChannelTag(ctx: ChannelHandlerContext) {
    applyChannelId {
      val id = getChannelTag(ctx)
      if (id == null) {
        val local = ctx.channel().localAddress()
        return@applyChannelId "UDP-RELAY-${local.address}:${local.port}"
      }

      return@applyChannelId id
    }
  }

  private fun produceByteReport(association: UdpAssociation) {
    val inboundCount = association.resetBytesInbound()
    val outboundCount = association.resetBytesOutbound()

    if (inboundCount > 0 || outboundCount > 0) {
      allowedClients.seen(association.client)
    }

    allowedClients.reportTransfer(
        client = association.client,
        report =
            ByteTransferReport(
                // TODO can we avoid the cast to long
                internetToProxy = inboundCount.zeroOrAmountAsLong(),
                proxyToInternet = outboundCount.zeroOrAmountAsLong(),
            ),
    )
  }

  private fun handleUdpMessage(ctx: ChannelHandlerContext, msg: DatagramPacket, channelId: String) {
    val association = UdpAssociation.from(ctx.channel())
    if (association == null) {
      Timber.w { "(${channelId}) DROP: No association for relay packet" }
      sendErrorAndClose(ctx, msg)
      return
    }

    val sender = msg.sender()
    if (sender == null) {
      Timber.w { "(${channelId}) DROP: Null sender in packet" }
      sendErrorAndClose(ctx, msg)
      return
    }

    // Validate that the IP ADDRESS of the client and sender are the same
    val tcpControlClient = association.controlAddress()
    if (tcpControlClient != sender.address) {
      Timber.w {
        "(${channelId}) DROP: Sender did not match expected=$tcpControlClient sender=${sender.address}"
      }
      sendErrorAndClose(ctx, msg)
      return
    }

    association.assignBackToClientAddress(sender)

    unwrapUdpRequest(ctx, channelId, msg, association)
  }

  override fun onCloseChannels(ctx: ChannelHandlerContext) {
    // Cancel the report looping job
    byteCountJob?.cancel()
    byteCountJob = null

    // One last report before we close
    UdpAssociation.from(ctx.channel())?.also { assoc ->
      produceByteReport(assoc)

      assoc.detachFrom(ctx)
    }

    // Clear the queue, we are done
    destinationQueue.clear()

    ctx.channel().attr(TAG).set(null)

    ctx.flushAndClose()
  }

  override fun onChannelActive(ctx: ChannelHandlerContext) {
    byteCountJob?.cancel()
    byteCountJob =
        scope.launch(context = dispatchers.io) {
          while (isActive) {
            // Don't report too often
            delay(10.seconds)

            // The association is attached right after bind, which can be after activation
            UdpAssociation.from(ctx.channel())?.also { produceByteReport(it) }
          }
        }
  }

  override fun sendErrorAndClose(ctx: ChannelHandlerContext, msg: Any) {
    closeChannels(ctx)

    // Release the message
    ReferenceCountUtil.release(msg)
  }

  override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
    // Inbound point, msg.refCount = 1

    ensureChannelTag(ctx)
    val channelId = getChannelId()

    if (msg is DatagramPacket) {
      handleUdpMessage(ctx, msg, channelId)
    } else {
      Timber.w { "(${channelId}): Invalid message seen: $msg" }

      // Message is passed on, no release needed
      super.channelRead(ctx, msg)
    }
  }

  companion object {
    @JvmStatic
    private val TAG: AttributeKey<String> =
        AttributeKey.newInstance("${UdpRelayHandler::class.simpleName}-ID")

    @JvmStatic
    @CheckResult
    fun factory(
        isDebug: Boolean,
        scope: CoroutineScope,
        allowedClients: AllowedClients,
        blockedClients: BlockedClients,
        serverSocketTimeout: ServerSocketTimeout,
        dispatchers: AppDispatchers,
    ): HandlerFactory<Unit> {
      return {
        UdpRelayHandler(
            isDebug = isDebug,
            scope = scope,
            allowedClients = allowedClients,
            blockedClients = blockedClients,
            serverSocketTimeout = serverSocketTimeout,
            dispatchers = dispatchers,
        )
      }
    }
  }
}
