package io.github.roboflare.roboparty.android

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import io.github.roboflare.roboparty.android.ui.TelemetryFormatting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import roboparty.client.PairedRobot
import roboparty.client.RobotGateway
import roboparty.client.RobotSessionApi
import roboparty.client.SessionPhase
import roboparty.client.SessionState
import roboparty.client.TelemetryFrame
import roboparty.client.TelemetrySnapshot
import roboparty.protocol.ControlInput
import roboparty.protocol.Direction
import roboparty.protocol.GameButton
import roboparty.protocol.ProtoButton
import roboparty.protocol.StopAck
import roboparty.protocol.TransportKind
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun sampleRobot(host: String = "robot.local", port: Int = 9000) = PairedRobot(
    host = host,
    port = port,
    serial = "SN-1",
    softwareSn = "SWS-1",
    tlsSpkiSha256 = "pin",
    deviceSpkiSha256 = "device-pin",
    appKeyId = "key-1",
    replaced = emptyList(),
)

private class FakeSession : RobotSessionApi {
    override val state = MutableStateFlow(SessionState())
    override val telemetry = MutableStateFlow(TelemetrySnapshot())
    override val telemetryHistory = MutableStateFlow<List<TelemetryFrame>>(emptyList())
    override val lastError = MutableStateFlow<String?>(null)
    override var sessionToken: String? = null

    val calls = mutableListOf<String>()
    val inputs = mutableListOf<ControlInput>()
    val moves = mutableListOf<Direction>()
    var failure: Throwable? = null
    var closeFailure: Throwable? = null

    override suspend fun connect(bearerToken: String?) {
        delay(1)
        calls += "connect"
    }

    override suspend fun acquire() {
        delay(1)
        calls += "acquire"
        failure?.let { throw it }
    }

    override suspend fun release() {
        delay(1)
        calls += "release"
        failure?.let { throw it }
    }

    override suspend fun stopInput(sendNeutral: Boolean) {
        delay(1)
        calls += "stopInput"
    }

    override suspend fun pressButton(button: GameButton, holdMs: Long) {
        delay(1)
        calls += "press-$button"
    }

    override suspend fun enableSequence() {
        delay(1)
        calls += "enable"
        failure?.let { throw it }
    }

    override suspend fun requestStop(): StopAck {
        delay(1)
        calls += "stop"
        failure?.let { throw it }
        return StopAck(status = "stopped", request_id = "req-1")
    }

    override suspend fun clearStop() {
        delay(1)
        calls += "clear"
        failure?.let { throw it }
    }

    override suspend fun policyStart(name: String) {
        delay(1)
        calls += "policyStart:$name"
        failure?.let { throw it }
    }

    override suspend fun policyStop(name: String) {
        delay(1)
        calls += "policyStop:$name"
        failure?.let { throw it }
    }

    override suspend fun reset(token: String?) {
        delay(1)
        calls += "reset:$token"
        failure?.let { throw it }
    }

    override suspend fun skillAction(actionId: String, requestId: String) {
        delay(1)
        calls += "skill:$actionId:$requestId"
        failure?.let { throw it }
    }

    override suspend fun close() {
        delay(1)
        calls += "close"
        closeFailure?.let { throw it }
    }

    override fun updateInput(input: ControlInput) {
        inputs += input
    }

    override fun move(direction: Direction, speed: Float) {
        moves += direction
    }
}

private class FakeUpdateSource(var info: UpdateInfo? = null) : UpdateSource {
    override suspend fun latest(): UpdateInfo? = info
}

private class FakeGateway : RobotGateway {
    var saved: PairedRobot? = null
    var pairResult: PairedRobot = sampleRobot()
    var session: RobotSessionApi = FakeSession()
    var failure: Throwable? = null
    val connections = mutableListOf<Triple<String?, Int?, String?>>()
    val transports = mutableListOf<TransportKind>()
    var clearCalls = 0
    var clearFailure: Throwable? = null

    override suspend fun pairedRobot(): PairedRobot? {
        delay(1)
        return saved
    }

    override suspend fun pair(uri: String, host: String, port: Int): PairedRobot {
        delay(1)
        failure?.let { throw it }
        return pairResult
    }

    override suspend fun connect(
        host: String?,
        port: Int?,
        serviceToken: String?,
        transport: TransportKind,
    ): RobotSessionApi {
        delay(1)
        failure?.let { throw it }
        connections += Triple(host, port, serviceToken)
        transports += transport
        return session
    }

    override suspend fun clear() {
        delay(1)
        clearCalls++
        clearFailure?.let { throw it }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `init restores saved robot`() = runTest(dispatcher) {
        val gateway = FakeGateway().apply { saved = sampleRobot(host = "10.0.0.9", port = 9500) }
        val viewModel = MainViewModel(gateway)
        advanceUntilIdle()

        assertEquals("10.0.0.9", viewModel.uiState.value.host)
        assertEquals("9500", viewModel.uiState.value.port)
        assertEquals(sampleRobot(host = "10.0.0.9", port = 9500), viewModel.uiState.value.paired)
    }

    @Test
    fun `actions update editable fields`() = runTest(dispatcher) {
        val viewModel = MainViewModel(FakeGateway())
        advanceUntilIdle()
        val actions = viewModel.actions()

        actions.onPairingUriChange("roboparty://pair?data=x")
        actions.onHostChange("192.168.1.5")
        actions.onPortChange("9100")
        actions.onServiceTokenChange("token")
        actions.onTransportChange(TransportKind.PROTO)
        actions.onPolicyNameChange("walk")
        actions.onSkillActionIdChange("wave")

        assertEquals("roboparty://pair?data=x", viewModel.uiState.value.pairingUri)
        assertEquals("192.168.1.5", viewModel.uiState.value.host)
        assertEquals("9100", viewModel.uiState.value.port)
        assertEquals("token", viewModel.uiState.value.serviceToken)
        assertEquals(TransportKind.PROTO, viewModel.uiState.value.transport)
        assertEquals("walk", viewModel.uiState.value.policyName)
        assertEquals("wave", viewModel.uiState.value.skillActionId)

        viewModel.onPairingUri("roboparty://pair?data=y")
        assertEquals("roboparty://pair?data=y", viewModel.uiState.value.pairingUri)
        assertEquals(AppScreen.PAIR, viewModel.uiState.value.screen)
    }

    @Test
    fun `pair requires uri host and numeric port`() = runTest(dispatcher) {
        val viewModel = MainViewModel(FakeGateway())
        advanceUntilIdle()

        viewModel.actions().onPair()
        advanceUntilIdle()
        assertEquals("请填写配对 URI、主机地址和端口", viewModel.uiState.value.message)

        viewModel.onPairingUri("roboparty://pair?data=x")
        viewModel.actions().onHostChange("robot.local")
        viewModel.actions().onPortChange("not-a-port")
        viewModel.actions().onPair()
        advanceUntilIdle()
        assertEquals("请填写配对 URI、主机地址和端口", viewModel.uiState.value.message)
    }

    @Test
    fun `pair requires host when uri is present`() = runTest(dispatcher) {
        val viewModel = MainViewModel(FakeGateway())
        advanceUntilIdle()

        viewModel.onPairingUri("roboparty://pair?data=x")
        viewModel.actions().onHostChange("   ")
        viewModel.actions().onPair()
        advanceUntilIdle()

        assertEquals("请填写配对 URI、主机地址和端口", viewModel.uiState.value.message)
    }

    @Test
    fun `pair success moves to control screen`() = runTest(dispatcher) {
        val gateway = FakeGateway()
        val viewModel = MainViewModel(gateway)
        advanceUntilIdle()

        viewModel.onPairingUri("roboparty://pair?data=x")
        viewModel.actions().onHostChange("robot.local")
        viewModel.actions().onPair()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(AppScreen.CONTROL, state.screen)
        assertEquals("配对成功；请连接控制", state.message)
        assertFalse(state.busy)
        assertEquals(gateway.pairResult, state.paired)

        viewModel.actions().onShowPair()
        assertEquals(AppScreen.PAIR, viewModel.uiState.value.screen)
    }

    @Test
    fun `showPair releases a live lease before leaving control`() = runTest(dispatcher) {
        val session = FakeSession()
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()
        viewModel.actions().onConnect()
        advanceUntilIdle()

        session.state.value = SessionState(phase = SessionPhase.LEASED, leased = true)
        advanceUntilIdle()

        viewModel.actions().onShowPair()
        advanceUntilIdle()

        assertEquals(AppScreen.PAIR, viewModel.uiState.value.screen)
        assertTrue(session.calls.contains("release"))
    }

    @Test
    fun `pair failure reports error message`() = runTest(dispatcher) {
        val gateway = FakeGateway().apply { failure = IllegalStateException("boom") }
        val viewModel = MainViewModel(gateway)
        advanceUntilIdle()

        viewModel.onPairingUri("roboparty://pair?data=x")
        viewModel.actions().onHostChange("robot.local")
        viewModel.actions().onPair()
        advanceUntilIdle()

        assertEquals("boom", viewModel.uiState.value.message)
        assertFalse(viewModel.uiState.value.busy)
    }

    @Test
    fun `pair failure without message falls back`() = runTest(dispatcher) {
        val gateway = FakeGateway().apply { failure = RuntimeException() }
        val viewModel = MainViewModel(gateway)
        advanceUntilIdle()

        viewModel.onPairingUri("roboparty://pair?data=x")
        viewModel.actions().onHostChange("robot.local")
        viewModel.actions().onPair()
        advanceUntilIdle()

        assertEquals("配对失败", viewModel.uiState.value.message)
    }

    @Test
    fun `connect ignores invalid port`() = runTest(dispatcher) {
        val gateway = FakeGateway()
        val viewModel = MainViewModel(gateway)
        advanceUntilIdle()

        viewModel.actions().onPortChange("invalid")
        viewModel.actions().onConnect()
        advanceUntilIdle()

        assertTrue(gateway.connections.isEmpty())
    }

    @Test
    fun `connect uses blank token as null`() = runTest(dispatcher) {
        val gateway = FakeGateway()
        val viewModel = MainViewModel(gateway)
        advanceUntilIdle()

        viewModel.actions().onHostChange("robot.local")
        viewModel.actions().onServiceTokenChange("   ")
        viewModel.actions().onTransportChange(TransportKind.PROTO)
        viewModel.actions().onConnect()
        advanceUntilIdle()

        assertEquals(Triple("robot.local", 9000, null), gateway.connections.single())
        assertEquals(TransportKind.PROTO, gateway.transports.single())
        assertEquals(AppScreen.CONTROL, viewModel.uiState.value.screen)
        assertFalse(viewModel.uiState.value.busy)
    }

    @Test
    fun `reconnect replaces collectors`() = runTest(dispatcher) {
        val first = FakeSession()
        val gateway = FakeGateway().apply { session = first }
        val viewModel = MainViewModel(gateway)
        advanceUntilIdle()

        viewModel.actions().onConnect()
        advanceUntilIdle()

        val second = FakeSession()
        gateway.session = second
        viewModel.actions().onConnect()
        advanceUntilIdle()

        first.state.value = SessionState(phase = SessionPhase.ERROR)
        advanceUntilIdle()
        assertEquals(SessionPhase.DISCONNECTED, viewModel.uiState.value.phase)

        second.state.value = SessionState(phase = SessionPhase.LEASED)
        advanceUntilIdle()
        assertEquals(SessionPhase.LEASED, viewModel.uiState.value.phase)
    }

    @Test
    fun `connect failure reports message`() = runTest(dispatcher) {
        val gateway = FakeGateway().apply { failure = IllegalStateException("no link") }
        val viewModel = MainViewModel(gateway)
        advanceUntilIdle()

        viewModel.actions().onConnect()
        advanceUntilIdle()

        assertEquals("no link", viewModel.uiState.value.message)
        assertFalse(viewModel.uiState.value.busy)
    }

    @Test
    fun `connect failure without message falls back`() = runTest(dispatcher) {
        val gateway = FakeGateway().apply { failure = RuntimeException() }
        val viewModel = MainViewModel(gateway)
        advanceUntilIdle()

        viewModel.actions().onConnect()
        advanceUntilIdle()

        assertEquals("连接失败", viewModel.uiState.value.message)
    }

    @Test
    fun `session events update state telemetry and errors`() = runTest(dispatcher) {
        val session = FakeSession()
        val gateway = FakeGateway().apply { this.session = session }
        val viewModel = MainViewModel(gateway)
        advanceUntilIdle()

        viewModel.actions().onConnect()
        advanceUntilIdle()

        session.state.value = SessionState(
            phase = SessionPhase.LEASED,
            detail = "leased",
            protocolVersion = 2,
            features = listOf("control"),
            leased = true,
            leaseStatus = "acquired",
            leaseTtlMs = 3_000L,
        )
        session.telemetry.value = TelemetrySnapshot(updatedAtMs = 42L)
        session.lastError.value = "UART: timeout"
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(SessionPhase.LEASED, state.phase)
        assertEquals("leased", state.phaseDetail)
        assertEquals(2, state.protocolVersion)
        assertEquals(listOf("control"), state.features)
        assertEquals("acquired", state.leaseStatus)
        assertEquals(3_000L, state.leaseTtlMs)
        assertEquals(42L, state.telemetry.updatedAtMs)
        assertEquals("UART: timeout", state.lastError)
    }

    @Test
    fun `session actions are ignored without session`() = runTest(dispatcher) {
        val viewModel = MainViewModel(FakeGateway())
        advanceUntilIdle()

        viewModel.actions().onAcquire()
        viewModel.actions().onRelease()
        viewModel.actions().onEnable()
        viewModel.actions().onStop()
        viewModel.actions().onClearStop()
        viewModel.onBackground()
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.message)
    }

    @Test
    fun `session actions forward to active session`() = runTest(dispatcher) {
        val session = FakeSession()
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()

        viewModel.actions().onConnect()
        advanceUntilIdle()

        viewModel.actions().onAcquire()
        viewModel.actions().onEnable()
        viewModel.actions().onStop()
        viewModel.actions().onClearStop()
        viewModel.actions().onRelease()
        viewModel.onBackground()
        advanceUntilIdle()

        assertEquals(
            listOf("acquire", "enable", "stop", "clear", "release", "release"),
            session.calls,
        )
    }

    @Test
    fun `session action failure surfaces message`() = runTest(dispatcher) {
        val session = FakeSession().apply { failure = IllegalStateException("lease busy") }
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()

        viewModel.actions().onConnect()
        advanceUntilIdle()

        viewModel.actions().onAcquire()
        advanceUntilIdle()

        assertEquals("lease busy", viewModel.uiState.value.message)
    }

    @Test
    fun `input actions update state and session`() = runTest(dispatcher) {
        val session = FakeSession()
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()

        viewModel.actions().onJoystick(0.5f, -0.25f)
        viewModel.actions().onTrigger(0.75f, -0.5f)
        viewModel.actions().onButton(GameButton.A, true)
        viewModel.actions().onButton(GameButton.A, false)

        val input = viewModel.uiState.value.input
        assertEquals(0.5f, input.leftStickX)
        assertEquals(-0.25f, input.leftStickY)
        assertEquals(0.75f, input.leftTrigger)
        assertEquals(-0.5f, input.rightTrigger)
        assertTrue(input.buttons.isEmpty())
        assertTrue(session.inputs.isEmpty())
    }

    @Test
    fun `input actions reach connected session`() = runTest(dispatcher) {
        val session = FakeSession()
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()

        viewModel.actions().onConnect()
        advanceUntilIdle()

        viewModel.actions().onJoystick(0.5f, 0.5f)
        viewModel.actions().onTrigger(0.1f, 0.2f)
        viewModel.actions().onButton(GameButton.B, true)
        viewModel.actions().onButton(GameButton.B, false)

        assertEquals(4, session.inputs.size)
        assertTrue(session.inputs[2].buttons.contains(GameButton.B))
        assertTrue(session.inputs[3].buttons.isEmpty())
    }

    @Test
    fun `close releases collectors and session`() = runTest(dispatcher) {
        val session = FakeSession()
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()
        viewModel.actions().onConnect()
        advanceUntilIdle()

        viewModel.close()
        advanceUntilIdle()
        assertTrue(session.calls.contains("close"))

        viewModel.close()
        advanceUntilIdle()
        assertEquals(1, session.calls.count { it == "close" })
    }

    @Test
    fun `background release waits for the grace period`() = runTest(dispatcher) {
        val session = FakeSession()
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()
        viewModel.actions().onConnect()
        advanceUntilIdle()
        session.calls.clear()

        viewModel.onBackground()
        advanceTimeBy(4_999)
        runCurrent()
        assertFalse(session.calls.contains("release"))

        // FakeSession.release() itself suspends for 1 ms before recording the call.
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf("release"), session.calls)
    }

    @Test
    fun `foreground cancels a pending background release`() = runTest(dispatcher) {
        val session = FakeSession()
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()
        viewModel.actions().onConnect()
        advanceUntilIdle()
        session.calls.clear()

        viewModel.onBackground()
        advanceTimeBy(2_000)
        viewModel.onForeground()
        advanceUntilIdle()

        assertFalse(session.calls.contains("release"))
    }

    @Test
    fun `viewmodel cleared closes the session`() = runTest(dispatcher) {
        val session = FakeSession()
        val gateway = FakeGateway().apply { this.session = session }
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                MainViewModel(gateway) as T
        }
        val viewModel = ViewModelProvider(store, factory)[MainViewModel::class.java]
        advanceUntilIdle()
        viewModel.actions().onConnect()
        advanceUntilIdle()

        store.clear()
        advanceUntilIdle()

        assertTrue(session.calls.contains("close"))
    }

    @Test
    fun `telemetry snapshot exposes summary`() = runTest(dispatcher) {
        val viewModel = MainViewModel(FakeGateway())
        advanceUntilIdle()

        assertEquals("none", viewModel.telemetrySnapshot)
        assertEquals("none", TelemetryFormatting.summary(viewModel.uiState.value.telemetry))
    }

    @Test
    fun `clear credentials closes session and resets pairing`() = runTest(dispatcher) {
        val session = FakeSession()
        val gateway = FakeGateway().apply { saved = sampleRobot(); this.session = session }
        val viewModel = MainViewModel(gateway)
        advanceUntilIdle()
        viewModel.actions().onConnect()
        advanceUntilIdle()

        viewModel.actions().onClearCredentials()
        advanceUntilIdle()

        assertEquals(1, gateway.clearCalls)
        assertTrue(session.calls.contains("close"))
        val state = viewModel.uiState.value
        assertNull(state.paired)
        assertEquals(AppScreen.PAIR, state.screen)
        assertEquals(SessionPhase.DISCONNECTED, state.phase)
        assertEquals("已清除凭据，请重新配对", state.message)
    }

    @Test
    fun `direction commands update input and forward to session`() = runTest(dispatcher) {
        val session = FakeSession()
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()
        viewModel.actions().onConnect()
        advanceUntilIdle()

        viewModel.actions().onDirection(Direction.FORWARD)

        val input = viewModel.uiState.value.input
        assertEquals(0f, input.leftStickX)
        assertEquals(0f, input.leftStickY)
        assertEquals(-1f, input.rightStickY)
        assertEquals(listOf(Direction.FORWARD), session.moves)
    }

    @Test
    fun `joystick clears the right stick axes`() = runTest(dispatcher) {
        val viewModel = MainViewModel(FakeGateway())
        advanceUntilIdle()

        viewModel.actions().onDirection(Direction.RIGHT)
        viewModel.actions().onJoystick(0.25f, 0.5f)

        val input = viewModel.uiState.value.input
        assertEquals(0f, input.rightStickX)
        assertEquals(0f, input.rightStickY)
        assertEquals(0.25f, input.leftStickX)
    }

    @Test
    fun `telemetry history renders and exports as json lines`() = runTest(dispatcher) {
        val session = FakeSession()
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()
        viewModel.actions().onConnect()
        advanceUntilIdle()

        session.telemetryHistory.value = listOf(
            TelemetryFrame("battery", JsonObject(mapOf("soc" to JsonPrimitive(0.5))), 7L),
        )
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.telemetryFrames.size)

        viewModel.actions().onExportTelemetry()
        val payload = viewModel.uiState.value.exportPayload.orEmpty()
        assertTrue(payload.contains("\"type\":\"battery\""))
        assertTrue(payload.contains("\"receivedAtMs\":7"))

        viewModel.actions().onExportHandled()
        assertNull(viewModel.uiState.value.exportPayload)
    }

    @Test
    fun `export without frames reports an empty payload`() = runTest(dispatcher) {
        val viewModel = MainViewModel(FakeGateway())
        advanceUntilIdle()

        viewModel.actions().onExportTelemetry()

        assertEquals("", viewModel.uiState.value.exportPayload)
        assertEquals("没有可导出的遥测帧", viewModel.uiState.value.message)
    }

    @Test
    fun `render throttle drops frames inside the interval`() {
        val throttle = RenderThrottle(100)

        assertTrue(throttle.shouldRender(1_000))
        assertFalse(throttle.shouldRender(1_050))
        assertTrue(throttle.shouldRender(1_100))
    }

    @Test
    fun `proto actions require their text inputs`() = runTest(dispatcher) {
        val viewModel = MainViewModel(FakeGateway())
        advanceUntilIdle()
        val actions = viewModel.actions()

        actions.onPolicyStart()
        assertEquals("请填写策略名称", viewModel.uiState.value.message)
        actions.onPolicyStop()
        assertEquals("请填写策略名称", viewModel.uiState.value.message)
        actions.onReset()
        assertEquals("请填写服务 Token（需要 admin 权限）", viewModel.uiState.value.message)
        actions.onSkillAction()
        assertEquals("请填写动作 ID", viewModel.uiState.value.message)
    }

    @Test
    fun `proto commands delegate to the session`() = runTest(dispatcher) {
        val session = FakeSession()
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()
        viewModel.actions().onConnect()
        advanceUntilIdle()

        viewModel.actions().onPolicyNameChange(" walk ")
        viewModel.actions().onSkillActionIdChange(" wave ")
        viewModel.actions().onServiceTokenChange("service-token")
        viewModel.actions().onPolicyStart()
        viewModel.actions().onPolicyStop()
        viewModel.actions().onReset()
        viewModel.actions().onSkillAction()
        advanceUntilIdle()

        assertTrue(session.calls.contains("policyStart:walk"))
        assertTrue(session.calls.contains("policyStop:walk"))
        assertTrue(session.calls.contains("reset:service-token"))
        assertTrue(session.calls.any { it.startsWith("skill:wave:") })
        assertTrue(!viewModel.uiState.value.skillSentRequestId.isNullOrBlank())
    }

    @Test
    fun `skill action failure surfaces in the ui`() = runTest(dispatcher) {
        val session = FakeSession().apply { failure = IllegalStateException("send failed") }
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()
        viewModel.actions().onConnect()
        advanceUntilIdle()

        viewModel.actions().onSkillActionIdChange("wave")
        viewModel.actions().onSkillAction()
        advanceUntilIdle()

        assertEquals("send failed", viewModel.uiState.value.message)
        assertNull(viewModel.uiState.value.skillSentRequestId)
    }

    @Test
    fun `newer manifest exposes an update banner`() = runTest(dispatcher) {
        val source = FakeUpdateSource(
            UpdateInfo("9.9.9", BuildConfig.VERSION_CODE + 1L, "https://example.test/app.apk"),
        )
        val viewModel = MainViewModel(FakeGateway(), source)
        advanceUntilIdle()

        assertEquals(true, viewModel.uiState.value.updateAvailable)
        assertEquals("9.9.9", viewModel.uiState.value.updateVersion)
        assertEquals("https://example.test/app.apk", viewModel.uiState.value.updateUrl)
    }

    @Test
    fun `missing or older manifests do not show a banner`() = runTest(dispatcher) {
        val missing = MainViewModel(FakeGateway(), FakeUpdateSource(null))
        advanceUntilIdle()
        assertEquals(false, missing.uiState.value.updateAvailable)

        val older = MainViewModel(
            FakeGateway(),
            FakeUpdateSource(UpdateInfo("0.4.0", 4, "https://example.test/old.apk")),
        )
        advanceUntilIdle()
        assertEquals(false, older.uiState.value.updateAvailable)
    }

    @Test
    fun `proto buttons toggle the input set`() = runTest(dispatcher) {
        val session = FakeSession()
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()
        viewModel.actions().onConnect()
        advanceUntilIdle()

        viewModel.actions().onProtoButton(ProtoButton.LS, true)
        viewModel.actions().onProtoButton(ProtoButton.START, true)
        assertEquals(
            setOf(ProtoButton.LS, ProtoButton.START),
            viewModel.uiState.value.input.protoButtons,
        )
        assertEquals(setOf(ProtoButton.LS, ProtoButton.START), session.inputs.last().protoButtons)

        viewModel.actions().onProtoButton(ProtoButton.LS, false)
        assertEquals(setOf(ProtoButton.START), viewModel.uiState.value.input.protoButtons)
    }

    @Test
    fun `proto commands without a session are no-ops`() = runTest(dispatcher) {
        val viewModel = MainViewModel(FakeGateway())
        advanceUntilIdle()
        val actions = viewModel.actions()
        actions.onPolicyNameChange("walk")
        actions.onSkillActionIdChange("wave")
        actions.onServiceTokenChange("service-token")

        actions.onPolicyStart()
        actions.onPolicyStop()
        actions.onReset()
        actions.onSkillAction()
        actions.onProtoButton(ProtoButton.LS, true)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.message)
        assertNull(viewModel.uiState.value.skillSentRequestId)
    }

    @Test
    fun `session failures surface for every delegated action`() = runTest(dispatcher) {
        val session = FakeSession().apply { failure = IllegalStateException("action failed") }
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()
        viewModel.actions().onConnect()
        advanceUntilIdle()
        val actions = viewModel.actions()
        actions.onPolicyNameChange("walk")
        actions.onSkillActionIdChange("wave")
        actions.onServiceTokenChange("service-token")

        actions.onAcquire()
        actions.onRelease()
        actions.onStop()
        actions.onClearStop()
        actions.onEnable()
        actions.onPolicyStart()
        actions.onPolicyStop()
        actions.onReset()
        actions.onSkillAction()
        advanceUntilIdle()

        assertEquals("action failed", viewModel.uiState.value.message)
        assertNull(viewModel.uiState.value.skillSentRequestId)
    }

    @Test
    fun `show pair and clear credentials tolerate teardown failures`() = runTest(dispatcher) {
        val session = FakeSession().apply {
            closeFailure = IllegalStateException("close failed")
            failure = IllegalStateException("release failed")
            state.value = SessionState(phase = SessionPhase.LEASED, leased = true)
        }
        val gateway = FakeGateway().apply {
            this.session = session
            clearFailure = IllegalStateException("clear failed")
        }
        val viewModel = MainViewModel(gateway)
        advanceUntilIdle()
        viewModel.actions().onConnect()
        advanceUntilIdle()

        viewModel.actions().onShowPair()
        advanceUntilIdle()
        assertEquals(AppScreen.PAIR, viewModel.uiState.value.screen)
        assertTrue(session.calls.contains("release"))

        viewModel.actions().onClearCredentials()
        advanceUntilIdle()
        assertEquals(1, gateway.clearCalls)
        assertTrue(session.calls.contains("close"))
        assertEquals("已清除凭据，请重新配对", viewModel.uiState.value.message)
    }

    @Test
    fun `reconnect closes the previous session and tolerates its failure`() = runTest(dispatcher) {
        val first = FakeSession().apply { closeFailure = IllegalStateException("old close failed") }
        val second = FakeSession()
        val gateway = FakeGateway().apply { session = first }
        val viewModel = MainViewModel(gateway)
        advanceUntilIdle()

        viewModel.actions().onConnect()
        advanceUntilIdle()
        gateway.session = second
        viewModel.actions().onConnect()
        advanceUntilIdle()

        assertTrue(first.calls.contains("close"))
        assertEquals(AppScreen.CONTROL, viewModel.uiState.value.screen)
    }

    @Test
    fun `background release is idempotent and tolerates failures`() = runTest(dispatcher) {
        val session = FakeSession().apply { failure = IllegalStateException("release failed") }
        val viewModel = MainViewModel(FakeGateway().apply { this.session = session })
        advanceUntilIdle()
        viewModel.actions().onConnect()
        advanceUntilIdle()

        viewModel.onBackground()
        viewModel.onBackground()
        advanceTimeBy(5_000)
        advanceUntilIdle()

        assertEquals(1, session.calls.count { it == "release" })
    }

    @Test
    fun `closing without a session and an equal version are safe`() = runTest(dispatcher) {
        val manifest = UpdateInfo(
            "9.9.9",
            BuildConfig.VERSION_CODE.toLong(),
            "https://example.test/same.apk",
        )
        val viewModel = MainViewModel(FakeGateway(), FakeUpdateSource(manifest))
        advanceUntilIdle()

        assertEquals(false, viewModel.uiState.value.updateAvailable)
        viewModel.close()
        advanceUntilIdle()
    }
}
