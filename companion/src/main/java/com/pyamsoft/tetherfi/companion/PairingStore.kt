package com.pyamsoft.tetherfi.companion

import android.content.Context
import com.pyamsoft.tetherfi.wireguard.WireGuardNative
import java.io.IOException
import java.util.Base64

internal class PairingStore(context: Context) {
  private val preferences = context.getSharedPreferences("companion-pairing", Context.MODE_PRIVATE)

  class Keys(val privateKey: String, val publicKey: String)

  class Profile(
      val keys: Keys,
      val certificatePin: ByteArray,
      val serverKey: String,
      val lastAddress: String?,
  )

  fun load(): Profile? {
    val keys = loadKeys() ?: return null
    val pin = preferences.getString(PIN, null) ?: return null
    val serverKey = preferences.getString(SERVER, null) ?: return null
    return Profile(
        keys,
        Base64.getDecoder().decode(pin),
        serverKey,
        preferences.getString(ADDRESS, null),
    )
  }

  fun loadOrCreateKeys(): Keys {
    loadKeys()?.let {
      return it
    }
    val pair =
        WireGuardNative.generateKeyPair()?.split('\n')
            ?: throw IOException("Could not generate WireGuard keys")
    val keys = Keys(pair[0], pair[1])
    if (
        !preferences
            .edit()
            .putString(PRIVATE, keys.privateKey)
            .putString(PUBLIC, keys.publicKey)
            .commit()
    ) {
      throw IOException("Could not save WireGuard keys")
    }
    return keys
  }

  private fun loadKeys(): Keys? {
    val privateKey = preferences.getString(PRIVATE, null) ?: return null
    val publicKey = preferences.getString(PUBLIC, null) ?: return null
    return Keys(privateKey, publicKey)
  }

  fun savePairing(enrollment: WifiHosts.Enrollment) {
    if (
        !preferences
            .edit()
            .putString(PIN, Base64.getEncoder().encodeToString(enrollment.certificate))
            .putString(SERVER, enrollment.serverKey)
            .putString(ADDRESS, enrollment.address.hostAddress)
            .commit()
    ) {
      throw IOException("Could not save the phone pairing")
    }
  }

  fun forget() {
    if (!preferences.edit().clear().commit()) throw IOException("Could not remove the pairing")
  }

  private companion object {
    const val PRIVATE = "private_key"
    const val PUBLIC = "public_key"
    const val PIN = "certificate_pin"
    const val SERVER = "server_key"
    const val ADDRESS = "last_address"
  }
}
