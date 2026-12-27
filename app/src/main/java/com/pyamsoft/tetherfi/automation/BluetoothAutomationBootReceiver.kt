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

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager
import com.pyamsoft.tetherfi.core.Timber

internal class BluetoothAutomationBootReceiver : BroadcastReceiver() {

  override fun onReceive(context: Context, intent: Intent) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return
    if (
        intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
    )
        return
    if (context.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return
    if (BluetoothAutomation(context).associationIds.isEmpty()) return

    try {
      BluetoothPollingService.start(context)
    } catch (error: IllegalStateException) {
      Timber.e(error) { "Could not start Bluetooth polling after startup" }
    } catch (error: SecurityException) {
      Timber.e(error) { "Bluetooth polling permissions are missing after startup" }
    }
  }
}
