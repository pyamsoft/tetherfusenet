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

package com.pyamsoft.tetherfi.server.clients.limiter

import com.pyamsoft.tetherfi.core.Timber
import com.pyamsoft.tetherfi.server.clients.TransferAmount
import io.netty.channel.ChannelInboundHandler
import io.netty.handler.traffic.GlobalTrafficShapingHandler
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

internal class NettyBandwidthLimiter internal constructor() : BandwidthLimiter {

  @Volatile private var handler: GlobalTrafficShapingHandler? = null
  private val lock = Any()

  private val released = AtomicBoolean(false)

  override fun shaper(executor: ScheduledExecutorService): ChannelInboundHandler? {
    if (released.get()) {
      return null
    }

    var h: GlobalTrafficShapingHandler? = handler
    if (h == null) {
      synchronized(lock) {
        if (released.get()) {
          return null
        }

        h = handler
        if (h == null) {
          Timber.d { "Create new global shaping handler against executor: $executor" }
          h = GlobalTrafficShapingHandler(executor, 0L)
          handler = h
        }
      }
    }

    return h
  }

  override fun release() {
    if (released.compareAndSet(false, true)) {
      synchronized(lock) {
        handler?.also { h ->
          Timber.d { "Releasing global shaping handler instance" }
          h.release()
        }

        handler = null
      }
    }
  }

  override fun update(limiter: TransferAmount?) {
    if (released.get()) {
      return
    }

    synchronized(lock) {
      if (released.get()) {
        return
      }

      val byteAmount = limiter?.bytes ?: 0L
      val checkIntervalMs = if (byteAmount > 0) CHECK_INTERVAL.inWholeMilliseconds else 0L

      // 0 means no limit
      // 0 interval means "don't do anything"
      handler?.configure(byteAmount, byteAmount, checkIntervalMs)
    }
  }

  companion object {
    // We want to enforce bandwith in "per second"
    private val CHECK_INTERVAL = 1.seconds
  }
}
