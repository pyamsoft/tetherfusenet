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

import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.os.Build
import androidx.annotation.RequiresApi
import com.pyamsoft.tetherfi.ObjectGraph

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
internal class BluetoothAutomationService : CompanionDeviceService() {

  private val controller by lazy {
    ObjectGraph.ApplicationScope.retrieve(this).bluetoothAutomationController()
  }

  override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
    when (event.event) {
      DevicePresenceEvent.EVENT_BT_CONNECTED -> controller.onConnected(event.associationId)
      DevicePresenceEvent.EVENT_BT_DISCONNECTED -> controller.onDisconnected(event.associationId)
    }
  }
}
