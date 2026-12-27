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
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.IBinder
import com.pyamsoft.tetherfi.server.broadcast.BroadcastStatus
import com.pyamsoft.tetherfi.server.proxy.ProxyStatus
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.TIRAMISU])
class ServiceLauncherTest {

  private val context = RecordingContext()
  private val launcher =
      ServiceLauncher(context, TestProxyService::class.java, BroadcastStatus(), ProxyStatus())

  @Test
  fun `duplicate Bluetooth requests start and stop the automatic session only once`() {
    launcher.startForegroundFromBluetooth()
    launcher.startForegroundFromBluetooth()

    assertEquals(1, context.starts)
    assertEquals(0, context.stops)

    launcher.stopForegroundFromBluetooth()
    launcher.stopForegroundFromBluetooth()

    assertEquals(1, context.stops)
  }

  @Test
  fun `a car connection cannot take ownership of a manually started session`() {
    launcher.startForeground()
    launcher.startForegroundFromBluetooth()
    launcher.stopForegroundFromBluetooth()

    assertEquals(1, context.starts)
    assertEquals(0, context.stops)
  }

  @Test
  fun `a later manual session survives the previous Bluetooth owner's disconnect`() {
    launcher.startForegroundFromBluetooth()
    launcher.onForegroundDestroyed()
    launcher.startForeground()
    launcher.stopForegroundFromBluetooth()

    assertEquals(2, context.starts)
    assertEquals(0, context.stops)
  }

  @Test
  fun `Bluetooth handoff waits for service teardown before starting another proxy`() = runTest {
    launcher.startForegroundFromBluetooth()
    launcher.onForegroundCreated()
    launcher.stopForegroundFromBluetooth()

    val next = launch {
      launcher.awaitBluetoothShutdown()
      launcher.startForegroundFromBluetooth()
    }
    runCurrent()
    val cleanup = Job()
    launcher.onForegroundDestroyed(cleanup)
    launcher.startForegroundFromBluetooth()
    runCurrent()

    assertFalse(next.isCompleted)
    assertEquals(1, context.starts)
    assertEquals(1, context.stops)

    cleanup.complete()
    next.join()
    assertEquals(2, context.starts)
  }

  private class RecordingContext : ContextWrapper(RuntimeEnvironment.getApplication()) {
    var starts = 0
    var stops = 0

    override fun startForegroundService(intent: Intent): ComponentName? {
      starts++
      return intent.component
    }

    override fun stopService(intent: Intent): Boolean {
      stops++
      return true
    }
  }

  private class TestProxyService : Service() {
    override fun onBind(intent: Intent): IBinder? = null
  }
}
