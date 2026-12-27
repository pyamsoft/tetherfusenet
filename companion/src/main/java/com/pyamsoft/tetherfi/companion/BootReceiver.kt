package com.pyamsoft.tetherfi.companion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log

internal class BootReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (VpnService.prepare(context) == null && PairingStore(context).load() != null) {
      try {
        CompanionVpnService.start(context)
      } catch (e: IllegalStateException) {
        Log.w("TetherFuseCompanion", "Android deferred VPN start", e)
      }
    }
  }
}
