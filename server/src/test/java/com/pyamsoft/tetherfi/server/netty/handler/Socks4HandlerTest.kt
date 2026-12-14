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

package com.pyamsoft.tetherfi.server.netty.handler

import androidx.annotation.CheckResult
import com.pyamsoft.pydroid.util.AppDispatchers
import com.pyamsoft.tetherfi.server.netty.TestSetup
import com.pyamsoft.tetherfi.server.netty.withLogging
import com.pyamsoft.tetherfi.server.proxy.session.address
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.socks.Socks4ProxyHandler
import com.pyamsoft.tetherfi.server.runBlockingWithDelays
import io.netty.buffer.ByteBuf
import io.netty.channel.Channel
import io.netty.channel.ChannelInboundHandler
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.socksx.v4.DefaultSocks4CommandRequest
import io.netty.handler.codec.socksx.v4.Socks4CommandResponse
import io.netty.handler.codec.socksx.v4.Socks4CommandType
import io.netty.handler.codec.socksx.v4.Socks4ServerEncoder
import io.netty.util.ReferenceCountUtil
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import org.junit.Test

class Socks4HandlerTest {

  @CheckResult
  private fun CoroutineScope.socks4HandlerFactory(
      factory: TestSetup.FactoryParams,
  ): ChannelInboundHandler {
    val factory =
        Socks4ProxyHandler.factory(
            scope = this,
            isDebug = true,
            serverSocketTimeout = factory.serverSocketTimeout,
            allowedClients = factory.allowed,
            blockedClients = factory.blocked,
            dispatchers = factory.dispatchers,
            tcpSocketCreator = factory.provideTcpChannelCreator(),
        )

    return factory.create(Unit)
  }

  @Test
  fun `test SOCKS4A Handler receives connections`(): Unit = runBlockingWithDelays {
    withLogging {
      val tcpConnection = CompletableDeferred<Channel>()
      val context =
          TestSetup.withHandler(
              scope = this,
              isHttpEnabled = true,
              isSocksEnabled = false,
              onTcpChannelCreated = { tcpConnection.complete(it) },
              factory = { this@runBlockingWithDelays.socks4HandlerFactory(it) },
              // TODO(Peter): Do we need test dispatchers?
              dispatchers = AppDispatchers.create(),
          )

      val channel = context.channel
      Socks4ProxyHandler.applyChannelAttributes(
          channel = channel,
          client = context.resolver.ensure(channel.remoteAddress().address),
      )

      val req =
          DefaultSocks4CommandRequest(
              Socks4CommandType.CONNECT,
              // Internally does NOT allow localhost connections
              "192.168.0.1",
              43210,
          )

      channel.apply {
        writeInbound(req)
        flushInbound()
        runPendingTasks()
        checkException()
      }

      // Wait for tasks to finish
      delay(100.milliseconds)

      // A TCP outbound has been created
      assertNotNull(tcpConnection.await())
    }
  }

  /** Fake a reply */
  @CheckResult
  private fun encode(response: Socks4CommandResponse): ByteArray {
    val channel = EmbeddedChannel(Socks4ServerEncoder.INSTANCE)
    try {
      channel.writeOutbound(response)
      val buf = channel.readOutbound<ByteBuf>()
      try {
        return ByteArray(buf.readableBytes()).also { buf.readBytes(it) }
      } finally {
        ReferenceCountUtil.release(buf)
      }
    } finally {
      channel.finishAndReleaseAll()
    }
  }

  @Test
  fun `test SOCKS4 success reply reports an IPv4 outbound address`() {
    val bound = InetSocketAddress(InetAddress.getByName("192.168.1.20"), 0x1234)
    val bytes = encode(Socks4ProxyHandler.createSocks4ConnectSuccess(bound))

    // CD=90, port, IPv4
    assertContentEquals(byteArrayOf(0, 90, 0x12, 0x34, 192.toByte(), 168.toByte(), 1, 20), bytes)
  }

  @Test
  fun `test SOCKS4 success reply zeroes an IPv6 outbound address`() {
    val bound = InetSocketAddress(InetAddress.getByName("2001:db8::1"), 0x1234)
    val bytes = encode(Socks4ProxyHandler.createSocks4ConnectSuccess(bound))

    // CD=90, port, 0.0.0.0
    assertContentEquals(byteArrayOf(0, 90, 0, 0, 0, 0, 0, 0), bytes)
  }
}
