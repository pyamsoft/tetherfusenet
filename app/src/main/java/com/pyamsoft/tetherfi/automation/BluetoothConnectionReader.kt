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
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.net.MacAddress
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresPermission
import com.pyamsoft.tetherfi.core.Timber
import kotlin.coroutines.resume
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
internal class BluetoothConnectionReader(private val context: Context) {

  private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter

  /** A missing or null result means Bluetooth could not answer for that device. */
  @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
  suspend fun readConnections(addresses: Collection<MacAddress>): Map<MacAddress, Boolean?> {
    val radio = adapter ?: return emptyMap()
    return try {
      when (radio.state) {
        BluetoothAdapter.STATE_OFF -> addresses.associateWith { false }
        BluetoothAdapter.STATE_ON -> {
          if (Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
            addresses.associateWith { address ->
              val device = radio.getRemoteDevice(address.toByteArray())
              device.isConnected(BluetoothDevice.TRANSPORT_BREDR) ||
                  device.isConnected(BluetoothDevice.TRANSPORT_LE)
            }
          } else {
            readCarAudioProfiles(radio, addresses)
          }
        }
        else -> emptyMap()
      }
    } catch (error: SecurityException) {
      Timber.e(error) { "Cannot read the Bluetooth connection" }
      emptyMap()
    }
  }

  // Android 16.0 exposes snapshots of the standard car audio profiles.
  @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
  private suspend fun readCarAudioProfiles(
      adapter: BluetoothAdapter,
      addresses: Collection<MacAddress>,
  ): Map<MacAddress, Boolean?> = coroutineScope {
    val results =
        listOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP)
            .map { profile ->
              async {
                withTimeoutOrNull(PROFILE_TIMEOUT_MS) { readProfile(adapter, profile) }
              }
            }
            .awaitAll()
    addresses.associateWith { address ->
      val text = address.toString()
      when {
        results.any { profile -> profile?.any { it.equals(text, ignoreCase = true) } == true } ->
            true
        results.any { it == null } -> null
        else -> false
      }
    }
  }

  @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
  private suspend fun readProfile(
      adapter: BluetoothAdapter,
      profile: Int,
  ): List<String>? = suspendCancellableCoroutine { continuation ->
    val listener =
        object : BluetoothProfile.ServiceListener {
          override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            val connected =
                try {
                  proxy.connectedDevices.map { it.address }
                } catch (error: SecurityException) {
                  Timber.e(error) { "Cannot read a Bluetooth audio profile" }
                  null
                } finally {
                  adapter.closeProfileProxy(profile, proxy)
                }
            if (continuation.isActive) continuation.resume(connected)
          }

          override fun onServiceDisconnected(profile: Int) {
            if (continuation.isActive) continuation.resume(null)
          }
        }
    if (!adapter.getProfileProxy(context, listener, profile)) {
      continuation.resume(null)
    }
  }

  private companion object {
    private const val PROFILE_TIMEOUT_MS = 2_000L
  }
}
