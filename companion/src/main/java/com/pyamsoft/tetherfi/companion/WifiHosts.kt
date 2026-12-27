package com.pyamsoft.tetherfi.companion

import android.content.Context
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import com.pyamsoft.tetherfi.wireguard.PairingProtocol
import com.pyamsoft.tetherfi.wireguard.WireGuardNative
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

internal class WifiHosts(context: Context) {
  val connectivity = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
  private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)

  class Enrollment(val certificate: ByteArray, val serverKey: String, val address: Inet4Address)

  data class Host(val network: Network, val address: Inet4Address) {
    val endpoint: String
      get() = "${address.hostAddress}:${WireGuardNative.TUNNEL_PORT}"

    fun probe(ssl: SSLContext, publicKey: String): String? =
        connect(ssl) { socket ->
          PairingProtocol.probe(
              DataInputStream(socket.inputStream),
              DataOutputStream(socket.outputStream),
              publicKey,
          )
        }

    fun enroll(ssl: SSLContext, pin: String, publicKey: String): Enrollment =
        connect(ssl) { socket ->
          socket.soTimeout = PairingProtocol.ENROLLMENT_TIMEOUT_MS
          val certificate =
              PairingProtocol.certificatePin(socket.session.peerCertificates[0] as X509Certificate)
          val serverKey =
              PairingProtocol.enroll(
                  DataInputStream(socket.inputStream),
                  DataOutputStream(socket.outputStream),
                  certificate,
                  pin,
                  publicKey,
              )
          Enrollment(certificate, serverKey, address)
        }

    private inline fun <R> connect(ssl: SSLContext, action: (SSLSocket) -> R): R {
      val ip = checkNotNull(address.hostAddress)
      Socket(Proxy.NO_PROXY).use { raw ->
        network.bindSocket(raw)
        raw.connect(
            InetSocketAddress(address, PairingProtocol.PAIRING_PORT),
            PairingProtocol.TIMEOUT_MS,
        )
        raw.soTimeout = PairingProtocol.TIMEOUT_MS
        (ssl.socketFactory.createSocket(raw, ip, PairingProtocol.PAIRING_PORT, true) as SSLSocket)
            .use { socket ->
              socket.enabledProtocols =
                  socket.supportedProtocols
                      .filter { it == "TLSv1.2" || it == "TLSv1.3" }
                      .toTypedArray()
              socket.startHandshake()
              return action(socket)
            }
      }
    }
  }

  @Suppress("DEPRECATION")
  fun snapshot(fallback: Inet4Address? = null): List<Host> {
    val wifiNetworks =
        connectivity.allNetworks.filter { network ->
          val capabilities = connectivity.getNetworkCapabilities(network)
          capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
              capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
    return wifiNetworks.flatMap { network ->
      val properties = connectivity.getLinkProperties(network) ?: return@flatMap emptyList()
      val addresses = buildSet {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) properties.dhcpServerAddress?.let(::add)
        properties.routes.filter { it.isDefaultRoute }.mapNotNullTo(this) { it.gateway }
        if (wifiNetworks.size == 1) {
          wifi?.dhcpInfo?.let { dhcp ->
            listOf(dhcp.serverAddress, dhcp.gateway)
                .filter { it != 0 }
                .forEach { ipv4 ->
                  add(
                      InetAddress.getByAddress(
                          ByteArray(4) { index -> (ipv4 ushr (8 * index)).toByte() },
                      ),
                  )
                }
          }
        }
        if (
            fallback != null &&
                properties.linkAddresses.any {
                  it.address is Inet4Address &&
                      IpPrefix(it.address, it.prefixLength).contains(fallback)
                }
        )
            add(fallback)
      }
      addresses
          .filterIsInstance<Inet4Address>()
          .filterNot { it.isAnyLocalAddress }
          .map { Host(network, it) }
    }
  }

  fun pair(profile: PairingStore.Keys, pin: String, address: String): Enrollment {
    val manual =
        address
            .trim()
            .takeIf { it.isNotEmpty() }
            ?.let {
              parseAddress(it)
                  ?: throw IOException(
                      "Enter the IPv4 address shown in the phone’s WireGuard settings",
                  )
            }
    val hosts = snapshot(manual).filter { manual == null || it.address == manual }
    if (hosts.isEmpty())
        throw IOException("Join the TetherFuseNet Wi-Fi and check the phone’s IP address")
    val ssl = PairingProtocol.enrollmentTls()
    for (host in hosts) {
      try {
        return host.enroll(ssl, pin, profile.publicKey)
      } catch (e: PairingProtocol.Rejected) {
        throw e
      } catch (_: IOException) {
        // DHCP can list both a server and a router. Try the next address.
      }
    }
    throw IOException(
        "Could not reach TetherFuseNet over Wi-Fi. Try the IP address shown in the phone’s WireGuard settings.",
    )
  }

  companion object {
    fun parseAddress(text: String): Inet4Address? {
      val octets = text.split('.')
      if (octets.size != 4) return null
      val bytes = ByteArray(4)
      for ((index, octet) in octets.withIndex()) {
        val value = octet.toIntOrNull() ?: return null
        if (value !in 0..255) return null
        bytes[index] = value.toByte()
      }
      return InetAddress.getByAddress(bytes) as Inet4Address
    }

    val request: NetworkRequest =
        NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
  }
}
