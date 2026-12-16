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

package com.pyamsoft.tetherfi.server.proxy.session.netty.handler.socks

import androidx.annotation.CheckResult
import com.pyamsoft.pydroid.core.LintIgnoreLongMethod
import com.pyamsoft.pydroid.core.LintIgnoreTooGenericExceptionCaught
import com.pyamsoft.pydroid.core.LintIgnoreTooManyFunctions
import com.pyamsoft.pydroid.core.cast
import com.pyamsoft.pydroid.util.AppDispatchers
import com.pyamsoft.tetherfi.core.Timber
import com.pyamsoft.tetherfi.server.ServerSocketTimeout
import com.pyamsoft.tetherfi.server.clients.AllowedClients
import com.pyamsoft.tetherfi.server.clients.BlockedClients
import com.pyamsoft.tetherfi.server.clients.TetherClient
import com.pyamsoft.tetherfi.server.proxy.session.address
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.HandlerFactory
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.applyBandwidthLimitFor
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.channel.ChannelCreator
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.channel.UdpChannelCreators
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.dropHandler
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.flushAndClose
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.runInEventLoop
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.socks.udp.UdpAssociation
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.socks.udp.UdpRelayHandler
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.socks.udp.UdpUpstreamHandler
import com.pyamsoft.tetherfi.server.proxy.session.port
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelPipeline
import io.netty.handler.codec.socksx.v5.DefaultSocks5CommandResponse
import io.netty.handler.codec.socksx.v5.DefaultSocks5InitialResponse
import io.netty.handler.codec.socksx.v5.Socks5AuthMethod
import io.netty.handler.codec.socksx.v5.Socks5CommandRequest
import io.netty.handler.codec.socksx.v5.Socks5CommandRequestDecoder
import io.netty.handler.codec.socksx.v5.Socks5CommandResponse
import io.netty.handler.codec.socksx.v5.Socks5CommandStatus
import io.netty.handler.codec.socksx.v5.Socks5CommandType
import io.netty.handler.codec.socksx.v5.Socks5InitialRequest
import io.netty.handler.codec.socksx.v5.Socks5InitialRequestDecoder
import io.netty.handler.codec.socksx.v5.Socks5Message
import io.netty.handler.logging.LogLevel
import io.netty.handler.logging.LoggingHandler
import io.netty.util.ReferenceCountUtil
import java.net.InetSocketAddress
import java.net.SocketAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class Socks5ProxyHandler
internal constructor(
    isDebug: Boolean,
    scope: CoroutineScope,
    tcpSocketCreator: ChannelCreator,
    serverSocketTimeout: ServerSocketTimeout,
    private val allowedClients: AllowedClients,
    private val blockedClients: BlockedClients,
    private val udpSocketCreators: UdpChannelCreators,
    dispatchers: AppDispatchers,
) :
    SocksProxyHandler<Socks5CommandRequest>(
        isDebug = isDebug,
        scope = scope,
        allowedClients = allowedClients,
        blockedClients = blockedClients,
        tcpSocketCreator = tcpSocketCreator,
        serverSocketTimeout = serverSocketTimeout,
        dispatchers = dispatchers,
    ) {

  private val udpRelayHandlerFactory =
      UdpRelayHandler.factory(
          isDebug = isDebug,
          scope = scope,
          allowedClients = allowedClients,
          blockedClients = blockedClients,
          serverSocketTimeout = serverSocketTimeout,
          dispatchers = dispatchers,
      )

  private val udpUpstreamHandlerFactory =
      UdpUpstreamHandler.factory(
          isDebug = isDebug,
          scope = scope,
          blockedClients = blockedClients,
          serverSocketTimeout = serverSocketTimeout,
          dispatchers = dispatchers,
      )

  @CheckResult
  private fun createSOCKS5CommandErrorResponse(msg: Socks5CommandRequest): Socks5CommandResponse {
    return DefaultSocks5CommandResponse(
        Socks5CommandStatus.COMMAND_UNSUPPORTED,
        msg.dstAddrType(),
    )
  }

  @CheckResult
  private fun createSOCKS5CommandFailureResponse(msg: Socks5CommandRequest): Socks5CommandResponse {
    return DefaultSocks5CommandResponse(
        Socks5CommandStatus.FAILURE,
        msg.dstAddrType(),
    )
  }

  private fun handleSocks5InitialRequest(ctx: ChannelHandlerContext, msg: Socks5InitialRequest) {
    // According to SOCKS spec, the client must claim it supports NO_AUTH
    // if it does not, we must fail
    if (!msg.authMethods().contains(Socks5AuthMethod.NO_AUTH)) {
      Timber.w { "SOCKS5 client did not offer NO_AUTH, methods=${msg.authMethods()}" }

      // Write the response and then close channel once we are done
      val resp = DefaultSocks5InitialResponse(Socks5AuthMethod.UNACCEPTED)
      ctx.writeAndFlush(resp).addListener { closeChannels(ctx) }

      // Mark the message as done
      ReferenceCountUtil.release(msg)
      return
    }

    val doorsOpen = DefaultSocks5InitialResponse(Socks5AuthMethod.NO_AUTH)
    ctx.writeAndFlush(doorsOpen)

    // Now that the initial decoder has self-removed, add the command decoder
    ctx.pipeline().addBefore(ctx.name(), null, Socks5CommandRequestDecoder())

    // Mark message as done
    ReferenceCountUtil.release(msg)
  }

  @LintIgnoreLongMethod
  private fun handleSocksUdpAssociateRequest(
      ctx: ChannelHandlerContext,
      channelId: String,
      msg: Socks5CommandRequest,
  ) {
    val tag = "${msg.version()}-UDP_ASSOC"

    val serverChannel = ctx.channel()

    val tcpControlAddress = serverChannel.remoteAddress().cast<InetSocketAddress>()
    if (tcpControlAddress == null) {
      Timber.w { "($channelId) DROP: $tag client remote==null" }
      sendFailureAndClose(ctx, msg)
      return
    }

    val boundAddress = serverChannel.localAddress()
    val serverAddress = boundAddress.cast<InetSocketAddress>()
    if (serverAddress == null) {
      Timber.w { "($channelId) DROP: $tag server local==null" }
      sendFailureAndClose(ctx, msg)
      return
    }

    val client = getTetherClient(ctx)
    if (client == null) {
      Timber.w { "($channelId) DROP: $tag TetherClient is NULL" }
      sendFailureAndClose(ctx, msg)
      return
    }

    // If the client is blocked we do not process any input
    if (blockedClients.isBlocked(client)) {
      Timber.w { "($channelId) DROP: $tag client was blocked: $client" }
      sendFailureAndClose(ctx, msg)
      return
    }

    scope.launch(context = dispatchers.io) { allowedClients.seen(client) }

    // Both sockets MUST listen on all addresses: upstream replies arrive on the preferred network's
    // interface, not the hotspot address the proxy is reached on.
    Timber.d { "(${channelId}) $tag Register UDP for TCP control $tcpControlAddress" }
    val eventLoop = ctx.channel().eventLoop()

    val upstreamControl =
        udpSocketCreators.upstream.bind(eventLoop) { ch ->
          val pipeline = ch.pipeline()

          if (isDebug) {
            pipeline.addFirst(LoggingHandler(LogLevel.DEBUG))
          }

          // Read from the REMOTE and send back to the CLIENT
          pipeline.addLast(udpUpstreamHandlerFactory.create(Unit))
        }

    val udpControl =
        udpSocketCreators.client.bind(eventLoop) { ch ->
          val pipeline = ch.pipeline()

          if (isDebug) {
            pipeline.addFirst(LoggingHandler(LogLevel.DEBUG))
          }

          // Bandwidth limiter
          pipeline.applyBandwidthLimitFor(client)

          // Read from the CLIENT and send out the upstream
          pipeline.addLast(udpRelayHandlerFactory.create(Unit))
        }

    val udpRelay = udpControl.channel()
    val udpUpstream = upstreamControl.channel()

    // When any socket of the association closes, close the others
    serverChannel.closeFuture().addListener { udpRelay.flushAndClose() }
    udpRelay.closeFuture().addListener {
      serverChannel.flushAndClose()
      udpUpstream.flushAndClose()
    }
    udpUpstream.closeFuture().addListener { udpRelay.flushAndClose() }

    val udpAssoc =
        UdpAssociation(
            serverAddress = serverAddress,
            client = client,
            tcpControlAddress = tcpControlAddress,
            clientChannel = udpRelay,
            upstreamChannel = udpUpstream,
        )

    udpAssoc.attach()

    // Retain a copy through listener connection
    val retained = ReferenceCountUtil.retain(msg)

    // Release original message
    ReferenceCountUtil.release(msg)

    udpControl.addListener { relayFuture ->
      upstreamControl.addListener { upstreamFuture ->
        // Both sockets are bound, move back to the receive side context and adjust the pipeline.
        try {
          ctx.executor().runInEventLoop {
            handleSocks5UDPAssocRelay(
                ctx = ctx,
                channelId = channelId,
                tag = tag,
                bindFailure = relayFuture.cause() ?: upstreamFuture.cause(),
                serverAddress = serverAddress,
                boundAddress = boundAddress,
                udpRelay = udpRelay,
                retained = retained,
            )
          }
        } catch (@LintIgnoreTooGenericExceptionCaught e: Throwable) {
          Timber.e(e) { "(${channelId}) Unable to execute SOCKS UDP_ASSOC relay" }

          // Just release, the ctx is dead
          ReferenceCountUtil.release(retained)
          udpRelay.flushAndClose()
        }
      }
    }
  }

  private fun handleSocks5UDPAssocRelay(
      ctx: ChannelHandlerContext,
      channelId: String,
      tag: String,
      bindFailure: Throwable?,
      serverAddress: InetSocketAddress,
      boundAddress: SocketAddress,
      udpRelay: Channel,
      retained: Socks5CommandRequest,
  ) {
    if (bindFailure != null) {
      Timber.e(bindFailure) { "($channelId) DROP $tag proxied outbound failed" }
      sendFailureAndClose(ctx, retained)
      return
    }

    val relayControl = udpRelay.localAddress()
    if (relayControl == null) {
      Timber.w { "($channelId) DROP $tag proxied outbound remote==null" }
      sendFailureAndClose(ctx, retained)
      return
    }

    val relayControlAddress = relayControl.cast<InetSocketAddress>()
    if (relayControlAddress == null) {
      Timber.w { "($channelId) DROP $tag proxied outbound remote is not InetSocketAddress" }
      sendFailureAndClose(ctx, retained)
      return
    }

    // Release the message now that we are in the listener
    ReferenceCountUtil.release(retained)

    // Drop down to raw TCP
    val pipeline = ctx.pipeline()

    dropSocksHandlers(pipeline)

    // Remove our own handler
    pipeline.dropHandler(this::class)

    // Tell proxy we've established connection so that NOW we can relay
    // The relay listens on all interfaces, so give the client the address it reached us on
    val type = resolveSocks5AddressType(serverAddress)
    val bindAddr = boundAddress.address
    Timber.d {
      "(${channelId}) $tag Inform client of UDP $type ${bindAddr}:${relayControlAddress.port}"
    }
    ctx.writeAndFlush(
        DefaultSocks5CommandResponse(
            Socks5CommandStatus.SUCCESS,
            type,
            bindAddr,
            relayControlAddress.port,
        ),
    )
  }

  private fun handleSocks5CommandRequest(
      ctx: ChannelHandlerContext,
      channelId: String,
      msg: Socks5CommandRequest,
  ) {
    when (val type = msg.type()) {
      Socks5CommandType.CONNECT -> {
        handleSocksConnectRequest(ctx, channelId, msg)
      }

      Socks5CommandType.UDP_ASSOCIATE -> {
        handleSocksUdpAssociateRequest(ctx, channelId, msg)
      }

      Socks5CommandType.BIND -> {
        Timber.w { "(${channelId}) SOCKS5 Bind request received: We do not support BIND currently" }
        sendErrorAndClose(ctx, msg)
      }

      else -> {
        Timber.w { "(${channelId}) Unknown SOCKS5 command type: $type" }
        sendErrorAndClose(ctx, msg)
      }
    }
  }

  override fun sendFailureAndClose(ctx: ChannelHandlerContext, msg: Socks5CommandRequest) {
    ctx.writeAndFlush(createSOCKS5CommandFailureResponse(msg)).addListener { closeChannels(ctx) }

    // Release the message
    ReferenceCountUtil.release(msg)
  }

  override fun isConnectMessageType(msg: Socks5CommandRequest): Boolean {
    return msg.type() == Socks5CommandType.CONNECT
  }

  override fun dropSocksHandlers(pipeline: ChannelPipeline) {
    pipeline.dropHandler(Socks5InitialRequestDecoder::class)
    pipeline.dropHandler(Socks5CommandRequestDecoder::class)
  }

  override fun publishConnectSuccess(
      ctx: ChannelHandlerContext,
      tag: String,
      channelId: String,
      msg: Socks5CommandRequest,
      outbound: Channel,
  ): Boolean {
    val remote = outbound.localAddress()
    if (remote == null) {
      Timber.w { "($channelId) DROP $tag remote==null" }
      sendFailureAndClose(ctx, msg)
      return false
    }

    val remoteAddress = remote.cast<InetSocketAddress>()
    if (remoteAddress == null) {
      Timber.w { "($channelId) DROP $tag remoteAddress is not InetSocketAddress" }
      sendFailureAndClose(ctx, msg)
      return false
    }

    // Release the original message
    ReferenceCountUtil.release(msg)

    // Write the new response
    ctx.writeAndFlush(
        DefaultSocks5CommandResponse(
            Socks5CommandStatus.SUCCESS,
            resolveSocks5AddressType(remoteAddress),
            remote.address,
            remote.port,
        ),
    )

    return true
  }

  override fun sendErrorAndClose(ctx: ChannelHandlerContext, msg: Any) {
    var response: Socks5CommandResponse? = null
    if (msg is Socks5Message) {
      if (msg is Socks5CommandRequest) {
        response = createSOCKS5CommandErrorResponse(msg)
      }
    }

    // Otherwise this is either a socks5 init call, or an unknown message
    // according to spec, we do NOT respond to the client
    if (response == null) {
      closeChannels(ctx)
    } else {
      ctx.writeAndFlush(response).addListener { closeChannels(ctx) }
    }

    // Release the message
    ReferenceCountUtil.release(msg)
  }

  private fun ensureChannelTag(ctx: ChannelHandlerContext) {
    applyChannelId {
      val addr = ctx.channel().localAddress()
      return@applyChannelId "SOCKS5-INBOUND-${addr.address}:${addr.port}"
    }
  }

  override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
    ensureChannelTag(ctx)

    val channelId = getChannelId()

    if (msg is Socks5Message) {
      when (msg) {
        is Socks5InitialRequest -> {
          handleSocks5InitialRequest(ctx, msg)
        }

        is Socks5CommandRequest -> {
          handleSocks5CommandRequest(ctx, channelId, msg)
        }

        else -> {
          Timber.w { "(${channelId}) Unknown SOCKS5 Message: $msg" }
          sendErrorAndClose(ctx, msg)
        }
      }
    } else {
      handleNonSocksMessage(ctx, channelId, msg)
    }
  }

  companion object {

    @JvmStatic
    @CheckResult
    fun factory(
        isDebug: Boolean,
        scope: CoroutineScope,
        allowedClients: AllowedClients,
        blockedClients: BlockedClients,
        tcpSocketCreator: ChannelCreator,
        serverSocketTimeout: ServerSocketTimeout,
        dispatchers: AppDispatchers,
    ): HandlerFactory<UdpChannelCreators> {
      return { udpSocketCreators ->
        Socks5ProxyHandler(
            isDebug = isDebug,
            scope = scope,
            allowedClients = allowedClients,
            blockedClients = blockedClients,
            tcpSocketCreator = tcpSocketCreator,
            udpSocketCreators = udpSocketCreators,
            serverSocketTimeout = serverSocketTimeout,
            dispatchers = dispatchers,
        )
      }
    }

    fun applyChannelAttributes(
        channel: Channel,
        client: TetherClient,
    ) {
      SocksProxyHandler.applyChannelAttributes(
          channel = channel,
          client = client,
      )
    }
  }
}
