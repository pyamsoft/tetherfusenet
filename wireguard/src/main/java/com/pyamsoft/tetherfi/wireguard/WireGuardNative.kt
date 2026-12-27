package com.pyamsoft.tetherfi.wireguard

object WireGuardNative {
  const val TUNNEL_PORT = 51820

  init {
    System.loadLibrary("tetherfuse_wireguard")
  }

  external fun generateKeyPair(): String?

  external fun start(
      host: String,
      privateKey: String,
      peerKey: String,
      clientIPv4: String,
      clientIPv6: String,
      port: Int,
      preferred: Long,
      current: Long,
  ): String?

  external fun updateNetwork(preferred: Long, current: Long)

  external fun latestPacketTime(): Long

  external fun stop()

  external fun setCompanionPeer(publicKey: String, ipv4: String, ipv6: String): String?

  external fun startClient(
      tun: Int,
      socket: Int,
      privateKey: String,
      serverKey: String,
      endpoint: String,
  ): String?

  external fun clientHandshakeTime(): Long

  external fun stopClient()
}
