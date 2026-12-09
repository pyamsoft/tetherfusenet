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
import com.pyamsoft.tetherfi.server.clients.BlockedClients
import com.pyamsoft.tetherfi.server.proxy.session.address
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.HandlerFactory
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.ProxyHandler
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.flushAndClose
import com.pyamsoft.tetherfi.server.proxy.session.port
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.socket.DatagramPacket
import io.netty.util.ReferenceCountUtil
import kotlinx.coroutines.CoroutineScope

internal class UdpUpstreamHandler
private constructor(
    isDebug: Boolean,
    scope: CoroutineScope,
    serverSocketTimeout: ServerSocketTimeout,
    private val blockedClients: BlockedClients,
    dispatchers: AppDispatchers,
) :
    ProxyHandler(
        isDebug = isDebug,
        scope = scope,
        dispatchers = dispatchers,
        serverSocketTimeout = serverSocketTimeout,
    ) {

  private fun handleUpstreamPacket(
      ctx: ChannelHandlerContext,
      msg: DatagramPacket,
      channelId: String,
  ) {
    val association = UdpAssociation.from(ctx)
    if (association == null) {
      Timber.w { "(${channelId}) DROP: No association for upstream packet" }
      sendErrorAndClose(ctx, msg)
      return
    }

    val sender = msg.sender()
    if (sender == null) {
      Timber.w { "(${channelId}) DROP: Null sender in upstream packet" }
      sendErrorAndClose(ctx, msg)
      return
    }

    val backToClient = association.getClientAddress()
    if (backToClient == null) {
      Timber.w { "(${channelId}) DROP: Upstream packet before client sent anything: $sender" }
      sendErrorAndClose(ctx, msg)
      return
    }

    // The client only ever talks to the relay socket, never the upstream socket
    if (sender.address == association.controlAddress()) {
      Timber.w { "(${channelId}) DROP: Spoof packet received? Claim from ${sender.address}" }
      sendErrorAndClose(ctx, msg)
      return
    }

    if (blockedClients.isBlocked(association.client)) {
      Timber.w { "(${channelId}) DROP: client was blocked: ${association.client}" }
      sendErrorAndClose(ctx, msg)
      return
    }

    // This copies the bytes out of the retained content
    // Msg creation point, response.refCount = 1
    val response =
        UDP.wrap(
            alloc = ctx.alloc(),
            sender = sender,
            content = msg.content(),
        )

    // At this point, the original message content is copied into response
    // we can free the original message
    ReferenceCountUtil.release(msg)

    // This is from Internet back to Proxy
    association.addBytesInbound(response.readableBytes())

    // Write here claims the msg
    association.writeAndFlushClient(DatagramPacket(response, backToClient)).closeOnWriteFailure(ctx)
  }

  override fun onCloseChannels(ctx: ChannelHandlerContext) {
    UdpAssociation.from(ctx)?.detachFrom(ctx)
    ctx.flushAndClose()
  }

  override fun sendErrorAndClose(ctx: ChannelHandlerContext, msg: Any) {
    closeChannels(ctx)

    // Release the message
    ReferenceCountUtil.release(msg)
  }

  override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
    // Inbound point, msg.refCount = 1

    applyChannelId {
      val local = ctx.channel().localAddress()
      return@applyChannelId "UDP-UPSTREAM-${local.address}:${local.port}"
    }
    val channelId = getChannelId()

    if (msg is DatagramPacket) {
      handleUpstreamPacket(ctx, msg, channelId)
    } else {
      Timber.w { "(${channelId}): Invalid message seen: $msg" }

      // Message is passed on, no release needed
      super.channelRead(ctx, msg)
    }
  }

  companion object {

    @JvmStatic
    @CheckResult
    fun factory(
        isDebug: Boolean,
        scope: CoroutineScope,
        blockedClients: BlockedClients,
        serverSocketTimeout: ServerSocketTimeout,
        dispatchers: AppDispatchers,
    ): HandlerFactory<Unit> {
      return {
        UdpUpstreamHandler(
            isDebug = isDebug,
            scope = scope,
            blockedClients = blockedClients,
            serverSocketTimeout = serverSocketTimeout,
            dispatchers = dispatchers,
        )
      }
    }
  }
}
