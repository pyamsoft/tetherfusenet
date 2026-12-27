package com.pyamsoft.tetherfi.wireguard

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PairingProtocolTest {
  @get:Rule val temp = TemporaryFolder()

  @Test
  fun codePinsTlsAndCarriesEnrollmentWithoutTransmittingPrivateKeys() {
    val keyStore = createIdentity()
    val code = PairingProtocol.issuePin()
    val pin = PairingProtocol.certificatePin(keyStore.getCertificate("test") as X509Certificate)
    assertTrue(PairingProtocol.isPin(code))
    val keyManagers =
        KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
          init(keyStore, PASSWORD.toCharArray())
        }
    val ssl = SSLContext.getInstance("TLS").apply { init(keyManagers.keyManagers, null, null) }
    val clientKey = Base64.getEncoder().encodeToString(ByteArray(32) { 17 })
    val serverKey = Base64.getEncoder().encodeToString(ByteArray(32) { 42 })
    val loopback = InetAddress.getLoopbackAddress()
    val executor = Executors.newSingleThreadExecutor()
    try {
      ssl.serverSocketFactory.createServerSocket(0, 1, loopback).use { listener ->
        val serve = executor.submit {
          listener.accept().use { peer ->
            peer.soTimeout = 8000
            val output = DataOutputStream(peer.outputStream)
            val enrollment =
                PairingProtocol.readRequest(DataInputStream(peer.inputStream), output, pin) { code }
                    as PairingProtocol.Request.Enroll
            assertEquals(clientKey, enrollment.publicKey)
            PairingProtocol.writeResponse(output, serverKey)
          }
          listener.accept().use { peer ->
            peer.soTimeout = 8000
            assertThrows(PairingProtocol.Rejected::class.java) {
              PairingProtocol.readRequest(
                  DataInputStream(peer.inputStream),
                  DataOutputStream(peer.outputStream),
                  pin,
              ) {
                code
              }
            }
          }
          listener.accept().use { peer ->
            peer.soTimeout = 4000
            assertThrows(IOException::class.java) { (peer as SSLSocket).startHandshake() }
          }
        }
        PairingProtocol.enrollmentTls()
            .socketFactory
            .createSocket(loopback, listener.localPort)
            .use { peer ->
              peer.soTimeout = 8000
              (peer as SSLSocket).startHandshake()
              assertEquals(
                  serverKey,
                  PairingProtocol.enroll(
                      DataInputStream(peer.inputStream),
                      DataOutputStream(peer.outputStream),
                      PairingProtocol.certificatePin(
                          peer.session.peerCertificates[0] as X509Certificate,
                      ),
                      code,
                      clientKey,
                  ),
              )
            }
        val wrongCode = (if (code.first() == '0') '1' else '0') + code.drop(1)
        PairingProtocol.enrollmentTls()
            .socketFactory
            .createSocket(loopback, listener.localPort)
            .use { peer ->
              peer.soTimeout = 8000
              assertThrows(PairingProtocol.Rejected::class.java) {
                PairingProtocol.enroll(
                    DataInputStream(peer.inputStream),
                    DataOutputStream(peer.outputStream),
                    pin,
                    wrongCode,
                    clientKey,
                )
              }
            }
        val wrongPin = pin.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        PairingProtocol.pinnedTls(wrongPin)
            .socketFactory
            .createSocket(loopback, listener.localPort)
            .use { peer ->
              peer.soTimeout = 4000
              assertThrows(SSLException::class.java) { (peer as SSLSocket).startHandshake() }
            }
        serve.get(5, TimeUnit.SECONDS)
      }
    } finally {
      executor.shutdownNow()
    }
  }

  private fun createIdentity(): KeyStore {
    val path = File(temp.root, "pairing-test.p12")
    val name =
        if (System.getProperty("os.name").orEmpty().startsWith("Windows")) "keytool.exe"
        else "keytool"
    val tool = File(System.getProperty("java.home"), "bin/$name")
    val process =
        ProcessBuilder(
                tool.absolutePath,
                "-genkeypair",
                "-keyalg",
                "EC",
                "-alias",
                "test",
                "-dname",
                "CN=Pairing Test",
                "-keystore",
                path.absolutePath,
                "-storetype",
                "PKCS12",
                "-storepass",
                PASSWORD,
                "-noprompt",
            )
            .redirectErrorStream(true)
            .start()
    val output = process.inputStream.bufferedReader().use { it.readText() }
    assertEquals(output, 0, process.waitFor())
    return KeyStore.getInstance("PKCS12").apply {
      path.inputStream().use { load(it, PASSWORD.toCharArray()) }
    }
  }

  private companion object {
    const val PASSWORD = "test-only"
  }
}
