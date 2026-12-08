package roboparty.client

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import roboparty.protocol.AuthException
import roboparty.protocol.ControlInput
import roboparty.protocol.GameButton
import roboparty.protocol.JsonMessages
import roboparty.protocol.ProtocolException
import roboparty.protocol.ServerErrors
import roboparty.protocol.ServerEvent
import roboparty.protocol.StopFailedException
import roboparty.protocol.StopStatus
import roboparty.protocol.TransportException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

enum class SessionPhase {
    DISCONNECTED,
    CONNECTING,
    AUTHENTICATING,
    IDLE,
    LEASE_PENDING,
    LEASED,
    STOPPED,
    ERROR,
}

data class SessionState(
    val phase: SessionPhase = SessionPhase.DISCONNECTED,
    val detail: String? = null,
    val protocolVersion: Int? = null,
    val features: List<String> = emptyList(),
)

data class TelemetrySnapshot(
    val battery: JsonObject? = null,
    val imu: JsonObject? = null,
    val motors: JsonObject? = null,
    val updatedAtMs: Long = 0L,
)

private data class PendingWaiter(
    val predicate: (ServerEvent) -> Boolean,
    val deferred: CompletableDeferred<ServerEvent>,
)

class RobotSession(
    private val config: RobotConnectionConfig,
    private val tlsPin: String,
    private val appKey: AppKeyProvider? = null,
    transportFactory: (RobotConnectionConfig, String) -> RobotTransport = { c, pin -> OkHttpWssTransport(c, pin) },
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : RobotSessionApi {
    private val transport = transportFactory(config, tlsPin)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutex = Mutex()
    private val parked = ArrayDeque<ServerEvent>()
    private val desiredInput = AtomicReference(ControlInput())
    private val sequence = AtomicInteger()

    private val _state = MutableStateFlow(SessionState())
    override val state: StateFlow<SessionState> = _state

    private val _telemetry = MutableStateFlow(TelemetrySnapshot())
    override val telemetry: StateFlow<TelemetrySnapshot> = _telemetry

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError

    private var waiter: PendingWaiter? = null
    private var inboundJob: Job? = null
    private var heartbeatJob: Job? = null
    private var inputJob: Job? = null
    private var leased = false
    private var closedIntentionally = false

    override var sessionToken: String? = null
        private set

    override suspend fun connect(bearerToken: String?) {
        check(_state.value.phase == SessionPhase.DISCONNECTED) { "session already started" }
        _state.value = SessionState(SessionPhase.CONNECTING)
        startInbound()

        if (bearerToken.isNullOrBlank()) {
            val key = appKey ?: throw AuthException("app key required for challenge auth", "AUTH_REQUIRED")
            _state.value = _state.value.copy(phase = SessionPhase.AUTHENTICATING)
            transport.connect(null)
            transport.send(ChallengeAuth.authRequest(key.appKeyId))
            val challengeEvent = awaitEvent({ it is ServerEvent.ChallengeEvent }, AUTH_TIMEOUT_MS)
            val challenge = (challengeEvent as ServerEvent.ChallengeEvent).value
            transport.send(ChallengeAuth.challengeResponse(key.appKeyId, challenge, key))
        } else {
            transport.connect(bearerToken)
        }

        val authEvent = awaitEvent({ it is ServerEvent.AuthResultEvent }, AUTH_TIMEOUT_MS)
        val auth = (authEvent as ServerEvent.AuthResultEvent).value
        if (!auth.ok) {
            throw AuthException(auth.reason ?: "authentication failed", "AUTH_FAILED")
        }
        sessionToken = auth.token ?: throw AuthException("auth result missing token", "AUTH_FAILED")
        val version = auth.protocolVersionInt
            ?: throw ProtocolException("server did not advertise protocol_version")
        if (version < 2) {
            throw ProtocolException("rp_server protocol v2 required, got $version")
        }
        _state.value = _state.value.copy(
            phase = SessionPhase.IDLE,
            protocolVersion = version,
            features = auth.features,
        )
    }

    override suspend fun acquire() {
        ensureConnected()
        if (leased) return
        _state.value = _state.value.copy(phase = SessionPhase.LEASE_PENDING)
        transport.send(JsonMessages.encode(JsonMessages.leaseAcquire()))
        val event = awaitEvent({ it is ServerEvent.LeaseEvent }, RESPONSE_TIMEOUT_MS)
        val lease = (event as ServerEvent.LeaseEvent).value
        ServerErrors.fromLeaseStatus(lease.status)?.let { throw it }
        require(lease.status in setOf("acquired", "heartbeat", "released")) {
            "unexpected lease response: ${lease.status}"
        }
        leased = true
        _state.value = _state.value.copy(phase = SessionPhase.LEASED, detail = null)
        startHeartbeat()
        startInputLoop()
    }

    override suspend fun release() {
        stopInput(sendNeutral = false)
        heartbeatJob?.cancel()
        heartbeatJob = null
        if (leased) {
            runCatching {
                sendControlFrame(ControlInput(), force = true)
                transport.send(JsonMessages.encode(JsonMessages.leaseRelease()))
            }
            leased = false
        }
        if (_state.value.phase != SessionPhase.ERROR) {
            _state.value = _state.value.copy(phase = SessionPhase.IDLE, detail = null)
        }
    }

    override fun updateInput(input: ControlInput) {
        desiredInput.set(input)
        if (leased && inputJob?.isActive != true) startInputLoop()
    }

    override suspend fun stopInput(sendNeutral: Boolean) {
        desiredInput.set(ControlInput())
        inputJob?.cancel()
        inputJob = null
        if (sendNeutral && leased) runCatching { sendControlFrame(ControlInput(), force = true) }
    }

    override suspend fun pressButton(button: GameButton, holdMs: Long) {
        ensureLeased()
        val base = desiredInput.get()
        sendControlFrame(base.copy(buttons = base.buttons + button), force = true)
        delay(holdMs)
        sendControlFrame(base.copy(buttons = base.buttons - button), force = true)
    }

    override suspend fun enableSequence() {
        for (button in listOf(GameButton.X, GameButton.A, GameButton.B)) {
            pressButton(button, holdMs = 100)
            delay(150)
        }
    }

    override suspend fun requestStop(): roboparty.protocol.StopAck {
        ensureConnected()
        val requestId = randomHex()
        transport.send(JsonMessages.encode(JsonMessages.stop(StopStatus.REQUEST, requestId)))
        val event = awaitEvent(
            { it is ServerEvent.StopEvent && (it.value.request_id == null || it.value.request_id == requestId) },
            RESPONSE_TIMEOUT_MS,
        )
        val ack = (event as ServerEvent.StopEvent).value
        if (ack.status == "failed") {
            throw StopFailedException(ack.reason ?: "stop failed")
        }
        stopInput(sendNeutral = false)
        heartbeatJob?.cancel()
        heartbeatJob = null
        leased = false
        _state.value = _state.value.copy(phase = SessionPhase.STOPPED, detail = "software stop confirmed")
        return ack
    }

    override suspend fun clearStop() {
        ensureConnected()
        val requestId = randomHex()
        transport.send(JsonMessages.encode(JsonMessages.stop(StopStatus.CLEAR, requestId)))
        awaitEvent(
            { it is ServerEvent.StopEvent && (it.value.request_id == null || it.value.request_id == requestId) },
            RESPONSE_TIMEOUT_MS,
        )
        _state.value = _state.value.copy(phase = SessionPhase.IDLE, detail = null)
    }

    override suspend fun close() {
        if (closedIntentionally) return
        closedIntentionally = true
        runCatching { release() }
        inboundJob?.cancel()
        heartbeatJob?.cancel()
        inputJob?.cancel()
        transport.close()
        scope.cancel()
        _state.value = SessionState(SessionPhase.DISCONNECTED)
    }

    private fun ensureConnected() {
        val phase = _state.value.phase
        check(phase != SessionPhase.DISCONNECTED && phase != SessionPhase.ERROR) {
            "session is not connected: $phase"
        }
    }

    private fun ensureLeased() {
        check(leased) { "control lease is not active" }
    }

    private fun startInbound() {
        inboundJob = scope.launch {
            var failure: Throwable? = null
            try {
                for (event in transport.incoming) {
                    handleEvent(event)
                }
            } catch (error: Throwable) {
                failure = error
            }
            onInboundClosed(failure)
        }
    }

    private suspend fun handleEvent(event: ServerEvent) {
        mutex.withLock {
            applyEvent(event)
            val current = waiter
            when {
                current != null && current.predicate(event) -> {
                    current.deferred.complete(event)
                    waiter = null
                }

                current != null && event is ServerEvent.ErrorServerEvent -> {
                    current.deferred.completeExceptionally(
                        ServerErrors.from(event.value.code, event.value.message)
                    )
                    waiter = null
                }

                else -> {
                    parked.add(event)
                    if (parked.size > 64) parked.removeFirst()
                }
            }
        }
    }

    private fun applyEvent(event: ServerEvent) {
        when (event) {
            is ServerEvent.AuthResultEvent -> {
                _state.value = _state.value.copy(features = event.value.features)
            }

            is ServerEvent.LeaseEvent -> {
                when (event.value.status?.lowercase()) {
                    "acquired", "heartbeat" -> {
                        leased = true
                        _state.value = _state.value.copy(phase = SessionPhase.LEASED)
                    }

                    "stopped" -> {
                        leased = false
                        _state.value = _state.value.copy(phase = SessionPhase.STOPPED)
                    }

                    "released", "expired" -> {
                        leased = false
                        _state.value = _state.value.copy(phase = SessionPhase.IDLE)
                    }
                }
            }

            is ServerEvent.StopEvent -> {
                if (event.value.status == "stopped") {
                    leased = false
                    _state.value = _state.value.copy(phase = SessionPhase.STOPPED)
                }
            }

            is ServerEvent.ErrorServerEvent -> {
                val message = "${event.value.code ?: "ERROR"}: ${event.value.message.orEmpty()}"
                _lastError.value = message
                _state.value = _state.value.copy(phase = SessionPhase.ERROR, detail = message)
            }

            is ServerEvent.TelemetryServerEvent -> {
                val raw = event.value.raw
                _telemetry.value = when (event.value.type) {
                    "battery" -> _telemetry.value.copy(battery = raw)
                    "imu" -> _telemetry.value.copy(imu = raw)
                    "motors" -> _telemetry.value.copy(motors = raw)
                    else -> _telemetry.value
                }.copy(updatedAtMs = System.currentTimeMillis())
            }

            else -> Unit
        }
    }

    private suspend fun awaitEvent(
        predicate: (ServerEvent) -> Boolean,
        timeoutMs: Long,
    ): ServerEvent {
        val deferred = CompletableDeferred<ServerEvent>()
        mutex.withLock {
            val index = parked.indexOfFirst(predicate)
            if (index >= 0) {
                return parked.removeAt(index)
            }
            check(waiter == null) { "only one response waiter is supported at a time" }
            waiter = PendingWaiter(predicate, deferred)
        }
        return withTimeout(timeoutMs) { deferred.await() }
    }

    private suspend fun onInboundClosed(cause: Throwable?) {
        if (closedIntentionally) return
        val error = cause ?: TransportException("WebSocket closed")
        _lastError.value = error.message ?: "connection closed"
        _state.value = _state.value.copy(phase = SessionPhase.ERROR, detail = error.message)
        leased = false
        mutex.withLock {
            waiter?.deferred?.completeExceptionally(error)
            waiter = null
        }
    }

    private fun startHeartbeat() {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = scope.launch {
            while (isActive && leased && !closedIntentionally) {
                delay(HEARTBEAT_INTERVAL_MS)
                if (!leased || closedIntentionally) continue
                runCatching {
                    transport.send(JsonMessages.encode(JsonMessages.heartbeat()))
                }.onFailure { error ->
                    _lastError.value = "heartbeat failed: ${error.message}"
                    leased = false
                    _state.value = _state.value.copy(phase = SessionPhase.ERROR, detail = "heartbeat failed")
                }
            }
        }
    }

    private fun startInputLoop() {
        if (inputJob?.isActive == true) return
        inputJob = scope.launch {
            while (isActive && leased && !closedIntentionally) {
                sendControlFrame(desiredInput.get())
                delay(INPUT_INTERVAL_MS)
            }
        }
    }

    private suspend fun sendControlFrame(input: ControlInput, force: Boolean = false) {
        if (!leased && !force) return
        transport.send(
            JsonMessages.encode(JsonMessages.control(sequence.incrementAndGet(), input))
        )
    }

    private fun randomHex(): String {
        val bytes = SecureRandom().generateSeed(8)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val HEARTBEAT_INTERVAL_MS = 1_000L
        const val INPUT_INTERVAL_MS = 50L
        const val AUTH_TIMEOUT_MS = 5_000L
        const val RESPONSE_TIMEOUT_MS = 5_000L
    }
}
