package com.pyamsoft.tetherfi.wireguard

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.util.AtomicFile
import com.pyamsoft.tetherfi.server.broadcast.BroadcastNetworkStatus
import com.pyamsoft.tetherfi.server.broadcast.BroadcastNetworkStatus.ConnectionInfo
import com.pyamsoft.tetherfi.server.clients.WireGuardClientActivity
import com.pyamsoft.tetherfi.server.network.SocketBinder
import com.pyamsoft.tetherfi.server.status.RunningStatus
import com.pyamsoft.tetherfi.server.status.WireGuardServiceStatus
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val DEFAULT_WIFI_DIRECT_ADDRESS = "192.168.49.1"
private const val LAST_HOST = "last_host"

internal fun isWireGuardAddress(address: String): Boolean {
  val octets = address.split('.')
  return octets.size == 4 &&
      octets.all { octet ->
        val value = octet.toIntOrNull() ?: return@all false
        value in 0..255 && value.toString() == octet
      }
}

@Singleton
internal class WireGuardGateway
@Inject
internal constructor(
    private val context: Context,
    private val broadcastStatus: BroadcastNetworkStatus,
    private val socketBinder: SocketBinder,
    private val clientActivity: WireGuardClientActivity,
    private val serviceStatus: WireGuardServiceStatus,
) {
  private val profileFile by lazy {
    AtomicFile(File(context.noBackupFilesDir, "wireguard-profile"))
  }
  private val networkPreferences by lazy {
    context.getSharedPreferences("wireguard-network", Context.MODE_PRIVATE)
  }
  private val mutableExportHost = MutableStateFlow(DEFAULT_WIFI_DIRECT_ADDRESS)
  val exportHost = mutableExportHost.asStateFlow()
  private val connectivity by lazy { context.getSystemService(ConnectivityManager::class.java) }
  private val profileLock = Mutex()
  private var loaded = false
  private val profile = MutableStateFlow<Profile?>(null)
  val enabled = profile.map { it?.enabled == true }.distinctUntilChanged()
  val companionPaired = profile.map { it?.companionKey != null }.distinctUntilChanged()
  private val pairing = WireGuardPairingServer()
  val pairingCode = pairing.code
  private val mutablePairingError = MutableStateFlow<String?>(null)
  val pairingError = mutablePairingError.asStateFlow()

  private val mutableStatus = MutableStateFlow<Status>(Status.Waiting)
  val status = mutableStatus.asStateFlow()

  private fun updateStatus(current: Status = mutableStatus.value) {
    mutableStatus.value = current
    serviceStatus.update(
        enabled = profile.value?.enabled == true,
        status =
            when {
              current is Status.Error -> RunningStatus.ProxyError(IOException(current.reason))
              profile.value?.enabled != true -> RunningStatus.NotRunning
              current is Status.Listening -> RunningStatus.Running
              else -> RunningStatus.Starting
            },
    )
  }

  sealed interface Status {
    data object Waiting : Status

    data class Listening(val host: String) : Status

    data class Error(val reason: String) : Status
  }

  private class Profile(
      val enabled: Boolean,
      val host: Keys,
      val client: Keys,
      val companionKey: String?,
  )

  private class Keys(val privateKey: String, val publicKey: String) {
    companion object {
      fun generate(): Keys {
        val keys =
            WireGuardNative.generateKeyPair()?.split('\n')
                ?: throw IOException("Could not generate WireGuard keys")
        return Keys(keys[0], keys[1])
      }
    }
  }

  private fun loadProfile() {
    if (loaded) return
    try {
      val fields = profileFile.readFully().decodeToString().split('\n')
      if (fields.size !in 5..6) throw IOException("Could not read the WireGuard profile")
      val enabled =
          fields[0].toBooleanStrictOrNull()
              ?: throw IOException("Could not read the WireGuard profile")
      profile.value =
          Profile(
              enabled,
              Keys(fields[1], fields[2]),
              Keys(fields[3], fields[4]),
              fields.getOrNull(5)?.ifEmpty { null },
          )
    } catch (_: FileNotFoundException) {
      // A profile is created the first time WireGuard is enabled.
    }
    mutableExportHost.value =
        networkPreferences.getString(LAST_HOST, null)?.takeIf(::isWireGuardAddress)
            ?: DEFAULT_WIFI_DIRECT_ADDRESS
    loaded = true
    updateStatus()
  }

  suspend fun load() = withContext(Dispatchers.IO) { profileLock.withLock { loadProfile() } }

  suspend fun setEnabled(enabled: Boolean) =
      withContext(Dispatchers.IO) {
        profileLock.withLock {
          loadProfile()
          val existing = profile.value
          if ((existing?.enabled == true) == enabled) return@withLock
          val updated =
              Profile(
                  enabled,
                  existing?.host ?: Keys.generate(),
                  existing?.client ?: Keys.generate(),
                  existing?.companionKey,
              )
          saveProfile(updated)
        }
      }

  private fun saveProfile(updated: Profile) {
    val data =
        listOf(
                updated.enabled.toString(),
                updated.host.privateKey,
                updated.host.publicKey,
                updated.client.privateKey,
                updated.client.publicKey,
                updated.companionKey.orEmpty(),
            )
            .joinToString("\n")
    val output = profileFile.startWrite()
    try {
      output.write(data.encodeToByteArray())
      profileFile.finishWrite(output)
    } catch (e: IOException) {
      profileFile.failWrite(output)
      throw e
    }
    profile.value = updated
    updateStatus()
  }

  suspend fun issuePairingCode() =
      withContext(Dispatchers.IO) {
        profileLock.withLock {
          if (status.value !is Status.Listening || mutablePairingError.value != null) {
            throw IOException("Start TetherFuseNet before pairing")
          }
          pairing.issueCode()
        }
      }

  private fun installCompanionPeer(key: String?) {
    val error =
        WireGuardNative.setCompanionPeer(
            key.orEmpty(),
            PairingProtocol.CLIENT_IPV4,
            PairingProtocol.CLIENT_IPV6,
        )
    if (error != null) throw IOException(error)
  }

  suspend fun removeCompanion() =
      withContext(Dispatchers.IO) {
        profileLock.withLock {
          val config = profile.value ?: return@withLock
          setCompanionPeer(config, null)
          pairing.clearCode()
        }
      }

  private fun setCompanionPeer(config: Profile, key: String?) {
    val listening = status.value is Status.Listening
    if (listening) installCompanionPeer(key)
    try {
      saveProfile(Profile(config.enabled, config.host, config.client, key))
    } catch (e: IOException) {
      if (listening) {
        try {
          installCompanionPeer(config.companionKey)
        } catch (rollback: IOException) {
          e.addSuppressed(rollback)
        }
      }
      throw e
    }
  }

  private suspend fun pairingResponse(request: PairingProtocol.Request): String? =
      profileLock.withLock {
        val config = profile.value?.takeIf { it.enabled } ?: return@withLock null
        if (status.value !is Status.Listening) return@withLock null
        if (request is PairingProtocol.Request.Probe) {
          return@withLock config.host.publicKey.takeIf { request.publicKey == config.companionKey }
        }
        if (
            request is PairingProtocol.Request.Enroll &&
                pairing.isCurrent(request.pin) &&
                request.publicKey != config.host.publicKey &&
                request.publicKey != config.client.publicKey
        ) {
          if (request.publicKey != config.companionKey) setCompanionPeer(config, request.publicKey)
          pairing.clearCode()
          return@withLock config.host.publicKey
        }
        null
      }

  suspend fun export(uri: Uri, host: String) =
      withContext(Dispatchers.IO) {
        profileLock.withLock {
          loadProfile()
          val config =
              profile.value?.takeIf { it.enabled } ?: throw IOException("Enable WireGuard first")
          val address = host.trim()
          if (!isWireGuardAddress(address)) throw IOException("Enter a valid IPv4 address")
          val text =
              """
        [Interface]
        PrivateKey = ${config.client.privateKey}
        Address = $CLIENT_IPV4/32, $CLIENT_IPV6/128
        DNS = 1.1.1.1, 2606:4700:4700::1111
        MTU = 1280

        [Peer]
        PublicKey = ${config.host.publicKey}
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = $address:${WireGuardNative.TUNNEL_PORT}
        PersistentKeepalive = 25
      """
                  .trimIndent() + "\n"
          val output =
              context.contentResolver.openOutputStream(uri, "wt")
                  ?: throw IOException("Could not create the WireGuard configuration file")
          output.use { it.write(text.encodeToByteArray()) }
        }
      }

  private fun defaultNetworkChanges() = callbackFlow {
    val manager = checkNotNull(connectivity)
    val callback =
        object : ConnectivityManager.NetworkCallback() {
          override fun onAvailable(network: Network) {
            trySend(network.networkHandle)
          }

          override fun onLost(network: Network) {
            trySend(manager.activeNetwork?.networkHandle ?: 0L)
          }
        }
    trySend(manager.activeNetwork?.networkHandle ?: 0L)
    manager.registerDefaultNetworkCallback(callback)
    awaitClose { manager.unregisterNetworkCallback(callback) }
  }

  private suspend fun listen(host: String, config: Profile) {
    var started = false
    try {
      socketBinder.withMobileDataNetworkActive { binder ->
        val preferred = binder.resolvePreferredNetwork()?.networkHandle ?: 0L
        val current =
            preferred.takeIf { it != 0L } ?: connectivity?.activeNetwork?.networkHandle ?: 0L
        val error =
            WireGuardNative.start(
                host,
                config.host.privateKey,
                config.client.publicKey,
                CLIENT_IPV4,
                CLIENT_IPV6,
                WireGuardNative.TUNNEL_PORT,
                preferred,
                current,
            )
        if (error != null) throw IOException(error)
        started = true
        clientActivity.monitor(WireGuardNative::latestPacketTime)
        profileLock.withLock {
          installCompanionPeer(profile.value?.companionKey)
          if (mutableExportHost.value != host) {
            networkPreferences.edit().putString(LAST_HOST, host).apply()
            mutableExportHost.value = host
          }
          updateStatus(Status.Listening(host))
        }
        mutablePairingError.value = null
        coroutineScope {
          launch {
            try {
              pairing.serve(host, ::pairingResponse)
            } catch (e: CancellationException) {
              throw e
            } catch (_: Exception) {
              mutablePairingError.value = "Could not start Wi-Fi pairing"
              pairing.clearCode()
            }
          }
          combine(binder.preferredNetworkChanges(), defaultNetworkChanges()) { network, default ->
                val handle = network?.networkHandle ?: 0L
                handle to (if (handle == 0L) default else handle)
              }
              .distinctUntilChanged()
              .collect { (network, route) ->
                WireGuardNative.updateNetwork(network, route)
              }
        }
      }
    } finally {
      if (started) {
        withContext(NonCancellable) {
          profileLock.withLock {
            updateStatus(Status.Waiting)
            pairing.clearCode()
            clientActivity.stop()
            WireGuardNative.stop()
          }
        }
      }
    }
  }

  suspend fun run(): Unit =
      withContext(Dispatchers.IO) {
        try {
          load()
          combine(profile, broadcastStatus.onConnectionInfoChanged()) { config, connection ->
                config
                    ?.takeIf { it.enabled }
                    ?.let {
                      (connection as? ConnectionInfo.Connected)?.hostName?.let { host ->
                        host to config
                      }
                    }
              }
              .distinctUntilChanged { old, new ->
                old?.first == new?.first &&
                    old?.second?.host === new?.second?.host &&
                    old?.second?.client === new?.second?.client
              }
              .collectLatest { request ->
                updateStatus(Status.Waiting)
                if (request == null) return@collectLatest
                try {
                  serviceStatus.withTransport { listen(request.first, request.second) }
                } catch (e: CancellationException) {
                  throw e
                } catch (e: Exception) {
                  updateStatus(Status.Error(e.message ?: "Could not start WireGuard"))
                }
              }
        } catch (e: IOException) {
          updateStatus(Status.Error(e.message ?: "Could not load the WireGuard profile"))
        }
      }

  companion object {
    private const val CLIENT_IPV4 = "10.215.67.2"
    private const val CLIENT_IPV6 = "fd84:36ea:6f51::2"
  }
}
