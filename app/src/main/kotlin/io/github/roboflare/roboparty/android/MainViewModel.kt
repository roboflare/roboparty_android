package io.github.roboflare.roboparty.android

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.roboflare.roboparty.android.ui.TelemetryExport
import io.github.roboflare.roboparty.android.ui.TelemetryFormatting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import roboparty.client.PairedRobot
import roboparty.client.RobotGateway
import roboparty.client.RobotSessionApi
import roboparty.client.SessionPhase
import roboparty.client.TelemetryFrame
import roboparty.client.TelemetrySnapshot
import roboparty.protocol.ControlInput
import roboparty.protocol.Controls
import roboparty.protocol.Direction
import roboparty.protocol.GameButton
import roboparty.protocol.ProtoButton
import roboparty.protocol.TransportKind
import java.util.UUID
import javax.inject.Inject

enum class AppScreen { PAIR, CONTROL }

data class UiState(
    val screen: AppScreen = AppScreen.PAIR,
    val pairingUri: String = "",
    val host: String = "",
    val port: String = "9000",
    val serviceToken: String = "",
    val transport: TransportKind = TransportKind.JSON,
    val policyName: String = "",
    val skillActionId: String = "",
    val skillSentRequestId: String? = null,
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
    val leaseStatus: String? = null,
    val leaseTtlMs: Long? = null,
    val telemetryFrames: List<TelemetryFrame> = emptyList(),
    val exportPayload: String? = null,
    val updateAvailable: Boolean = false,
    val updateVersion: String? = null,
    val updateUrl: String? = null,
)

data class UiActions(
    val onPairingUriChange: (String) -> Unit,
    val onHostChange: (String) -> Unit,
    val onPortChange: (String) -> Unit,
    val onServiceTokenChange: (String) -> Unit,
    val onTransportChange: (TransportKind) -> Unit,
    val onPolicyNameChange: (String) -> Unit,
    val onSkillActionIdChange: (String) -> Unit,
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
    val onProtoButton: (ProtoButton, Boolean) -> Unit,
    val onPolicyStart: () -> Unit,
    val onPolicyStop: () -> Unit,
    val onReset: () -> Unit,
    val onSkillAction: () -> Unit,
    val onDirection: (Direction) -> Unit,
    val onShowPair: () -> Unit,
    val onClearCredentials: () -> Unit,
    val onExportTelemetry: () -> Unit,
    val onExportHandled: () -> Unit,
)

@HiltViewModel
class MainViewModel @Inject constructor(
    private val robotClient: RobotGateway,
    private val updateSource: UpdateSource? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private var session: RobotSessionApi? = null
    private val collectors = mutableListOf<Job>()
    private var backgroundReleaseJob: Job? = null
    // onCleared() cancels viewModelScope before a child coroutine can run; teardown
    // needs a scope that outlives the ViewModel until the suspend close completes.
    private val closeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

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
        checkForUpdate()
    }

    private fun checkForUpdate() {
        val source = updateSource ?: return
        viewModelScope.launch {
            val info = source.latest() ?: return@launch
            if (info.versionCode <= BuildConfig.VERSION_CODE) return@launch
            _uiState.update {
                it.copy(
                    updateAvailable = true,
                    updateVersion = info.versionName,
                    updateUrl = info.apkUrl,
                )
            }
        }
    }

    fun actions(): UiActions = UiActions(
        onPairingUriChange = { value -> _uiState.update { it.copy(pairingUri = value) } },
        onHostChange = { value -> _uiState.update { it.copy(host = value) } },
        onPortChange = { value -> _uiState.update { it.copy(port = value) } },
        onServiceTokenChange = { value -> _uiState.update { it.copy(serviceToken = value) } },
        onTransportChange = { value -> _uiState.update { it.copy(transport = value) } },
        onPolicyNameChange = { value -> _uiState.update { it.copy(policyName = value) } },
        onSkillActionIdChange = { value -> _uiState.update { it.copy(skillActionId = value) } },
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
        onProtoButton = ::setProtoButton,
        onPolicyStart = ::policyStart,
        onPolicyStop = ::policyStop,
        onReset = ::reset,
        onSkillAction = ::skillAction,
        onDirection = ::moveDirection,
        onShowPair = ::showPair,
        onClearCredentials = ::clearCredentials,
        onExportTelemetry = ::exportTelemetry,
        onExportHandled = { _uiState.update { it.copy(exportPayload = null) } },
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
                    transport = state.transport,
                )
            }.onSuccess { newSession ->
                // A reconnect must not leave the previous WebSocket and loops running.
                stopSession()
                session = newSession
                bindSession(newSession)
                _uiState.update { it.copy(busy = false, screen = AppScreen.CONTROL) }
            }.onFailure { error ->
                _uiState.update { it.copy(busy = false, message = error.message ?: "连接失败") }
            }
        }
    }

    private fun showPair() {
        val current = session
        if (current != null && _uiState.value.phase == SessionPhase.LEASED) {
            viewModelScope.launch { runCatching { current.release() } }
        }
        _uiState.update { it.copy(screen = AppScreen.PAIR) }
    }

    private fun clearCredentials() {
        val current = session
        cancelBackgroundRelease()
        session = null
        collectors.forEach { it.cancel() }
        collectors.clear()
        viewModelScope.launch {
            runCatching { current?.close() }
            runCatching { robotClient.clear() }
            _uiState.update {
                it.copy(
                    paired = null,
                    phase = SessionPhase.DISCONNECTED,
                    phaseDetail = null,
                    protocolVersion = null,
                    features = emptyList(),
                    lastError = null,
                    telemetry = TelemetrySnapshot(),
                    telemetryFrames = emptyList(),
                    leaseStatus = null,
                    leaseTtlMs = null,
                    transport = TransportKind.JSON,
                    policyName = "",
                    skillActionId = "",
                    skillSentRequestId = null,
                    busy = false,
                    screen = AppScreen.PAIR,
                    message = "已清除凭据，请重新配对",
                )
            }
        }
    }

    private fun bindSession(newSession: RobotSessionApi) {
        collectors.forEach { it.cancel() }
        collectors.clear()
        val telemetryThrottle = RenderThrottle(TELEMETRY_RENDER_INTERVAL_MS)
        val historyThrottle = RenderThrottle(TELEMETRY_RENDER_INTERVAL_MS)
        collectors += viewModelScope.launch {
            newSession.state.collect { state ->
                _uiState.update {
                    it.copy(
                        phase = state.phase,
                        phaseDetail = state.detail,
                        protocolVersion = state.protocolVersion,
                        features = state.features,
                        leaseStatus = state.leaseStatus,
                        leaseTtlMs = state.leaseTtlMs,
                    )
                }
            }
        }
        collectors += viewModelScope.launch {
            // Server telemetry can arrive at 50Hz; render at ~10Hz of telemetry time instead.
            newSession.telemetry.collect { telemetry ->
                if (telemetryThrottle.shouldRender(telemetry.updatedAtMs)) {
                    _uiState.update { it.copy(telemetry = telemetry) }
                }
            }
        }
        collectors += viewModelScope.launch {
            newSession.telemetryHistory.collect { frames ->
                if (historyThrottle.shouldRender(frames.lastOrNull()?.receivedAtMs ?: 0L)) {
                    _uiState.update { it.copy(telemetryFrames = frames) }
                }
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

    private fun exportTelemetry() {
        val payload = TelemetryExport.toJsonLines(_uiState.value.telemetryFrames)
        _uiState.update {
            it.copy(
                exportPayload = payload,
                message = if (payload.isBlank()) "没有可导出的遥测帧" else it.message,
            )
        }
    }

    private fun launchSessionAction(action: suspend (RobotSessionApi) -> Unit) {
        val current = session ?: return
        viewModelScope.launch {
            runCatching { action(current) }
                .onFailure { error -> _uiState.update { it.copy(message = error.message) } }
        }
    }

    private fun updateJoystick(x: Float, y: Float) {
        _uiState.update {
            it.copy(
                input = it.input.copy(
                    leftStickX = x,
                    leftStickY = y,
                    // rp_server only mirrors the left stick while the right stick is centred.
                    rightStickX = 0f,
                    rightStickY = 0f,
                )
            )
        }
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

    private fun setProtoButton(button: ProtoButton, pressed: Boolean) {
        _uiState.update {
            val buttons = if (pressed) it.input.protoButtons + button else it.input.protoButtons - button
            it.copy(input = it.input.copy(protoButtons = buttons))
        }
        session?.updateInput(_uiState.value.input)
    }

    private fun policyStart() {
        val name = _uiState.value.policyName.trim()
        if (name.isBlank()) {
            _uiState.update { it.copy(message = "请填写策略名称") }
            return
        }
        launchSessionAction { it.policyStart(name) }
    }

    private fun policyStop() {
        val name = _uiState.value.policyName.trim()
        if (name.isBlank()) {
            _uiState.update { it.copy(message = "请填写策略名称") }
            return
        }
        launchSessionAction { it.policyStop(name) }
    }

    private fun reset() {
        val token = _uiState.value.serviceToken.trim()
        if (token.isBlank()) {
            _uiState.update { it.copy(message = "请填写服务 Token（需要 admin 权限）") }
            return
        }
        launchSessionAction { it.reset(token) }
    }

    private fun skillAction() {
        val actionId = _uiState.value.skillActionId.trim()
        if (actionId.isBlank()) {
            _uiState.update { it.copy(message = "请填写动作 ID") }
            return
        }
        val current = session ?: return
        val requestId = UUID.randomUUID().toString()
        viewModelScope.launch {
            runCatching { current.skillAction(actionId, requestId) }
                .onSuccess { _uiState.update { it.copy(skillSentRequestId = requestId, message = null) } }
                .onFailure { error -> _uiState.update { it.copy(message = error.message) } }
        }
    }
    private fun moveDirection(direction: Direction) {
        val (rightX, rightY) = Controls.directionAxes(direction)
        _uiState.update {
            it.copy(
                input = it.input.copy(
                    leftStickX = 0f,
                    leftStickY = 0f,
                    rightStickX = rightX,
                    rightStickY = rightY,
                )
            )
        }
        session?.move(direction)
    }

    /**
     * A short background does not mean the operator gave up control: the share sheet,
     * an incoming call or a lock/unlock cycle all stop the Activity. Release only after
     * a grace period, and cancel it as soon as the app is foreground again.
     */
    fun onBackground() {
        backgroundReleaseJob?.cancel()
        backgroundReleaseJob = viewModelScope.launch {
            delay(BACKGROUND_RELEASE_GRACE_MS)
            runCatching { session?.release() }
        }
    }

    fun onForeground() = cancelBackgroundRelease()

    override fun onCleared() {
        close()
        super.onCleared()
    }

    fun close() {
        cancelBackgroundRelease()
        collectors.forEach { it.cancel() }
        collectors.clear()
        val current = session
        session = null
        closeScope.launch { current?.close() }
    }

    private fun stopSession() {
        val previous = session
        cancelBackgroundRelease()
        session = null
        collectors.forEach { it.cancel() }
        collectors.clear()
        if (previous != null) {
            viewModelScope.launch { runCatching { previous.close() } }
        }
    }

    private fun cancelBackgroundRelease() {
        backgroundReleaseJob?.cancel()
        backgroundReleaseJob = null
    }

    val telemetrySnapshot: String
        get() = TelemetryFormatting.summary(_uiState.value.telemetry)

    private companion object {
        const val TELEMETRY_RENDER_INTERVAL_MS = 100L
        const val BACKGROUND_RELEASE_GRACE_MS = 5_000L
    }
}
