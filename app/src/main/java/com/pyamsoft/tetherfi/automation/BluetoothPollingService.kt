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

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.pyamsoft.tetherfi.ObjectGraph
import com.pyamsoft.tetherfi.R
import com.pyamsoft.tetherfi.core.Timber
import com.pyamsoft.tetherfi.main.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
internal class BluetoothPollingService : Service() {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val automation by lazy { BluetoothAutomation(this) }
  private val controller by lazy {
    ObjectGraph.ApplicationScope.retrieve(this).bluetoothAutomationController()
  }
  private var pollJob: Job? = null
  private var wakeLock: PowerManager.WakeLock? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val seconds = automation.pollIntervalSeconds
    startForeground(
        NOTIFICATION_ID,
        notification(seconds),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
    )
    pollJob?.cancel()
    pollJob = scope.launch { poll(seconds * 1_000L, startId) }
    return START_STICKY
  }

  private suspend fun poll(intervalMs: Long, startId: Int) {
    val manager = getSystemService(CompanionDeviceManager::class.java)
    if (automation.associationIds.isEmpty() || manager == null) {
      controller.onMonitoringUnavailable()
      stopSelf(startId)
      return
    }

    try {
      automation.restoreObservations(manager)

      // A foreground service alone does not keep its timer running when the CPU sleeps.
      if (wakeLock?.isHeld != true) {
        wakeLock =
            getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:BluetoothPolling")
                ?.apply { acquire() }
      }

      val reader = BluetoothConnectionReader(this)
      while (currentCoroutineContext().isActive) {
        val startedAt = SystemClock.elapsedRealtime()
        if (
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
                PackageManager.PERMISSION_GRANTED
        ) {
          break
        }

        val devices =
            automation
                .selected(manager)
                .mapNotNull { association ->
                  association.deviceMacAddress?.let { association.id to it }
                }
                .toMap()
        if (devices.isEmpty()) break
        (automation.associationIds - devices.keys).forEach { controller.onRemoved(it) }

        val revisions = devices.keys.associateWith { controller.revision(it) }
        val snapshot = reader.readConnections(devices.values)
        for ((id, address) in devices) {
          if (revisions[id] != controller.revision(id)) continue
          when (snapshot[address]) {
            true -> controller.onConnected(id)
            false -> controller.onDisconnected(id)
            null -> Unit
          }
        }
        delay((intervalMs - (SystemClock.elapsedRealtime() - startedAt)).coerceAtLeast(1L))
      }
    } catch (error: SecurityException) {
      Timber.e(error) { "Bluetooth polling permission was revoked" }
    }
    controller.onMonitoringUnavailable()
    stopSelf(startId)
  }

  private fun notification(seconds: Int): Notification {
    val manager = getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
        NotificationChannel(
            CHANNEL_ID,
            getString(R.string.bluetooth_automation_title),
            NotificationManager.IMPORTANCE_LOW,
        ),
    )
    val openApp =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    return Notification.Builder(this, CHANNEL_ID)
        .setSmallIcon(com.pyamsoft.tetherfi.service.R.drawable.ic_wifi_tethering_24)
        .setContentTitle(getString(R.string.bluetooth_automation_title))
        .setContentText(getString(R.string.bluetooth_automation_polling, seconds))
        .setContentIntent(openApp)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .build()
  }

  override fun onDestroy() {
    scope.cancel()
    wakeLock?.takeIf { it.isHeld }?.release()
    wakeLock = null
    super.onDestroy()
  }

  companion object {
    private const val CHANNEL_ID = "bluetooth_automation_polling"
    private const val NOTIFICATION_ID = 4102

    fun start(context: Context) {
      ContextCompat.startForegroundService(
          context,
          Intent(context, BluetoothPollingService::class.java),
      )
    }

    fun stop(context: Context) {
      context.stopService(Intent(context, BluetoothPollingService::class.java))
    }
  }
}
