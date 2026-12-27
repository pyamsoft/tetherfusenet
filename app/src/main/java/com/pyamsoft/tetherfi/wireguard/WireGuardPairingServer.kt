package com.pyamsoft.tetherfi.wireguard

import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive

internal class WireGuardPairingServer {
  private val keyStore by lazy {
    KeyStore.getInstance("AndroidKeyStore").apply {
      load(null)
      if (!containsAlias(KEY_ALIAS)) {
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            .apply {
              initialize(
                  KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                      .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                      // Conscrypt supplies its own digest when it signs a TLS handshake.
                      .setDigests(
                          KeyProperties.DIGEST_NONE,
                          KeyProperties.DIGEST_SHA256,
                          KeyProperties.DIGEST_SHA384,
                          KeyProperties.DIGEST_SHA512,
                      )
                      .build(),
              )
            }
            .generateKeyPair()
      }
    }
  }
  private val ssl by lazy {
    val privateKey = keyStore.getKey(KEY_ALIAS, null) as PrivateKey
    val chain = keyStore.getCertificateChain(KEY_ALIAS).map { it as X509Certificate }.toTypedArray()
    val key =
        object : X509ExtendedKeyManager() {
          override fun getPrivateKey(alias: String?): PrivateKey? = privateKey.takeIf {
            alias == KEY_ALIAS
          }

          override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
              chain.copyOf().takeIf { alias == KEY_ALIAS }

          override fun getClientAliases(
              keyType: String?,
              issuers: Array<out Principal>?,
          ): Array<String>? = null

          override fun chooseClientAlias(
              keyTypes: Array<out String>?,
              issuers: Array<out Principal>?,
              socket: Socket?,
          ): String? = null

          override fun getServerAliases(
              keyType: String?,
              issuers: Array<out Principal>?,
          ): Array<String>? = serverAlias(keyType)?.let { arrayOf(it) }

          override fun chooseServerAlias(
              keyType: String?,
              issuers: Array<out Principal>?,
              socket: Socket?,
          ): String? = serverAlias(keyType)

          override fun chooseEngineServerAlias(
              keyType: String?,
              issuers: Array<out Principal>?,
              engine: SSLEngine?,
          ): String? = serverAlias(keyType)

          private fun serverAlias(keyType: String?): String? = KEY_ALIAS.takeIf {
            keyType == "EC" || keyType?.startsWith("EC_") == true
          }
        }
    SSLContext.getInstance("TLS").apply { init(arrayOf(key), null, null) }
  }
  private val mutableCode = MutableStateFlow<String?>(null)
  val code = mutableCode.asStateFlow()
  private var activeCode: String? = null
  private var expiresAt = 0L
  private var attempts = 0

  @Synchronized
  fun issueCode() {
    val issued = PairingProtocol.issuePin()
    activeCode = issued
    attempts = 0
    expiresAt = SystemClock.elapsedRealtime() + CODE_LIFETIME_MS
    mutableCode.value = issued
  }

  @Synchronized
  fun isCurrent(pin: String): Boolean {
    expireCode()
    return activeCode == pin
  }

  @Synchronized
  private fun claimPin(): String? {
    expireCode()
    if (attempts >= 5) clearCode()
    return activeCode?.also { attempts++ }
  }

  @Synchronized
  fun clearCode() {
    activeCode = null
    mutableCode.value = null
  }

  @Synchronized
  private fun expireCode() {
    if (SystemClock.elapsedRealtime() >= expiresAt) clearCode()
  }

  suspend fun serve(host: String, respond: suspend (PairingProtocol.Request) -> String?) {
    val certificate =
        PairingProtocol.certificatePin(keyStore.getCertificate(KEY_ALIAS) as X509Certificate)
    (ssl.serverSocketFactory.createServerSocket() as SSLServerSocket).use { server ->
      server.reuseAddress = true
      server.soTimeout = 500
      server.enabledProtocols =
          server.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
      server.bind(InetSocketAddress(host, PairingProtocol.PAIRING_PORT))
      while (currentCoroutineContext().isActive) {
        expireCode()
        val client =
            try {
              server.accept() as SSLSocket
            } catch (_: SocketTimeoutException) {
              continue
            }
        client.use {
          try {
            client.soTimeout = PairingProtocol.TIMEOUT_MS
            client.startHandshake()
            client.soTimeout = PairingProtocol.ENROLLMENT_TIMEOUT_MS
            val output = DataOutputStream(client.outputStream)
            val request =
                PairingProtocol.readRequest(
                    DataInputStream(client.inputStream),
                    output,
                    certificate,
                    ::claimPin,
                )
            if (request != null) PairingProtocol.writeResponse(output, respond(request))
          } catch (_: IOException) {
            // A connection can end early when the companion switches Wi-Fi networks.
          }
        }
      }
    }
  }

  private companion object {
    // Existing Keystore keys cannot be granted a new digest authorization.
    const val KEY_ALIAS = "tetherfusenet-wireguard-pairing-v2"
    const val CODE_LIFETIME_MS = 5 * 60 * 1000L
  }
}
