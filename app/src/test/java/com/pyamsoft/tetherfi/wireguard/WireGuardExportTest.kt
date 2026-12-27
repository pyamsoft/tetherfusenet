package com.pyamsoft.tetherfi.wireguard

import android.app.Application
import android.net.Uri
import android.os.Build
import com.pyamsoft.tetherfi.server.broadcast.BroadcastNetworkStatus
import com.pyamsoft.tetherfi.server.clients.WireGuardClientActivity
import com.pyamsoft.tetherfi.server.status.RunningStatus
import com.pyamsoft.tetherfi.server.status.WireGuardServiceStatus
import java.io.File
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.TIRAMISU], application = Application::class)
class WireGuardExportTest {

  @Test
  fun exportsWithSharingStoppedAndNoConnectedClient() = runTest {
    val context = RuntimeEnvironment.getApplication()
    File(context.noBackupFilesDir, "wireguard-profile")
        .writeText("true\nhost-private\nhost-public\nclient-private\nclient-public\n")
    val gateway =
        WireGuardGateway(
            context = context,
            broadcastStatus =
                object : BroadcastNetworkStatus {
                  override fun getCurrentStatus() = RunningStatus.NotRunning

                  override fun onStatusChanged() = flowOf(RunningStatus.NotRunning)

                  override fun onGroupInfoChanged() = flowOf(BroadcastNetworkStatus.GroupInfo.Empty)

                  override fun onConnectionInfoChanged() =
                      flowOf(BroadcastNetworkStatus.ConnectionInfo.Empty)
                },
            socketBinder = { error("Export must not start networking") },
            clientActivity = WireGuardClientActivity(),
            serviceStatus = WireGuardServiceStatus(),
        )
    val target = File(context.cacheDir, "TetherFuseNet.conf")

    assertEquals(WireGuardGateway.Status.Waiting, gateway.status.value)
    gateway.export(Uri.fromFile(target), "192.168.49.7")

    val profile = target.readText()
    assertContains(profile, "PrivateKey = client-private")
    assertContains(profile, "PublicKey = host-public")
    assertContains(profile, "Endpoint = 192.168.49.7:51820")
    assertEquals(WireGuardGateway.Status.Waiting, gateway.status.value)
  }
}
