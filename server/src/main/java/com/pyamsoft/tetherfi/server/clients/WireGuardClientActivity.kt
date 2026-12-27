package com.pyamsoft.tetherfi.server.clients

import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WireGuardClientActivity @Inject constructor() {
  @Volatile private var readLatestPacketTime: (() -> Long)? = null

  fun monitor(readLatestPacketTime: () -> Long) {
    this.readLatestPacketTime = readLatestPacketTime
  }

  fun stop() {
    readLatestPacketTime = null
  }

  internal fun hasTrafficSince(cutoffMillis: Long): Boolean {
    val latestPacket = readLatestPacketTime?.invoke() ?: 0L
    return latestPacket > 0L && latestPacket >= cutoffMillis
  }
}
