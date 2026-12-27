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

package com.pyamsoft.tetherfi.automation

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.Test

class BluetoothPresenceTest {

  @Test
  fun `repeated polls start only once until the car disconnects and reconnects`() {
    val presence = BluetoothPresence()

    assertTrue(presence.recordConnected(1))
    repeat(5) { assertFalse(presence.recordConnected(1)) }
    assertTrue(presence.recordDisconnected(1))
    repeat(5) { assertFalse(presence.recordDisconnected(1)) }
    assertTrue(presence.recordConnected(1))
  }

  @Test
  fun `a disconnect from another device leaves the selected car connected`() {
    val presence = BluetoothPresence()

    assertTrue(presence.recordConnected(1))
    assertFalse(presence.recordDisconnected(2))
    assertFalse(presence.recordConnected(1))
  }

  @Test
  fun `a live event invalidates an in-flight snapshot even if it repeats the current state`() {
    val presence = BluetoothPresence()
    presence.recordConnected(1)
    val snapshotRevision = presence.revision(1)

    assertFalse(presence.recordConnected(1))
    assertNotEquals(snapshotRevision, presence.revision(1))
  }

  @Test
  fun `disconnecting the owner ends the session with another selected device still connected`() {
    val presence = BluetoothPresence()

    assertTrue(presence.recordConnected(1))
    assertFalse(presence.recordConnected(2))
    assertEquals(1, presence.activeDeviceId)
    assertTrue(presence.recordDisconnected(1))
    assertTrue(presence.finishDisconnect(1))
    assertEquals(null, presence.activeDeviceId)
    assertFalse(presence.recordConnected(2))
    assertFalse(presence.recordDisconnected(2))
    assertTrue(presence.recordConnected(2))
    assertEquals(2, presence.activeDeviceId)
  }

  @Test
  fun `only the owner can reconnect during its disconnect grace period`() {
    val presence = BluetoothPresence()

    assertTrue(presence.recordConnected(1))
    assertTrue(presence.recordDisconnected(1))
    assertFalse(presence.recordConnected(2))
    assertTrue(presence.recordConnected(1))
    assertFalse(presence.finishDisconnect(1))
    assertTrue(presence.isActiveAndConnected(1))
  }

  @Test
  fun `releasing ownership after a manual stop waits for a new connection`() {
    val presence = BluetoothPresence()

    assertTrue(presence.recordConnected(1))
    presence.releaseActiveDevice()
    assertFalse(presence.recordConnected(1))
    assertTrue(presence.recordConnected(2))
    assertEquals(2, presence.activeDeviceId)
  }

  @Test
  fun `a handoff reserves exactly one connected standby after the previous owner disconnects`() {
    val presence = BluetoothPresence()
    val selected = setOf(1, 2, 3)

    assertTrue(presence.recordConnected(1))
    assertFalse(presence.recordConnected(2))
    assertFalse(presence.recordConnected(3))
    assertTrue(presence.recordDisconnected(1))
    assertEquals(null, presence.claimStandby(selected))
    assertTrue(presence.finishDisconnect(1))
    assertEquals(2, presence.claimStandby(selected))
    assertEquals(null, presence.claimStandby(selected))
    assertFalse(presence.recordConnected(1))
    assertTrue(presence.isActiveAndConnected(2))
  }

  @Test
  fun `handoff skips a standby removed from the selection`() {
    val presence = BluetoothPresence()

    presence.recordConnected(1)
    presence.recordConnected(2)
    presence.recordConnected(3)
    presence.recordDisconnected(1)
    presence.finishDisconnect(1)
    assertEquals(3, presence.claimStandby(setOf(3)))
  }

  @Test
  fun `a live event affects only its own device snapshot`() {
    val presence = BluetoothPresence()
    val snapshotRevision = presence.revision(1)

    presence.recordConnected(2)
    assertEquals(snapshotRevision, presence.revision(1))
  }
}
