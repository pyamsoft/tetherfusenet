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

package com.pyamsoft.tetherfi.service

import android.app.Service
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.pyamsoft.tetherfi.core.Timber
import com.pyamsoft.tetherfi.server.broadcast.BroadcastStatus
import com.pyamsoft.tetherfi.server.proxy.ProxyStatus
import com.pyamsoft.tetherfi.server.status.RunningStatus
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import org.jetbrains.annotations.VisibleForTesting

@Singleton
class ServiceLauncher
@Inject
@VisibleForTesting
constructor(
    private val context: Context,
    private val foregroundServiceClass: Class<out Service>,
    private val wiDiStatus: BroadcastStatus,
    private val proxyStatus: ProxyStatus,
) {

  private val foregroundService by lazy { Intent(context, foregroundServiceClass) }
  private var bluetoothOwned = false
  private var manuallyStarted = false
  private var foregroundCreated = false
  private var bluetoothShutdown: CompletableDeferred<Unit>? = null

  /** Start the service */
  @Synchronized
  fun startForeground() {
    Timber.d { "Start Foreground Service!" }
    ContextCompat.startForegroundService(context, foregroundService)
    bluetoothOwned = false
    manuallyStarted = true
  }

  /** Start a session that will be stopped when its selected Bluetooth device disconnects. */
  @Synchronized
  fun startForegroundFromBluetooth() {
    if (manuallyStarted || bluetoothOwned || bluetoothShutdown?.isCompleted == false) return
    ContextCompat.startForegroundService(context, foregroundService)
    bluetoothOwned = true
  }

  @Synchronized
  fun stopForegroundFromBluetooth() {
    if (!bluetoothOwned) return
    if (foregroundCreated) bluetoothShutdown = CompletableDeferred()
    if (!requestForegroundStop()) bluetoothShutdown?.complete(Unit)
  }

  @Synchronized fun isBluetoothOwned(): Boolean = bluetoothOwned

  suspend fun awaitBluetoothShutdown() {
    val pending = synchronized(this) { bluetoothShutdown }
    pending?.await()
  }

  /** Stop the service */
  @Synchronized
  fun stopForeground() {
    requestForegroundStop()
  }

  private fun requestForegroundStop(): Boolean {
    Timber.d { "Stop Foreground Service!" }
    val stopped = context.stopService(foregroundService)
    bluetoothOwned = false
    manuallyStarted = false
    return stopped
  }

  @Synchronized
  fun onForegroundCreated() {
    foregroundCreated = true
  }

  @Synchronized
  fun onForegroundDestroyed(cleanup: Job? = null) {
    foregroundCreated = false
    bluetoothOwned = false
    manuallyStarted = false
    val shutdown = bluetoothShutdown ?: return
    if (cleanup == null) shutdown.complete(Unit)
    else cleanup.invokeOnCompletion { shutdown.complete(Unit) }
  }

  /** If the hotspot is in error state, we reset it so that it can start again */
  fun resetError() {
    stopForeground()

    // Reset status after shutdown
    Timber.d { "Resetting network Status" }
    wiDiStatus.set(RunningStatus.NotRunning, clearError = true)
    proxyStatus.set(RunningStatus.NotRunning, clearError = true)
  }
}
