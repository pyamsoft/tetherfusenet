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

/** Main-thread state shared by the event listener and polling service. */
internal class BluetoothPresence {
  private val revisions = mutableMapOf<Int, Long>()
  private val connectedIds = mutableSetOf<Int>()

  var activeDeviceId: Int? = null
    private set

  fun revision(id: Int): Long = revisions[id] ?: 0L

  fun isActiveAndConnected(id: Int): Boolean = activeDeviceId == id && id in connectedIds

  /** Returns true for a device claiming an idle session or reconnecting during its grace period. */
  fun recordConnected(associationId: Int): Boolean {
    revisions[associationId] = revision(associationId) + 1
    if (!connectedIds.add(associationId)) return false
    if (activeDeviceId != null && activeDeviceId != associationId) return false
    activeDeviceId = associationId
    return true
  }

  /** Returns true when the device owning the current session disconnects. */
  fun recordDisconnected(associationId: Int): Boolean {
    revisions[associationId] = revision(associationId) + 1
    return connectedIds.remove(associationId) && activeDeviceId == associationId
  }

  fun releaseActiveDevice() {
    activeDeviceId = null
  }

  fun finishDisconnect(id: Int): Boolean {
    if (activeDeviceId != id || id in connectedIds) return false
    releaseActiveDevice()
    return true
  }

  /** Reserves one connected standby device after the previous device releases ownership. */
  fun claimStandby(selectedIds: Set<Int>): Int? {
    if (activeDeviceId != null) return null
    val next = connectedIds.firstOrNull { it in selectedIds } ?: return null
    activeDeviceId = next
    return next
  }

  fun clear() {
    connectedIds.toList().forEach { recordDisconnected(it) }
    releaseActiveDevice()
  }
}
