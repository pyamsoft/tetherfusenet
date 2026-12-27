package com.pyamsoft.tetherfi.wireguard

import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.pyamsoft.pydroid.theme.keylines
import com.pyamsoft.tetherfi.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class ClientSetup(@StringRes val label: Int) {
  COMPANION(R.string.wireguard_client_companion),
  STANDARD(R.string.wireguard_client_standard),
}

@Composable
internal fun WireGuardSettings(gateway: WireGuardGateway, modifier: Modifier = Modifier) {
  val scope = rememberCoroutineScope()
  val enabled by gateway.enabled.collectAsState(initial = false)
  val status by gateway.status.collectAsState()
  val paired by gateway.companionPaired.collectAsState(initial = false)
  val code by gateway.pairingCode.collectAsState()
  val pairingError by gateway.pairingError.collectAsState()
  val suggestedHost by gateway.exportHost.collectAsState()
  var ready by remember { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }
  var message by remember { mutableStateOf<String?>(null) }
  var clientSetup by rememberSaveable { mutableStateOf(ClientSetup.COMPANION) }
  var hostOverride by rememberSaveable { mutableStateOf<String?>(null) }
  var pendingExportHost by rememberSaveable { mutableStateOf<String?>(null) }
  val genericError = stringResource(R.string.wireguard_error)
  val exportSuccess = stringResource(R.string.wireguard_exported)
  val title = stringResource(R.string.wireguard_title)

  fun runAction(action: suspend () -> Unit) {
    busy = true
    message = null
    scope.launch {
      try {
        action()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        message = e.message ?: genericError
      } finally {
        busy = false
      }
    }
  }

  LaunchedEffect(gateway) {
    try {
      gateway.load()
      ready = true
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      message = e.message ?: genericError
    }
  }

  val profileMime = remember {
    MimeTypeMap.getSingleton().getMimeTypeFromExtension("conf") ?: "application/octet-stream"
  }
  val export =
      rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(profileMime)) { uri
        ->
        val host = pendingExportHost
        pendingExportHost = null
        if (uri != null && host != null) {
          runAction {
            gateway.export(uri, host)
            message = exportSuccess
          }
        }
      }

  Card(
      modifier = modifier,
      border = BorderStroke(2.dp, MaterialTheme.colorScheme.primaryContainer),
      shape = MaterialTheme.shapes.large,
  ) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(MaterialTheme.keylines.content),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.keylines.baseline),
    ) {
      Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Switch(
            checked = enabled,
            enabled = ready && !busy,
            onCheckedChange = { checked -> runAction { gateway.setEnabled(checked) } },
            modifier = Modifier.semantics { contentDescription = title },
        )
      }
      if (enabled) {
        val current = status
        Text(
            when (current) {
              WireGuardGateway.Status.Waiting -> stringResource(R.string.wireguard_waiting)
              is WireGuardGateway.Status.Listening -> stringResource(R.string.wireguard_listening)
              is WireGuardGateway.Status.Error -> current.reason
            },
        )

        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
          ClientSetup.entries.forEachIndexed { index, option ->
            SegmentedButton(
                selected = clientSetup == option,
                onClick = {
                  clientSetup = option
                  message = null
                },
                shape =
                    SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = ClientSetup.entries.size,
                    ),
            ) {
              Text(stringResource(option.label))
            }
          }
        }

        when (clientSetup) {
          ClientSetup.COMPANION -> {
            if (current is WireGuardGateway.Status.Listening) {
              Text(stringResource(R.string.wireguard_phone_address, current.host))
            }
            Text(
                stringResource(
                    if (paired) R.string.wireguard_device_paired else R.string.wireguard_pair_setup,
                ),
            )
            pairingError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                enabled =
                    !busy && current is WireGuardGateway.Status.Listening && pairingError == null,
                onClick = { runAction { gateway.issuePairingCode() } },
            ) {
              Text(
                  stringResource(
                      if (paired) R.string.wireguard_regenerate_pin
                      else R.string.wireguard_pair_device,
                  ),
              )
            }
            code?.let {
              Text(stringResource(R.string.wireguard_pair_code_label))
              Text(
                  it,
                  fontFamily = FontFamily.Monospace,
                  style = MaterialTheme.typography.titleMedium,
              )
            }
            if (paired) {
              TextButton(enabled = !busy, onClick = { runAction { gateway.removeCompanion() } }) {
                Text(stringResource(R.string.wireguard_remove_device))
              }
            }
          }
          ClientSetup.STANDARD -> {
            val host = hostOverride ?: suggestedHost
            val isValid = isWireGuardAddress(host.trim())
            OutlinedTextField(
                value = host,
                onValueChange = { hostOverride = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.wireguard_export_address)) },
                supportingText = {
                  Text(
                      if (isValid || host.isBlank()) {
                        stringResource(R.string.wireguard_export_port, WireGuardNative.TUNNEL_PORT)
                      } else {
                        stringResource(R.string.wireguard_export_invalid_address)
                      },
                  )
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                singleLine = true,
                isError = host.isNotBlank() && !isValid,
            )
            Text(stringResource(R.string.wireguard_standard_setup))
            Button(
                enabled = ready && !busy && isValid,
                onClick = {
                  pendingExportHost = host.trim()
                  export.launch("TetherFuseNet.conf")
                },
            ) {
              Text(stringResource(R.string.wireguard_export))
            }
          }
        }
      }
      message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
  }
}
