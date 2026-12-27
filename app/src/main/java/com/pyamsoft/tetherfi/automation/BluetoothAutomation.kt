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

import android.app.Application
import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.pyamsoft.tetherfi.ObjectGraph
import com.pyamsoft.tetherfi.core.Timber

internal class BluetoothAutomation(private val context: Context) {

  private val preferences =
      context.getSharedPreferences("bluetooth_automation", Context.MODE_PRIVATE)

  val associationIds: Set<Int>
    get() {
      val saved = preferences.getStringSet("association_ids", null)
      if (saved != null) return saved.mapNotNull { it.toIntOrNull() }.toSet()
      // Preserve the device selected in builds that stored a single ID.
      val legacy = preferences.getInt("association_id", -1)
      return if (legacy >= 0) setOf(legacy) else emptySet()
    }

  val pollIntervalSeconds: Int
    get() =
        preferences.getInt("poll_interval_seconds", DEFAULT_POLL_SECONDS).takeIf {
          it in POLL_INTERVALS
        } ?: DEFAULT_POLL_SECONDS

  @RequiresApi(Build.VERSION_CODES.BAKLAVA)
  fun setPollIntervalSeconds(seconds: Int) {
    require(seconds in POLL_INTERVALS)
    preferences.edit().putInt("poll_interval_seconds", seconds).apply()
    if (associationIds.isNotEmpty()) BluetoothPollingService.start(context)
  }

  @RequiresApi(Build.VERSION_CODES.BAKLAVA)
  fun add(manager: CompanionDeviceManager, association: AssociationInfo, replaceId: Int?) {
    val id = association.id
    val oldIds = associationIds
    val newIds = if (replaceId == null) oldIds + id else oldIds - replaceId + id
    save(newIds)
    try {
      manager.startObservingDevicePresence(observation(id))
      BluetoothPollingService.start(context)
    } catch (error: RuntimeException) {
      save(oldIds)
      throw error
    }
    if (replaceId != null && replaceId != id) {
      try {
        disassociate(manager, replaceId)
      } catch (error: RuntimeException) {
        Timber.e(error) { "Could not release the previous Bluetooth association" }
      }
      controller.onRemoved(replaceId)
    }
  }

  @RequiresApi(Build.VERSION_CODES.BAKLAVA)
  fun selected(manager: CompanionDeviceManager): List<AssociationInfo> {
    val ids = associationIds
    return manager.myAssociations.filter { it.id in ids }
  }

  @RequiresApi(Build.VERSION_CODES.BAKLAVA)
  fun restoreObservations(manager: CompanionDeviceManager) {
    for (association in selected(manager)) {
      try {
        manager.startObservingDevicePresence(observation(association.id))
      } catch (error: RuntimeException) {
        Timber.e(error) { "Could not restore a Bluetooth association" }
      }
    }
  }

  @RequiresApi(Build.VERSION_CODES.BAKLAVA)
  private fun observation(id: Int): ObservingDevicePresenceRequest =
      ObservingDevicePresenceRequest.Builder().setAssociationId(id).build()

  @RequiresApi(Build.VERSION_CODES.BAKLAVA)
  fun remove(manager: CompanionDeviceManager, id: Int) {
    disassociate(manager, id)
    val remaining = associationIds - id
    save(remaining)
    controller.onRemoved(id, immediately = remaining.isEmpty())
    if (remaining.isEmpty()) BluetoothPollingService.stop(context)
  }

  @RequiresApi(Build.VERSION_CODES.BAKLAVA)
  private fun disassociate(manager: CompanionDeviceManager, id: Int) {
    if (manager.myAssociations.any { it.id == id }) {
      // Disassociation also unregisters observation. Android retains the Bluetooth pairing.
      manager.disassociate(id)
    }
  }

  private fun save(ids: Set<Int>) {
    preferences
        .edit()
        .putStringSet("association_ids", ids.map { it.toString() }.toSet())
        .remove("association_id")
        .apply()
  }

  private val controller
    get() =
        ObjectGraph.ApplicationScope.retrieve(context.applicationContext as Application)
            .bluetoothAutomationController()

  companion object {
    private const val DEFAULT_POLL_SECONDS = 10
    val POLL_INTERVALS = listOf(5, DEFAULT_POLL_SECONDS, 15, 30, 60)
  }
}
