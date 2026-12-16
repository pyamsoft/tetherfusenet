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
import com.pyamsoft.pydroid.core.LintIgnoreTooManyFunctions
import com.pyamsoft.tetherfi.server.clients.TetherClient
import io.netty.channel.Channel
import io.netty.channel.ChannelFuture
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.socket.DatagramPacket
import io.netty.util.AttributeKey
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@LintIgnoreTooManyFunctions
internal class UdpAssociation
internal constructor(
    private val serverAddress: InetSocketAddress,
    private val tcpControlAddress: InetSocketAddress,
    private val upstreamChannel: Channel,
    private val clientChannel: Channel,
    val client: TetherClient,
) {

  private val backToClient = AtomicReference<InetSocketAddress?>(null)
  private val bytesInbound = AtomicInteger(0)
  private val bytesOutbound = AtomicInteger(0)

  @CheckResult
  fun writeAndFlushClient(msg: DatagramPacket): ChannelFuture {
    return clientChannel.writeAndFlush(msg)
  }

  @CheckResult
  fun writeAndFlushUpstream(msg: DatagramPacket): ChannelFuture {
    return upstreamChannel.writeAndFlush(msg)
  }

  @CheckResult
  fun controlAddress(): InetAddress {
    return tcpControlAddress.address
  }

  @CheckResult
  fun serverAddress(): InetAddress {
    return serverAddress.address
  }

  @CheckResult
  fun getClientAddress(): InetSocketAddress? {
    return backToClient.get()
  }

  fun assignBackToClientAddress(address: InetSocketAddress) {
    backToClient.set(address)
  }

  fun addBytesOutbound(bytes: Int) {
    bytesOutbound.addAndGet(bytes)
  }

  fun addBytesInbound(bytes: Int) {
    bytesInbound.addAndGet(bytes)
  }

  @CheckResult
  fun resetBytesOutbound(): Int {
    return bytesOutbound.getAndSet(0)
  }

  @CheckResult
  fun resetBytesInbound(): Int {
    return bytesInbound.getAndSet(0)
  }

  fun attach() {
    clientChannel.attr(ASSOCIATION).set(this)
    upstreamChannel.attr(ASSOCIATION).set(this)
  }

  fun detachFrom(channel: Channel) {
    channel.attr(ASSOCIATION).set(null)
  }

  fun detachFrom(ctx: ChannelHandlerContext) {
    detachFrom(ctx.channel())
  }

  companion object {

    @JvmStatic
    private val ASSOCIATION: AttributeKey<UdpAssociation> =
        AttributeKey.newInstance("${UdpAssociation::class.simpleName}-ASSOCIATION")

    @JvmStatic
    @CheckResult
    fun from(channel: Channel): UdpAssociation? {
      return channel.attr(ASSOCIATION).get()
    }

    @JvmStatic
    @CheckResult
    fun from(ctx: ChannelHandlerContext): UdpAssociation? {
      return from(ctx.channel())
    }
  }
}
