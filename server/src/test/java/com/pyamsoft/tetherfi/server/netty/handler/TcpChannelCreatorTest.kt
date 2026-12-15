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
import com.pyamsoft.pydroid.core.requireNotNull
import com.pyamsoft.pydroid.util.AppDispatchers
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.channel.TcpChannelCreator
import com.pyamsoft.tetherfi.server.runBlockingWithDelays
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.nio.NioIoHandler
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.SocketTimeoutException
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import org.junit.Test

class TcpChannelCreatorTest {

  /**
   * The handlers only string-check hostnames, so the creator must refuse a name that resolves to
   * the device itself
   */
  private suspend fun assertRefused(hostName: String) =
      withContext(context = EmptyCoroutineContext) {
        val workerGroup = MultiThreadIoEventLoopGroup(NioIoHandler.newFactory())
        try {
          ServerSocket().use { server ->
            server.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
            server.soTimeout = ACCEPT_TIMEOUT_MS

            val creator =
                TcpChannelCreator(
                    scope = this,
                    dispatchers = AppDispatchers.create(),
                    socketTagger = {},
                    resolveAndroidPreferredNetwork = { null },
                )

            val future =
                creator.connect(
                    hostName = hostName,
                    port = server.localPort,
                    eventLoop = workerGroup.next(),
                    onChannelInitialized = {},
                )

            val done = CompletableDeferred<Unit>()
            future.addListener { done.complete(Unit) }
            done.await()

            assertFalse(future.isSuccess)
            assertIs<ConnectException>(future.cause())

            // Nothing ever reached the local listener
            assertFailsWith<SocketTimeoutException> { server.accept() }
          }
        } finally {
          workerGroup.shutdownGracefully()
        }
      }

  @Test
  fun `test TCP connect refuses a hostname that resolves to loopback`() = runBlockingWithDelays {
    assertRefused("localhost")
  }

  @Test
  fun `test TCP connect refuses a loopback literal`() = runBlockingWithDelays {
    assertRefused("127.0.0.1")
  }

  @CheckResult
  private fun findLanAddress(): InetAddress? {
    return NetworkInterface.getNetworkInterfaces()
        .asSequence()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.asSequence() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull { !it.isLinkLocalAddress }
  }

  @Test
  fun `test TCP connect refuses itself`() = runBlockingWithDelays {
    val lan = findLanAddress()
    assumeTrue("No LAN IPv4 address on this machine", lan != null)

    val workerGroup = MultiThreadIoEventLoopGroup(NioIoHandler.newFactory())
    try {
      ServerSocket().use { server ->
        server.bind(InetSocketAddress(lan, 0))

        val creator =
            TcpChannelCreator(
                scope = this,
                dispatchers = AppDispatchers.create(),
                socketTagger = {},
                resolveAndroidPreferredNetwork = { null },
            )

        val future =
            creator.connect(
                hostName = lan.requireNotNull().hostAddress.requireNotNull(),
                port = server.localPort,
                eventLoop = workerGroup.next(),
                onChannelInitialized = {},
            )

        val done = CompletableDeferred<Unit>()
        future.addListener { done.complete(Unit) }
        done.await()

        assertFalse(future.isSuccess)
        assertIs<ConnectException>(future.cause())
        assertFalse(future.channel().isOpen)
      }
    } finally {
      workerGroup.shutdownGracefully()
    }
  }

  companion object {
    private const val ACCEPT_TIMEOUT_MS = 500
  }
}
