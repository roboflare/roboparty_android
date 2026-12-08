package io.github.roboflare.roboparty.android

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.roboflare.roboparty.android.ui.TelemetryFormatting
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import roboparty.client.PairedRobot
import roboparty.client.RobotGateway
import roboparty.client.RobotSessionApi
import roboparty.client.SessionPhase
import roboparty.client.TelemetrySnapshot
import roboparty.protocol.ControlInput
import roboparty.protocol.GameButton
import javax.inject.Inject

enum class AppScreen { PAIR, CONTROL }

data class UiState(
    val screen: AppScreen = AppScreen.PAIR,
    val pairingUri: String = "",
    val host: String = "",
    val port: String = "9000",
    val serviceToken: String = "",
    val paired: PairedRobot? = null,
    val phase: SessionPhase = SessionPhase.DISCONNECTED,
    val phaseDetail: String? = null,
    val protocolVersion: Int? = null,
    val features: List<String> = emptyList(),
    val lastError: String? = null,
    val telemetry: TelemetrySnapshot = TelemetrySnapshot(),
    val input: ControlInput = ControlInput(),
    val busy: Boolean = false,
    val message: String? = null,
)

data class UiActions(
    val onPairingUriChange: (String) -> Unit,
    val onHostChange: (String) -> Unit,
    val onPortChange: (String) -> Unit,
    val onServiceTokenChange: (String) -> Unit,
    val onPair: () -> Unit,
    val onConnect: () -> Unit,
    val onAcquire: () -> Unit,
    val onRelease: () -> Unit,
    val onEnable: () -> Unit,
    val onStop: () -> Unit,
    val onClearStop: () -> Unit,
    val onJoystick: (Float, Float) -> Unit,
    val onTrigger: (Float, Float) -> Unit,
    val onButton: (GameButton, Boolean) -> Unit,
    val onShowPair: () -> Unit,
)

@HiltViewModel
class MainViewModel @Inject constructor(
    private val robotClient: RobotGateway,
) : ViewModel() {

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private var session: RobotSessionApi? = null
    private val collectors = mutableListOf<Job>()

    init {
        viewModelScope.launch {
            robotClient.pairedRobot()?.let { paired ->
                _uiState.update {
                    it.copy(
                        paired = paired,
                        host = paired.host,
                        port = paired.port.toString(),
                    )
                }
            }
        }
    }

    fun actions(): UiActions = UiActions(
        onPairingUriChange = { value -> _uiState.update { it.copy(pairingUri = value) } },
        onHostChange = { value -> _uiState.update { it.copy(host = value) } },
        onPortChange = { value -> _uiState.update { it.copy(port = value) } },
        onServiceTokenChange = { value -> _uiState.update { it.copy(serviceToken = value) } },
        onPair = ::pair,
        onConnect = ::connect,
        onAcquire = ::acquire,
        onRelease = ::release,
        onEnable = ::enable,
        onStop = ::requestStop,
        onClearStop = ::clearStop,
        onJoystick = ::updateJoystick,
        onTrigger = ::updateTriggers,
        onButton = ::setButton,
        onShowPair = { _uiState.update { it.copy(screen = AppScreen.PAIR) } },
    )

    fun onPairingUri(uri: String) {
        _uiState.update { it.copy(pairingUri = uri, screen = AppScreen.PAIR) }
    }

    private fun pair() {
        val state = _uiState.value
        val port = state.port.toIntOrNull()
        if (state.pairingUri.isBlank() || state.host.isBlank() || port == null) {
            _uiState.update { it.copy(message = "请填写配对 URI、主机地址和端口") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, message = null) }
            runCatching { robotClient.pair(state.pairingUri.trim(), state.host.trim(), port) }
                .onSuccess { paired ->
                    _uiState.update {
                        it.copy(
                            paired = paired,
                            busy = false,
                            screen = AppScreen.CONTROL,
                            message = "配对成功；请连接控制",
                        )
                    }
                }
                .onFailure { error ->
                    _uiState.update { it.copy(busy = false, message = error.message ?: "配对失败") }
                }
        }
    }

    private fun connect() {
        val state = _uiState.value
        val port = state.port.toIntOrNull() ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(busy = true, message = null) }
            runCatching {
                robotClient.connect(
                    host = state.host.trim(),
                    port = port,
                    serviceToken = state.serviceToken.trim().ifBlank { null },
                )
            }.onSuccess { newSession ->
                session = newSession
                bindSession(newSession)
                _uiState.update { it.copy(busy = false, screen = AppScreen.CONTROL) }
            }.onFailure { error ->
                _uiState.update { it.copy(busy = false, message = error.message ?: "连接失败") }
            }
        }
    }

    private fun bindSession(newSession: RobotSessionApi) {
        collectors.forEach { it.cancel() }
        collectors.clear()
        collectors += viewModelScope.launch {
            newSession.state.collect { state ->
                _uiState.update {
                    it.copy(
                        phase = state.phase,
                        phaseDetail = state.detail,
                        protocolVersion = state.protocolVersion,
                        features = state.features,
                    )
                }
            }
        }
        collectors += viewModelScope.launch {
            newSession.telemetry.collect { telemetry ->
                _uiState.update { it.copy(telemetry = telemetry) }
            }
        }
        collectors += viewModelScope.launch {
            newSession.lastError.collect { error ->
                _uiState.update { it.copy(lastError = error) }
            }
        }
    }

    private fun acquire() = launchSessionAction { it.acquire() }

    private fun release() = launchSessionAction { it.release() }

    private fun requestStop() = launchSessionAction { it.requestStop() }

    private fun clearStop() = launchSessionAction { it.clearStop() }

    private fun enable() = launchSessionAction { it.enableSequence() }

    private fun launchSessionAction(action: suspend (RobotSessionApi) -> Unit) {
        val current = session ?: return
        viewModelScope.launch {
            runCatching { action(current) }
                .onFailure { error -> _uiState.update { it.copy(message = error.message) } }
        }
    }

    private fun updateJoystick(x: Float, y: Float) {
        _uiState.update { it.copy(input = it.input.copy(leftStickX = x, leftStickY = y)) }
        session?.updateInput(_uiState.value.input)
    }

    private fun updateTriggers(left: Float, right: Float) {
        _uiState.update { it.copy(input = it.input.copy(leftTrigger = left, rightTrigger = right)) }
        session?.updateInput(_uiState.value.input)
    }

    private fun setButton(button: GameButton, pressed: Boolean) {
        _uiState.update {
            val buttons = if (pressed) it.input.buttons + button else it.input.buttons - button
            it.copy(input = it.input.copy(buttons = buttons))
        }
        session?.updateInput(_uiState.value.input)
    }

    fun onBackground() {
        viewModelScope.launch { session?.release() }
    }

    fun close() {
        collectors.forEach { it.cancel() }
        collectors.clear()
        val current = session
        session = null
        viewModelScope.launch { current?.close() }
    }

    val telemetrySnapshot: String
        get() = TelemetryFormatting.summary(_uiState.value.telemetry)
}
