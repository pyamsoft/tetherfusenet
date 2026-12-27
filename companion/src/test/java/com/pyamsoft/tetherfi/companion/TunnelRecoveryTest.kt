package com.pyamsoft.tetherfi.companion

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelRecoveryTest {
  @Test
  fun suspendGapRebuildsEvenWithoutAScreenBroadcast() {
    val state = TunnelRecovery(0)
    assertFalse(state.shouldRebuild(2_500, resumed = false, handshake = 100))
    assertTrue(state.connected)
    assertTrue(state.shouldRebuild(90_000, resumed = false, handshake = 100))
  }

  @Test
  fun realScreenWakeRebuildsEvenWhenTheWifiRouteDidNotChange() {
    val state = TunnelRecovery(0)
    assertFalse(state.shouldRebuild(2_500, resumed = false, handshake = 100))
    assertTrue(state.shouldRebuild(8_000, resumed = true, handshake = 100))
  }

  @Test
  fun startingOrStaleTunnelIsNeverShownAsHealthyIndefinitely() {
    val newTunnel = TunnelRecovery(0)
    assertFalse(newTunnel.shouldRebuild(10_000, resumed = false, handshake = 0))
    assertFalse(newTunnel.connected)
    assertTrue(newTunnel.shouldRebuild(20_001, resumed = false, handshake = 0))

    val connected = TunnelRecovery(0)
    for (time in 10_000L..180_000L step 10_000) {
      assertFalse(connected.shouldRebuild(time, resumed = false, handshake = 100))
    }
    assertTrue(connected.shouldRebuild(190_000, resumed = false, handshake = 100))
  }

  @Test
  fun rekeyExtendsTheHandshakeDeadline() {
    val state = TunnelRecovery(0)
    for (time in 10_000L..240_000L step 10_000) {
      assertFalse(
          state.shouldRebuild(time, resumed = false, handshake = if (time < 120_000) 100 else 220),
      )
    }
  }
}
