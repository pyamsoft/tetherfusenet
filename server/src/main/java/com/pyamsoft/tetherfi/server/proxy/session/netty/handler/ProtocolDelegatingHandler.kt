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

package com.pyamsoft.tetherfi.server.proxy.session.netty.handler

import androidx.annotation.CheckResult
import com.pyamsoft.pydroid.core.LintIgnoreLongMethod
import com.pyamsoft.pydroid.core.cast
import com.pyamsoft.pydroid.util.AppDispatchers
import com.pyamsoft.tetherfi.core.Timber
import com.pyamsoft.tetherfi.server.ServerSocketTimeout
import com.pyamsoft.tetherfi.server.clients.AllowedClients
import com.pyamsoft.tetherfi.server.clients.BlockedClients
import com.pyamsoft.tetherfi.server.clients.ClientResolver
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.channel.ChannelCreator
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.channel.UdpChannelCreators
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.http.Http1ProxyHandler
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.socks.Socks4ProxyHandler
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.socks.Socks5ProxyHandler
import io.netty.buffer.ByteBuf
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.ByteToMessageDecoder
import io.netty.handler.codec.http.HttpServerCodec
import io.netty.handler.codec.socksx.SocksVersion
import io.netty.handler.codec.socksx.v4.Socks4ServerDecoder
import io.netty.handler.codec.socksx.v4.Socks4ServerEncoder
import io.netty.handler.codec.socksx.v5.Socks5InitialRequestDecoder
import io.netty.handler.codec.socksx.v5.Socks5ServerEncoder
import io.netty.handler.logging.LogLevel
import io.netty.handler.logging.LoggingHandler
import java.net.InetSocketAddress
import kotlinx.coroutines.CoroutineScope

internal class ProtocolDelegatingHandler
private constructor(
    scope: CoroutineScope,
    private val isDebug: Boolean,
    private val isHttpEnabled: Boolean,
    private val clientResolver: ClientResolver,
    // IF this is NULL, SOCKS is not enabled
    private val udpSocketCreators: UdpChannelCreators?,
    allowedClients: AllowedClients,
    serverSocketTimeout: ServerSocketTimeout,
    dispatchers: AppDispatchers,
    tcpSocketCreator: ChannelCreator,
    blockedClients: BlockedClients,
) : ByteToMessageDecoder() {

  private val http1HandlerFactory =
      Http1ProxyHandler.factory(
          isDebug = isDebug,
          scope = scope,
          allowedClients = allowedClients,
          blockedClients = blockedClients,
          tcpSocketCreator = tcpSocketCreator,
          serverSocketTimeout = serverSocketTimeout,
          dispatchers = dispatchers,
      )

  private val socks4HandlerFactory =
      Socks4ProxyHandler.factory(
          isDebug = isDebug,
          scope = scope,
          allowedClients = allowedClients,
          blockedClients = blockedClients,
          tcpSocketCreator = tcpSocketCreator,
          serverSocketTimeout = serverSocketTimeout,
          dispatchers = dispatchers,
      )

  private val socks5HandlerFactory =
      Socks5ProxyHandler.factory(
          isDebug = isDebug,
          scope = scope,
          allowedClients = allowedClients,
          blockedClients = blockedClients,
          tcpSocketCreator = tcpSocketCreator,
          serverSocketTimeout = serverSocketTimeout,
          dispatchers = dispatchers,
      )

  @LintIgnoreLongMethod
  override fun decode(ctx: ChannelHandlerContext, input: ByteBuf, out: List<Any>) {
    if (!input.isReadable) {
      Timber.w { "DROP: Unreadable input buffer sent." }
      ctx.close()
      return
    }

    // Copied from SocksPortUnificationServerHandler.java
    val readerIndex = input.readerIndex()
    val writerIndex = input.writerIndex()
    if (writerIndex == readerIndex) {
      Timber.w { "DROP: Bad input writer index saw=$writerIndex expect=$readerIndex" }
      ctx.close()
      return
    }

    val pipeline = ctx.pipeline()
    val versionVal = input.getByte(readerIndex)
    val socksVersion = SocksVersion.valueOf(versionVal)

    val serverChannel = ctx.channel()
    val remoteClient = serverChannel.remoteAddress().cast<InetSocketAddress>()
    if (remoteClient == null) {
      Timber.w { "DROP: remoteClient IP is NULL" }
      ctx.close()
      return
    }

    val remoteClientIpAddress = remoteClient.address.hostAddress
    if (remoteClientIpAddress == null) {
      Timber.w { "DROP: Could not resolve remoteClient.address.hostAddress" }
      ctx.close()
      return
    }

    try {
      when (socksVersion) {
        SocksVersion.SOCKS4a -> {
          if (udpSocketCreators == null) {
            Timber.w { "DROP: SOCKS4a traffic received but SOCKS was not enabled" }
            ctx.close()
            return
          }

          // Only ensure the client AFTER the protocol checks.
          val client = clientResolver.ensure(remoteClientIpAddress)

          if (isDebug) {
            pipeline.addFirst(LoggingHandler(LogLevel.DEBUG))
          }

          // Assume SOCKS4
          pipeline.addLast(Socks4ServerEncoder.INSTANCE)
          pipeline.addLast(Socks4ServerDecoder())

          // Bandwidth limiter
          pipeline.applyBandwidthLimitFor(client)

          // SOCKS4 Handler
          pipeline.addLast(socks4HandlerFactory.create(Unit))

          Socks4ProxyHandler.applyChannelAttributes(
              channel = serverChannel,
              client = client,
          )
        }

        SocksVersion.SOCKS5 -> {
          val udpControl = udpSocketCreators
          if (udpControl == null) {
            Timber.w { "DROP: SOCKS5 traffic received but SOCKS was not enabled" }
            ctx.close()
            return
          }

          // Only ensure the client AFTER the protocol checks.
          val client = clientResolver.ensure(remoteClientIpAddress)

          if (isDebug) {
            pipeline.addFirst(LoggingHandler(LogLevel.DEBUG))
          }

          // Assume SOCKS5
          pipeline.addLast(Socks5ServerEncoder.DEFAULT)
          pipeline.addLast(Socks5InitialRequestDecoder())

          // Bandwidth limiter
          pipeline.applyBandwidthLimitFor(client)

          // SOCKS5 Handler
          pipeline.addLast(socks5HandlerFactory.create(udpControl))

          Socks5ProxyHandler.applyChannelAttributes(
              channel = serverChannel,
              client = client,
          )
        }

        else -> {
          if (!isHttpEnabled) {
            Timber.w { "DROP: HTTP traffic received but HTTP was not enabled" }
            ctx.close()
            return
          }

          // Only ensure the client AFTER the protocol checks.
          val client = clientResolver.ensure(remoteClientIpAddress)

          if (isDebug) {
            pipeline.addFirst(LoggingHandler(LogLevel.DEBUG))
          }

          // Assume HTTP
          pipeline.addLast(HttpServerCodec())

          // Bandwidth limiter
          pipeline.applyBandwidthLimitFor(client)

          // And bind our proxy relay handler
          pipeline.addLast(http1HandlerFactory.create(Unit))

          Http1ProxyHandler.applyChannelAttributes(
              channel = serverChannel,
              client = client,
          )
        }
      }
    } finally {
      pipeline.dropHandler(this::class)

      // DO NOT release the `input` here as it will be passed down the chain eventually to the added
      // handler
    }
  }

  @ConsistentCopyVisibility
  internal data class Params
  internal constructor(
      val scope: CoroutineScope,
      val tcp: ChannelCreator,
      // IF this is NULL, SOCKS is not enabled
      val udp: UdpChannelCreators?,
  )

  companion object {

    @JvmStatic
    @CheckResult
    fun factory(
        isHttpEnabled: Boolean,
        serverSocketTimeout: ServerSocketTimeout,
        allowedClients: AllowedClients,
        blockedClients: BlockedClients,
        clientResolver: ClientResolver,
        dispatchers: AppDispatchers,
        isDebug: Boolean,
    ): HandlerFactory<Params> {
      return { params ->
        ProtocolDelegatingHandler(
            isDebug = isDebug,
            isHttpEnabled = isHttpEnabled,
            serverSocketTimeout = serverSocketTimeout,
            clientResolver = clientResolver,
            allowedClients = allowedClients,
            blockedClients = blockedClients,
            scope = params.scope,
            dispatchers = dispatchers,
            tcpSocketCreator = params.tcp,

            // IF this is NULL, SOCKS is not enabled
            udpSocketCreators = params.udp,
        )
      }
    }
  }
}
