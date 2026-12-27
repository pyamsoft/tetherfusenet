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

import android.content.Context
import androidx.annotation.MainThread
import com.pyamsoft.pydroid.util.AppDispatchers
import com.pyamsoft.tetherfi.R
import com.pyamsoft.tetherfi.core.AppCoroutineScope
import com.pyamsoft.tetherfi.core.Timber
import com.pyamsoft.tetherfi.core.notification.NotificationErrorLauncher
import com.pyamsoft.tetherfi.server.status.RunningStatus
import com.pyamsoft.tetherfi.service.ServiceLauncher
import com.pyamsoft.tetherfi.service.prereq.HotspotRequirements
import com.pyamsoft.tetherfi.service.prereq.HotspotStartBlocker
import com.pyamsoft.tetherfi.service.tile.TileHandler
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Singleton
internal class BluetoothAutomationController
@Inject
constructor(
    private val context: Context,
    private val serviceLauncher: ServiceLauncher,
    private val requirements: HotspotRequirements,
    private val tileHandler: TileHandler,
    private val errorLauncher: NotificationErrorLauncher,
    private val appScope: AppCoroutineScope,
    private val dispatchers: AppDispatchers,
) {

  private val automation = BluetoothAutomation(context)
  private val presence = BluetoothPresence()
  private var pendingStart: Job? = null
  private var pendingStop: Job? = null

  /** Reject a snapshot if a newer live event arrived while it was being read. */
  @MainThread fun revision(id: Int): Long = presence.revision(id)

  @MainThread
  fun onConnected(associationId: Int) {
    if (associationId !in automation.associationIds) return
    if (
        pendingStart?.isActive != true &&
            pendingStop?.isActive != true &&
            !serviceLauncher.isBluetoothOwned()
    ) {
      // A manual stop or a failed start leaves already-connected devices ineligible until they
      // reconnect, but a new connection can claim the next session.
      presence.releaseActiveDevice()
    }
    if (!presence.recordConnected(associationId)) return
    pendingStop?.cancel()
    pendingStart = appScope.launch(context = dispatchers.main) { startProxy(associationId) }
  }

  @MainThread
  fun onDisconnected(associationId: Int) {
    if (associationId in automation.associationIds) onRemoved(associationId)
  }

  @MainThread
  fun onRemoved(associationId: Int, immediately: Boolean = false) {
    val activeDisconnected = presence.recordDisconnected(associationId)
    if (immediately) {
      onMonitoringUnavailable()
    } else if (activeDisconnected) {
      pendingStart?.cancel()
      pendingStop?.cancel()
      pendingStop =
          appScope.launch(context = dispatchers.main) {
            delay(DISCONNECT_GRACE_MS)
            if (presence.finishDisconnect(associationId)) {
              serviceLauncher.stopForegroundFromBluetooth()
              // Reserve the next owner on the main thread before waiting for proxy cleanup.
              val nextId = presence.claimStandby(automation.associationIds)
              if (nextId != null) {
                pendingStart = appScope.launch(context = dispatchers.main) { startProxy(nextId) }
              }
            }
          }
    }
  }

  @MainThread
  fun onMonitoringUnavailable() {
    presence.clear()
    pendingStart?.cancel()
    pendingStop?.cancel()
    serviceLauncher.stopForegroundFromBluetooth()
  }

  private suspend fun startProxy(associationId: Int) {
    val ready =
        withTimeoutOrNull(HANDOFF_TIMEOUT_MS) {
          serviceLauncher.awaitBluetoothShutdown()
          true
        }
    if (ready != true) {
      Timber.w { "Previous proxy session did not finish shutting down" }
      showStartError()
      return
    }
    if (!presence.isActiveAndConnected(associationId)) return
    if (tileHandler.getOverallStatus() != RunningStatus.NotRunning) return
    var blockers = requirements.blockers()
    // Wi-Fi can still be initializing when the phone reconnects immediately after boot.
    var wifiChecks = 0
    while (blockers.singleOrNull() == HotspotStartBlocker.WIFI && wifiChecks < 3) {
      delay(1_000L)
      blockers = requirements.blockers()
      wifiChecks++
    }
    // Setup can be disabled while requirements are being checked.
    if (!presence.isActiveAndConnected(associationId)) return
    if (tileHandler.getOverallStatus() != RunningStatus.NotRunning) return
    if (blockers.isNotEmpty()) {
      Timber.w { "Bluetooth automation could not start the proxy: $blockers" }
      showStartError()
      return
    }

    try {
      serviceLauncher.startForegroundFromBluetooth()
    } catch (error: IllegalStateException) {
      Timber.e(error) { "Bluetooth automation could not start the proxy" }
      showStartError()
    } catch (error: SecurityException) {
      Timber.e(error) { "Bluetooth automation lacks permission to start the proxy" }
      showStartError()
    }
  }

  private suspend fun showStartError() {
    errorLauncher.showError(
        IllegalStateException(context.getString(R.string.bluetooth_automation_blocked)),
    )
  }

  private companion object {
    private const val DISCONNECT_GRACE_MS = 2_000L
    private const val HANDOFF_TIMEOUT_MS = 15_000L
  }
}
