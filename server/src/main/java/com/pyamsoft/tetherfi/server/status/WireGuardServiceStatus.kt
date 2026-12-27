package com.pyamsoft.tetherfi.server.status

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
class WireGuardServiceStatus @Inject constructor() {
  data class State(val enabled: Boolean, val status: RunningStatus)

  private val mutableState = MutableStateFlow<State?>(null)
  private val transportLock = Mutex()
  val state = mutableState.asStateFlow()

  fun update(enabled: Boolean, status: RunningStatus) {
    mutableState.value = State(enabled, status)
  }

  // Keep the old transport closed before its replacement starts listening.
  suspend fun withTransport(block: suspend () -> Unit) = transportLock.withLock { block() }
}
