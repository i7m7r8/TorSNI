package io.github.i7m7r8.torsni.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class ConnState { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

data class ConnStatus(
    val state: ConnState = ConnState.DISCONNECTED,
    val modeLabel: String = "",
    val torBootstrap: Int = 0,
    val upBytes: Long = 0,
    val downBytes: Long = 0,
    val message: String = "",
    val bridgePath: String = "",
    val captchaRequired: Boolean = false,
)

object StateBus {
    private val _status = MutableStateFlow(ConnStatus())
    val status: StateFlow<ConnStatus> = _status
    fun update(s: ConnStatus) { _status.value = s }
    fun patch(f: (ConnStatus) -> ConnStatus) { _status.value = f(_status.value) }
}
