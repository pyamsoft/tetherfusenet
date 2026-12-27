package com.pyamsoft.tetherfi.companion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.pyamsoft.tetherfi.wireguard.PairingProtocol
import com.pyamsoft.tetherfi.wireguard.WireGuardNative
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal class CompanionVpnService : VpnService() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val wake = Channel<Unit>(Channel.CONFLATED)
  private val resumed = AtomicBoolean()
  private val screenOffAt = AtomicLong()
  private var monitor: Job? = null
  private val store by lazy { PairingStore(this) }
  private val wifi by lazy { WifiHosts(this) }
  private val notifications by lazy {
    checkNotNull(getSystemService(NotificationManager::class.java))
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    notifications.createNotificationChannel(
        NotificationChannel(CHANNEL, "TetherFuseNet VPN", NotificationManager.IMPORTANCE_LOW),
    )
    val active = monitor?.isActive == true
    val notification =
        notification(if (active) mutableStatus.value.message else "Waiting for TetherFuseNet Wi-Fi")
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      startForeground(
          NOTIFICATION,
          notification,
          ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
      )
    } else {
      startForeground(NOTIFICATION, notification)
    }
    val paired = store.load() != null
    if (prepare(this) != null || !paired) {
      update(if (!paired) "Pair a phone to connect" else "Approve the VPN in Companion")
      stopSelf(startId)
      return START_NOT_STICKY
    }
    if (!active) {
      update("Waiting for paired TetherFuseNet Wi-Fi")
      monitor = scope.launch {
        // A replacement service waits for the old service to close its native tunnel.
        owner.withLock { watchWifi() }
      }
    }
    wake.trySend(Unit)
    return START_STICKY
  }

  private fun notification(text: String): Notification {
    val open =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, CompanionActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
    return Notification.Builder(this, CHANNEL)
        .setContentTitle(getString(R.string.app_name))
        .setContentText(text)
        .setSmallIcon(R.drawable.ic_tether)
        .setContentIntent(open)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .build()
  }

  private fun update(text: String) {
    val current =
        VpnStatus(text, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) isAlwaysOn else null)
    if (mutableStatus.value != current) {
      mutableStatus.value = current
      notifications.notify(NOTIFICATION, notification(text))
    }
  }

  private val screen =
      object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
          val now = SystemClock.elapsedRealtime()
          when (intent.action) {
            Intent.ACTION_SCREEN_OFF -> screenOffAt.set(now)
            Intent.ACTION_SCREEN_ON -> {
              val since = screenOffAt.getAndSet(0L)
              if (since == 0L || now - since >= 15_000L) resumed.set(true)
              wake.trySend(Unit)
            }
            Intent.ACTION_USER_PRESENT -> wake.trySend(Unit)
          }
        }
      }

  private val networkCallback =
      object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
          wake.trySend(Unit)
        }

        override fun onLost(network: Network) {
          wake.trySend(Unit)
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
          wake.trySend(Unit)
        }
      }

  private suspend fun watchWifi() {
    val profile = store.load() ?: return
    val tls = PairingProtocol.pinnedTls(profile.certificatePin)
    val screenActions =
        IntentFilter().apply {
          addAction(Intent.ACTION_SCREEN_OFF)
          addAction(Intent.ACTION_SCREEN_ON)
          addAction(Intent.ACTION_USER_PRESENT)
        }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      registerReceiver(screen, screenActions, RECEIVER_NOT_EXPORTED)
    } else {
      @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(screen, screenActions)
    }
    try {
      wifi.connectivity.registerNetworkCallback(WifiHosts.request, networkCallback)
      try {
        followWifi(profile, tls)
      } finally {
        wifi.connectivity.unregisterNetworkCallback(networkCallback)
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      update(e.message ?: "Could not monitor Wi-Fi")
      stopSelf()
    } finally {
      unregisterReceiver(screen)
      WireGuardNative.stopClient()
    }
  }

  private class ActiveTunnel(val host: WifiHosts.Host, val recovery: TunnelRecovery)

  private suspend fun followWifi(profile: PairingStore.Profile, tls: javax.net.ssl.SSLContext) {
    var tunnel: ActiveTunnel? = null
    while (currentCoroutineContext().isActive) {
      val candidates = wifi.snapshot(profile.lastAddress?.let { WifiHosts.parseAddress(it) })
      val now = SystemClock.elapsedRealtime()
      val woke = resumed.getAndSet(false)
      val active = tunnel
      if (
          active != null &&
              (active.host !in candidates ||
                  active.recovery.shouldRebuild(now, woke, WireGuardNative.clientHandshakeTime()))
      ) {
        WireGuardNative.stopClient()
        tunnel = null
      }

      if (tunnel == null) {
        val host = findPairedHost(candidates, tls, profile)
        currentCoroutineContext().ensureActive()
        if (host != null) {
          try {
            establish(host, profile)
            tunnel = ActiveTunnel(host, TunnelRecovery(SystemClock.elapsedRealtime()))
          } catch (e: Exception) {
            update(e.message ?: "Could not start WireGuard. Retrying.")
          }
        } else {
          update("Waiting for paired TetherFuseNet Wi-Fi")
        }
      }
      tunnel?.let {
        update(
            if (it.recovery.connected) "WireGuard connected"
            else "Waiting for the WireGuard handshake",
        )
      }
      val interval = if (tunnel?.recovery?.connected == false) 2_500L else 10_000L
      withTimeoutOrNull(interval) { wake.receive() }
    }
  }

  private suspend fun findPairedHost(
      candidates: List<WifiHosts.Host>,
      tls: javax.net.ssl.SSLContext,
      profile: PairingStore.Profile,
  ): WifiHosts.Host? {
    for (host in candidates) {
      currentCoroutineContext().ensureActive()
      try {
        if (host.probe(tls, profile.keys.publicKey) == profile.serverKey) return host
      } catch (_: IOException) {
        // The selected Wi-Fi might belong to a different network.
      }
    }
    return null
  }

  private fun establish(host: WifiHosts.Host, profile: PairingStore.Profile) {
    DatagramSocket(null).use { socket ->
      socket.bind(InetSocketAddress(0))
      host.network.bindSocket(socket)
      if (!protect(socket)) throw IOException("Could not protect the WireGuard socket")
      ParcelFileDescriptor.fromDatagramSocket(socket).use { packet ->
        val tun =
            Builder()
                .setSession(getString(R.string.app_name))
                .setMtu(PairingProtocol.MTU)
                .addAddress(PairingProtocol.CLIENT_IPV4, 32)
                .addAddress(PairingProtocol.CLIENT_IPV6, 128)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .addDnsServer("1.1.1.1")
                .addDnsServer("2606:4700:4700::1111")
                .addDisallowedApplication(packageName)
                .setUnderlyingNetworks(arrayOf(host.network))
                .establish() ?: throw IOException("Android did not establish the VPN")
        tun.use {
          val error =
              WireGuardNative.startClient(
                  it.fd,
                  packet.fd,
                  profile.keys.privateKey,
                  profile.serverKey,
                  host.endpoint,
              )
          if (error != null) throw IOException(error)
        }
      }
    }
  }

  override fun onRevoke() {
    scope.cancel()
    update("VPN permission was revoked")
    stopSelf()
  }

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }

  internal data class VpnStatus(val message: String, val alwaysOn: Boolean?)

  companion object {
    private const val CHANNEL = "wireguard"
    private const val NOTIFICATION = 51820
    private val owner = Mutex()
    private val mutableStatus = MutableStateFlow(VpnStatus("VPN is stopped", null))
    val status = mutableStatus.asStateFlow()

    fun start(context: Context) {
      context.startForegroundService(Intent(context, CompanionVpnService::class.java))
    }
  }
}
