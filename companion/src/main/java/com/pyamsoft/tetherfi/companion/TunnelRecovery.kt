package com.pyamsoft.tetherfi.companion

internal class TunnelRecovery(private val establishedAt: Long) {
  private var lastCheckAt = establishedAt
  private var latestHandshake = 0L
  private var handshakeObservedAt = establishedAt

  val connected: Boolean
    get() = latestHandshake != 0L

  fun shouldRebuild(now: Long, resumed: Boolean, handshake: Long): Boolean {
    val suspended = now - lastCheckAt >= WAKE_GAP_MS
    lastCheckAt = now
    if (handshake > 0L && handshake != latestHandshake) {
      latestHandshake = handshake
      handshakeObservedAt = now
    }
    if (resumed || suspended) return true
    return if (connected) now - handshakeObservedAt >= STALE_HANDSHAKE_MS
    else now - establishedAt >= FIRST_HANDSHAKE_MS
  }

  private companion object {
    const val WAKE_GAP_MS = 35_000L
    const val FIRST_HANDSHAKE_MS = 20_000L
    const val STALE_HANDSHAKE_MS = 180_000L
  }
}
