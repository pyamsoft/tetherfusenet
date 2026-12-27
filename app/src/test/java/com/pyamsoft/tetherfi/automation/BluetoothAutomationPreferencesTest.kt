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
import android.content.Context
import android.os.Build
import kotlin.test.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.TIRAMISU], application = Application::class)
class BluetoothAutomationPreferencesTest {

  private val context = RuntimeEnvironment.getApplication()
  private val preferences =
      context.getSharedPreferences("bluetooth_automation", Context.MODE_PRIVATE)

  @Test
  fun `the existing single device remains selected after updating`() {
    preferences.edit().putInt("association_id", 42).apply()

    assertEquals(setOf(42), BluetoothAutomation(context).associationIds)
  }

  @Test
  fun `removing all devices does not revive a legacy selection`() {
    preferences
        .edit()
        .putInt("association_id", 42)
        .putStringSet("association_ids", emptySet())
        .apply()

    assertEquals(emptySet(), BluetoothAutomation(context).associationIds)
  }
}
