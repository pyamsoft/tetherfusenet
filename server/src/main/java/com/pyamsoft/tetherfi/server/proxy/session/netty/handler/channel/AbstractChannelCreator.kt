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

package com.pyamsoft.tetherfi.server.proxy.session.netty.handler.channel

import androidx.annotation.CheckResult
import com.pyamsoft.pydroid.core.LintIgnoreTooGenericExceptionCaught
import com.pyamsoft.pydroid.core.cast
import com.pyamsoft.pydroid.util.AppDispatchers
import com.pyamsoft.tetherfi.core.Timber
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.isBlockedLocalDestination
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.resolveDnsAddress
import com.pyamsoft.tetherfi.server.proxy.session.netty.handler.runInEventLoop
import io.netty.bootstrap.Bootstrap
import io.netty.channel.Channel
import io.netty.channel.ChannelFactory
import io.netty.channel.ChannelFuture
import io.netty.channel.ChannelInitializer
import io.netty.channel.ChannelPromise
import io.netty.channel.EventLoop
import io.netty.util.NetUtil
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal abstract class AbstractChannelCreator<T : Channel>
internal constructor(
    private val scope: CoroutineScope,
    private val dispatchers: AppDispatchers,
    private val channelFactoryCreator: () -> ChannelFactory<T>,
) : ChannelCreator {

  private val channelFactory by lazy { channelFactoryCreator() }

  @CheckResult
  private fun bootstrap(
      eventLoop: EventLoop,
      onChannelInitialized: (Channel) -> Unit,
  ): Bootstrap {
    return Bootstrap()
        .group(eventLoop)
        .channelFactory(channelFactory)
        .handler(
            object : ChannelInitializer<Channel>() {
              override fun initChannel(ch: Channel) {
                onChannelInitialized(ch)
              }
            },
        )
  }

  @CheckResult
  private fun Channel.isConnectedToSelf(): Boolean {
    val self = this
    val local = self.localAddress().cast<InetSocketAddress>()?.address ?: return false
    val remote = self.remoteAddress().cast<InetSocketAddress>()?.address ?: return false
    return local == remote
  }

  private fun Channel.connectTo(promise: ChannelPromise, address: InetSocketAddress) {
    val self = this

    // Hostnames are only checked as strings before we get here, so a name that resolves to the
    // device itself (localtest.me, localhost., foo.localhost) must be caught on the final address
    val resolved = address.address
    if (resolved == null || resolved.isBlockedLocalDestination()) {
      Timber.w { "DROP: Refusing to connect to blocked local address: $address" }
      promise.tryFailure(ConnectException("Blocked local address: $address"))
      self.close()
      return
    }

    self.connect(address).addListener { connectFuture ->
      if (connectFuture.isSuccess) {
        if (self.isConnectedToSelf()) {
          Timber.w { "DROP: Refusing connection to the device itself: $address" }
          promise.tryFailure(ConnectException("Blocked self address: $address"))
          self.close()
        } else {
          promise.trySuccess()
        }
      } else {
        promise.tryFailure(connectFuture.cause())
        self.close()
      }
    }
  }

  private suspend fun Channel.resolveDns(
      promise: ChannelPromise,
      eventLoop: EventLoop,
      hostName: String,
      port: Int,
  ) {
    val self = this

    // Resolve in the IO branch (blocking)
    val resolved =
        self.resolveDnsAddress(
            dispatchers = dispatchers,
            hostName = hostName,
            port = port,
        )

    // Hop back onto the channel's event loop before touching the channel
    try {
      eventLoop.runInEventLoop {
        if (resolved == null) {
          promise.tryFailure(UnknownHostException(hostName))
          self.close()
          return@runInEventLoop
        }

        self.connectTo(
            promise = promise,
            address = resolved,
        )
      }
    } catch (@LintIgnoreTooGenericExceptionCaught e: Throwable) {
      Timber.e(e) { "Error during eventLoop execution submission" }
      promise.tryFailure(e)
      self.close()
    }
  }

  override fun bind(
      eventLoop: EventLoop,
      onChannelInitialized: (Channel) -> Unit,
  ): ChannelFuture {
    return bootstrap(eventLoop, onChannelInitialized).bind(0)
  }

  override fun connect(
      hostName: String,
      port: Int,
      eventLoop: EventLoop,
      onChannelInitialized: (Channel) -> Unit,
  ): ChannelFuture {
    // We must bootstrap first and then manually field a DNS request
    // otherwise netty's default resolver group runs on the current thread and blocks
    val registerFuture = bootstrap(eventLoop, onChannelInitialized).register()
    val bootstrapChannel = registerFuture.channel()

    val promise = bootstrapChannel.newPromise()

    registerFuture.addListener {
      if (!registerFuture.isSuccess) {
        promise.tryFailure(registerFuture.cause())
        bootstrapChannel.close()
        return@addListener
      }

      // Literally an IP address, fast path without coroutine
      val literal = NetUtil.createInetAddressFromIpAddressString(hostName)
      if (literal != null) {
        bootstrapChannel.connectTo(
            promise = promise,
            address = InetSocketAddress(literal, port),
        )
        return@addListener
      }

      // Branch off to IO
      scope
          .launch(context = dispatchers.io) {
            bootstrapChannel.resolveDns(
                promise = promise,
                eventLoop = eventLoop,
                hostName = hostName,
                port = port,
            )
          }
          .invokeOnCompletion { throwable ->
            if (throwable != null) {
              if (throwable !is CancellationException) {
                Timber.e(throwable) { "Error during channel creation" }
              }
              promise.tryFailure(throwable)
              bootstrapChannel.close()
            }
          }
    }

    return promise
  }
}
