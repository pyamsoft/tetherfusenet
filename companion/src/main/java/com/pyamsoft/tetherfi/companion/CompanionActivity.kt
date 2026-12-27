package com.pyamsoft.tetherfi.companion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.pyamsoft.tetherfi.wireguard.PairingProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class CompanionActivity : ComponentActivity() {
  private val store by lazy { PairingStore(this) }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent {
      MaterialTheme(
          colorScheme =
              darkColorScheme(primary = Color(0xFF54DCC1), background = Color(0xFF101816)),
      ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          Setup()
        }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    if (store.load() != null && hasLocalNetworkPermission() && VpnService.prepare(this) == null) {
      CompanionVpnService.start(this)
    }
  }

  private fun hasLocalNetworkPermission(): Boolean =
      Build.VERSION.SDK_INT < 37 ||
          checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) ==
              PackageManager.PERMISSION_GRANTED

  @Composable
  private fun Setup() {
    val scope = rememberCoroutineScope()
    val status by CompanionVpnService.status.collectAsState()
    var paired by remember { mutableStateOf(store.load() != null) }
    var code by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val vpnApproval =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
          if (it.resultCode == RESULT_OK) CompanionVpnService.start(this)
          else message = "Approve the Android VPN request to connect."
        }
    fun enableVpn() {
      val approval = VpnService.prepare(this)
      if (approval == null) CompanionVpnService.start(this) else vpnApproval.launch(approval)
    }
    fun configure() {
      if (paired) {
        enableVpn()
        return
      }
      busy = true
      message = null
      scope.launch {
        try {
          withContext(Dispatchers.IO) {
            val keys = store.loadOrCreateKeys()
            val enrollment = WifiHosts(this@CompanionActivity).pair(keys, code, address)
            store.savePairing(enrollment)
          }
          code = ""
          paired = true
          enableVpn()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          message = e.message ?: "Pairing failed. Check this device’s Wi-Fi and try again."
        } finally {
          busy = false
        }
      }
    }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
          if (granted) configure()
          else message = "Allow local network access to connect to the phone."
        }
    val activate = {
      if (hasLocalNetworkPermission()) configure()
      else permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
      Column(
          modifier =
              Modifier.widthIn(max = 580.dp)
                  .fillMaxWidth()
                  .verticalScroll(rememberScrollState())
                  .padding(28.dp),
          verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        Text(getString(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
        if (paired) {
          Text(
              status.message,
              style = MaterialTheme.typography.titleMedium,
              color = MaterialTheme.colorScheme.primary,
          )
          Text(
              if (status.alwaysOn == true) "Android Always-on VPN is enabled."
              else
                  "Enable Always-on VPN for TetherFuseNet Companion in Android VPN settings so Android can restart it after sleep or reboot.",
          )
          Button(onClick = activate) { Text("Connect now") }
          OutlinedButton(
              onClick = {
                try {
                  startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
                } catch (_: android.content.ActivityNotFoundException) {
                  startActivity(Intent(Settings.ACTION_SETTINGS))
                }
              },
          ) {
            Text("Open Android VPN settings")
          }
          TextButton(
              enabled = !busy,
              onClick = {
                busy = true
                scope.launch {
                  try {
                    withContext(Dispatchers.IO) { store.forget() }
                    stopService(Intent(this@CompanionActivity, CompanionVpnService::class.java))
                    paired = false
                    message = null
                  } catch (e: CancellationException) {
                    throw e
                  } catch (e: Exception) {
                    message = e.message
                  } finally {
                    busy = false
                  }
                }
              },
          ) {
            Text("Forget phone")
          }
        } else {
          Text(
              "Join the phone’s TetherFuseNet Wi-Fi with the Wi-Fi proxy set to None. On the phone, open WireGuard tethering and select Pair device.",
          )
          OutlinedTextField(
              value = code,
              onValueChange = {
                code = it.filter { digit -> digit in '0'..'9' }.take(PairingProtocol.PIN_LENGTH)
              },
              modifier = Modifier.fillMaxWidth(),
              singleLine = true,
              enabled = !busy,
              label = { Text("8-digit pairing PIN") },
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
              textStyle =
                  MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
          )
          OutlinedTextField(
              value = address,
              onValueChange = { address = it.take(15) },
              modifier = Modifier.fillMaxWidth(),
              singleLine = true,
              enabled = !busy,
              label = { Text("Phone IP address (optional)") },
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
          )
          Button(enabled = !busy && PairingProtocol.isPin(code), onClick = activate) {
            Text(if (busy) "Pairing…" else "Pair and connect")
          }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
      }
    }
  }
}
