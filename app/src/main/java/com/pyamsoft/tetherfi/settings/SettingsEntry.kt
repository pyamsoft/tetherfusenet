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

package com.pyamsoft.tetherfi.settings

import android.os.Build
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.pyamsoft.pydroid.ui.inject.rememberComposableInjector
import com.pyamsoft.pydroid.ui.util.rememberNotNull
import com.pyamsoft.tetherfi.automation.BluetoothAutomationSettings

@Composable
fun SettingsEntry(
    modifier: Modifier = Modifier,
    topPadding: Dp,
    lazyListState: LazyListState,
) {
  val component = rememberComposableInjector { SettingsInjector() }
  val appEnvironment = rememberNotNull(component.appEnvironment)

  SettingsScreen(
      modifier = modifier,
      topPadding = topPadding,
      appEnvironment = appEnvironment,
      listState = lazyListState,
      bluetoothAutomation =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            { BluetoothAutomationSettings() }
          } else {
            null
          },
  )
}
