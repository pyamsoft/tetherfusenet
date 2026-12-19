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

import com.pyamsoft.pydroid.core.cast
import com.pyamsoft.pydroid.core.requireNotNull
import com.pyamsoft.tetherfi.server.clients.TransferAmount
import com.pyamsoft.tetherfi.server.clients.TransferUnit
import io.netty.channel.DefaultEventLoop
import io.netty.handler.traffic.GlobalTrafficShapingHandler
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import org.junit.After
import org.junit.Test

class BandwidthLimiterTest {

  private val loop = DefaultEventLoop()
  private val limit = TransferAmount(amount = 5, unit = TransferUnit.MB)

  @After
  fun cleanup() {
    loop.shutdownGracefully()
  }

  private fun BandwidthLimiter.handler(): GlobalTrafficShapingHandler =
      shaper(loop).cast<GlobalTrafficShapingHandler>().requireNotNull()

  @Test
  fun `shaper is shared`() {
    val limiter = BandwidthLimiter.create()
    val h = limiter.handler()
    assertSame(h, limiter.handler())
    limiter.release()
  }

  @Test
  fun `update applies to existing shaper`() {
    val limiter = BandwidthLimiter.create()
    val h = limiter.handler()

    limiter.update(limit)
    assertEquals(limit.bytes, h.readLimit)
    assertEquals(limit.bytes, h.writeLimit)

    limiter.update(null)
    assertEquals(0L, h.readLimit)
    assertEquals(0L, h.writeLimit)
    limiter.release()
  }

  @Test
  fun `released limiter returns no shaper`() {
    val limiter = BandwidthLimiter.create()
    limiter.release()
    assertNull(limiter.shaper(loop))
  }
}
