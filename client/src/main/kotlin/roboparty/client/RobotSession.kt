package roboparty.client

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import roboparty.protocol.AuthException
import roboparty.protocol.ControlInput
import roboparty.protocol.Controls
import roboparty.protocol.Direction
import roboparty.protocol.GameButton
import roboparty.protocol.JsonMessages
import roboparty.protocol.LeaseState
import roboparty.protocol.ProtoMessages
import roboparty.protocol.ProtocolException
import roboparty.protocol.ServerErrors
import roboparty.protocol.ServerEvent
import roboparty.protocol.StopAck
import roboparty.protocol.StopFailedException
import roboparty.protocol.StopStatus
import roboparty.protocol.TransportException
import roboparty.protocol.TransportKind
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Server errors that end control but not the session; see [RobotSession.applyServerError]. */
private val STOP_ERROR_CODES = setOf("CONTROL_STOPPED", "STOPPED", "STOP_FAILED")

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
    val leased: Boolean = false,
    val leaseStatus: String? = null,
    val leaseTtlMs: Long? = null,
    val inputTimeoutMs: Long? = null,
)

data class TelemetrySnapshot(
    val battery: JsonObject? = null,
    val imu: JsonObject? = null,
    val motors: JsonObject? = null,
    val updatedAtMs: Long = 0L,
)

/** One received telemetry frame, kept for history and export. */
data class TelemetryFrame(
    val type: String,
    val payload: JsonObject,
    val receivedAtMs: Long,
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
    private val waiters = mutableListOf<PendingWaiter>()
    private val desiredInput = AtomicReference(ControlInput())
    private val sequence = AtomicInteger()

    private val _state = MutableStateFlow(SessionState())
    override val state: StateFlow<SessionState> = _state

    private val _telemetry = MutableStateFlow(TelemetrySnapshot())
    override val telemetry: StateFlow<TelemetrySnapshot> = _telemetry

    private val _telemetryHistory = MutableStateFlow<List<TelemetryFrame>>(emptyList())
    override val telemetryHistory: StateFlow<List<TelemetryFrame>> = _telemetryHistory
    private val historyByType = mutableMapOf<String, ArrayDeque<TelemetryFrame>>()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError

    private var inboundJob: Job? = null
    private var heartbeatJob: Job? = null
    private var inputJob: Job? = null
    private var leased = false
    private var leaseTtlMs = DEFAULT_LEASE_TTL_MS
    private var inputTimeoutMs = DEFAULT_INPUT_TIMEOUT_MS
    private var closedIntentionally = false

    override var sessionToken: String? = null
        private set

    override suspend fun connect(bearerToken: String?) {
        check(_state.value.phase == SessionPhase.DISCONNECTED) { "session already started" }
        _state.value = SessionState(SessionPhase.CONNECTING)
        startInbound()

        // `/ws` authenticates during the HTTP upgrade with Bearer only; there is no
        // challenge/auth_result handshake on the protobuf channel.
        if (config.transport == TransportKind.PROTO) {
            if (bearerToken.isNullOrBlank()) {
                throw AuthException("bearer token required for protobuf transport", "AUTH_REQUIRED")
            }
            transport.connect(bearerToken)
            val connEvent = awaitEvent({ it is ServerEvent.ConnEvent }, AUTH_TIMEOUT_MS)
            val conn = (connEvent as ServerEvent.ConnEvent).value
            if (conn.protocolVersion < 2) {
                throw ProtocolException("rp_server protocol v2 required, got ${conn.protocolVersion}")
            }
            sessionToken = bearerToken
            _state.value = _state.value.copy(
                phase = SessionPhase.IDLE,
                protocolVersion = conn.protocolVersion,
                features = conn.features,
            )
            return
        }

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
        _state.value = _state.value.copy(phase = SessionPhase.LEASE_PENDING, leaseStatus = "pending")
        // A late ack from a previous release must never be mistaken for this grant.
        dropLeaseEvents()
        transport.send(JsonMessages.encode(JsonMessages.leaseAcquire()))
        try {
            val event = awaitEvent({ isLeaseGrant(it) }, RESPONSE_TIMEOUT_MS)
            val lease = (event as ServerEvent.LeaseEvent).value
            ServerErrors.fromLeaseStatus(lease.status)?.let { throw it }
            if (lease.status?.lowercase() != "acquired") {
                throw ProtocolException("unexpected lease response: ${lease.status}")
            }
            leased = true
            applyLeaseHint(lease)
            _lastError.value = null
            _state.value = _state.value.copy(
                phase = SessionPhase.LEASED,
                detail = null,
                leased = true,
                leaseStatus = "acquired",
            )
            startHeartbeat()
            startInputLoop()
        } catch (error: Throwable) {
            // A busy robot, a rejected grant or a timeout is a race, not a dead session:
            // roll back to IDLE so the operator can retry instead of sitting in LEASE_PENDING.
            if (!leased && _state.value.phase == SessionPhase.LEASE_PENDING) {
                _state.value = _state.value.copy(
                    phase = SessionPhase.IDLE,
                    detail = null,
                    leased = false,
                    leaseStatus = "idle",
                )
            }
            throw error
        }
    }

    override suspend fun release() {
        stopInput(sendNeutral = false)
        heartbeatJob?.cancel()
        heartbeatJob = null
        if (leased) {
            runCatching {
                sendControlFrame(ControlInput(), force = true)
                transport.send(JsonMessages.encode(JsonMessages.leaseRelease()))
                // Wait for the server receipt so it cannot be parked and reused by a later acquire.
                awaitEvent({ isLeaseReleaseAck(it) }, RELEASE_ACK_TIMEOUT_MS)
            }
            leased = false
        }
        dropLeaseEvents()
        if (_state.value.phase != SessionPhase.ERROR) {
            _state.value = _state.value.copy(
                phase = SessionPhase.IDLE,
                detail = null,
                leased = false,
                leaseStatus = "released",
            )
        }
    }

    override fun updateInput(input: ControlInput) {
        desiredInput.set(input)
        if (leased && inputJob?.isActive != true) startInputLoop()
    }

    override fun move(direction: Direction, speed: Float) {
        val (rightX, rightY) = Controls.directionAxes(direction, speed)
        // rp_server mirrors the left stick to AXIS_RX/RY only while the right stick is
        // centred, so a direction command must clear the joystick axes.
        desiredInput.set(
            desiredInput.get().copy(
                leftStickX = 0f,
                leftStickY = 0f,
                rightStickX = rightX,
                rightStickY = rightY,
            )
        )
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
        val pressed = base.copy(buttons = base.buttons + button)
        desiredInput.set(pressed)
        try {
            sendControlFrame(pressed, force = true)
            delay(holdMs)
        } finally {
            desiredInput.set(base)
            sendControlFrame(base, force = true)
        }
    }

    override suspend fun enableSequence() {
        for (button in listOf(GameButton.X, GameButton.A, GameButton.B)) {
            pressButton(button, holdMs = 100)
            delay(150)
        }
    }

    override suspend fun requestStop(): StopAck {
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
        _state.value = _state.value.copy(
            phase = SessionPhase.STOPPED,
            detail = "software stop confirmed",
            leased = false,
            leaseStatus = "stopped",
        )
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
        _lastError.value = null
    }

    override suspend fun policyStart(name: String) {
        requireProto()
        if (!leased) acquire()
        val event = sendProto(
            ProtoMessages.policy(name, start = true, sequence = sequence.incrementAndGet(), deviceId = deviceId(), nowMs = System.currentTimeMillis()),
        ) { it is ServerEvent.PolicyEvent }
        val status = (event as ServerEvent.PolicyEvent).value
        if (status.state == "STATE_FAIL") {
            throw TransportException(status.message.ifBlank { "policy start failed" }, "POLICY_FAILED")
        }
    }

    override suspend fun policyStop(name: String) {
        requireProto()
        val event = sendProto(
            ProtoMessages.policy(name, start = false, sequence = sequence.incrementAndGet(), deviceId = deviceId(), nowMs = System.currentTimeMillis()),
        ) { it is ServerEvent.PolicyEvent }
        val status = (event as ServerEvent.PolicyEvent).value
        if (status.state == "STATE_FAIL") {
            throw TransportException(status.message.ifBlank { "policy stop failed" }, "POLICY_FAILED")
        }
    }

    override suspend fun reset(token: String?) {
        requireProto()
        if (!leased) acquire()
        val event = sendProto(
            ProtoMessages.reset(token.orEmpty(), sequence.incrementAndGet(), deviceId(), System.currentTimeMillis()),
        ) { it is ServerEvent.ResetEvent }
        if (!(event as ServerEvent.ResetEvent).value.ok) {
            throw AuthException("reset rejected: admin scope required", "FORBIDDEN")
        }
    }

    override suspend fun skillAction(actionId: String, requestId: String) {
        requireProto()
        if (!leased) acquire()
        // rp_server's binary /ws handler logs skill_action and sends no response.
        transport.sendBinary(
            ProtoMessages.skill(actionId, requestId, sequence.incrementAndGet(), deviceId(), System.currentTimeMillis()),
        )
    }

    private fun requireProto() {
        if (config.transport != TransportKind.PROTO) {
            throw UnsupportedOperationException("command requires the protobuf transport")
        }
    }

    private fun deviceId(): String = appKey?.appKeyId ?: config.host

    private suspend fun sendProto(
        bytes: ByteArray,
        predicate: (ServerEvent) -> Boolean,
    ): ServerEvent {
        ensureConnected()
        transport.sendBinary(bytes)
        return awaitEvent(predicate, RESPONSE_TIMEOUT_MS)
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
            val serverError = (event as? ServerEvent.ErrorServerEvent)?.let {
                ServerErrors.from(it.value.code, it.value.message)
            }
            if (serverError != null) {
                // A protocol error aborts every outstanding request at once.
                val hadWaiters = waiters.isNotEmpty()
                waiters.forEach { it.deferred.completeExceptionally(serverError) }
                waiters.clear()
                if (!hadWaiters) {
                    parked.add(event)
                    trimParked()
                }
                return@withLock
            }
            val matched = waiters.filter { it.predicate(event) }
            if (matched.isNotEmpty()) {
                matched.forEach { waiter ->
                    waiter.deferred.complete(event)
                    waiters.remove(waiter)
                }
            } else if (event !is ServerEvent.TelemetryServerEvent) {
                // Telemetry is already folded into the snapshot; queueing it at 50Hz
                // would evict the responses that actually need to be parked.
                parked.add(event)
                trimParked()
            }
        }
    }

    private fun trimParked() {
        if (parked.size > PARKED_LIMIT) parked.removeFirst()
    }

    private fun applyEvent(event: ServerEvent) {
        when (event) {
            is ServerEvent.AuthResultEvent -> {
                _state.value = _state.value.copy(features = event.value.features)
            }

            is ServerEvent.ConnEvent -> {
                _state.value = _state.value.copy(features = event.value.features)
            }

            is ServerEvent.PolicyEvent -> {
                if (event.value.state == "STATE_FAIL") {
                    _lastError.value = event.value.message.ifBlank { "policy failed" }
                }
            }

            is ServerEvent.ResetEvent -> {
                if (!event.value.ok) _lastError.value = "reset rejected"
            }

            is ServerEvent.LeaseEvent -> {
                applyLeaseHint(event.value)
                val status = event.value.status?.lowercase()
                val phase = when (status) {
                    "acquired", "heartbeat" -> {
                        leased = true
                        SessionPhase.LEASED
                    }

                    "stopped" -> {
                        leased = false
                        SessionPhase.STOPPED
                    }

                    "released", "expired" -> {
                        leased = false
                        SessionPhase.IDLE
                    }

                    else -> null
                }
                _state.value = _state.value.copy(
                    phase = phase ?: _state.value.phase,
                    leased = leased,
                    leaseStatus = status ?: _state.value.leaseStatus,
                    leaseTtlMs = leaseTtlMs,
                    inputTimeoutMs = inputTimeoutMs,
                )
            }

            is ServerEvent.StopEvent -> {
                if (event.value.status == "stopped") {
                    leased = false
                    _state.value = _state.value.copy(
                        phase = SessionPhase.STOPPED,
                        leased = false,
                        leaseStatus = "stopped",
                    )
                }
            }

            is ServerEvent.ErrorServerEvent -> applyServerError(
                event.value.code,
                "${event.value.code ?: "ERROR"}: ${event.value.message.orEmpty()}",
            )

            is ServerEvent.TelemetryServerEvent -> {
                val raw = event.value.raw
                val type = event.value.type
                val receivedAtMs = System.currentTimeMillis()
                _telemetry.value = when (type) {
                    "battery" -> _telemetry.value.copy(battery = raw)
                    "imu" -> _telemetry.value.copy(imu = raw)
                    "motors" -> _telemetry.value.copy(motors = raw)
                    else -> _telemetry.value
                }.copy(updatedAtMs = receivedAtMs)
                if (isRecordedTelemetry(type)) {
                    val queue = historyByType.getOrPut(type) { ArrayDeque() }
                    queue.addLast(TelemetryFrame(type, raw, receivedAtMs))
                    while (queue.size > TELEMETRY_HISTORY_LIMIT) queue.removeFirst()
                    _telemetryHistory.value = historyByType.values
                        .flatMap { it.toList() }
                        .sortedBy { it.receivedAtMs }
                }
            }

            else -> Unit
        }
    }

    private fun applyLeaseHint(lease: LeaseState) {
        lease.ttl_ms?.let { leaseTtlMs = it }
        lease.input_timeout_ms?.let { inputTimeoutMs = it }
    }

    /**
     * `ERROR` is terminal, so only transport, auth and protocol-version failures may land
     * there. rp_server answers a contended `lease.acquire` with `error{CONTROL_BUSY}`; that
     * must leave the session usable, otherwise one lost race bricks the app until reconnect.
     */
    private fun applyServerError(code: String?, message: String) {
        _lastError.value = message
        when {
            !ServerErrors.isRecoverable(code) -> {
                _state.value = _state.value.copy(phase = SessionPhase.ERROR, detail = message)
            }

            code != null && code.uppercase() in STOP_ERROR_CODES -> {
                leased = false
                _state.value = _state.value.copy(
                    phase = SessionPhase.STOPPED,
                    detail = null,
                    leased = false,
                    leaseStatus = "stopped",
                )
            }

            else -> {
                // acquire() rolls LEASE_PENDING back to IDLE after the thrown LeaseBusyException.
                _state.value = _state.value.copy(detail = null)
            }
        }
    }

    /** `acquired`/`heartbeat`/`busy`/`stopped` all answer an acquire; `released` never does. */
    private fun isLeaseGrant(event: ServerEvent): Boolean {
        if (event !is ServerEvent.LeaseEvent) return false
        return !isReleaseStatus(event.value.status)
    }

    private fun isLeaseReleaseAck(event: ServerEvent): Boolean {
        if (event !is ServerEvent.LeaseEvent) return false
        return isReleaseStatus(event.value.status)
    }

    /** `released` and `expired` only ever answer a release, never an acquire. */
    private fun isReleaseStatus(status: String?): Boolean {
        val normalised = status?.lowercase()
        return normalised == "released" || normalised == "expired"
    }

    private suspend fun awaitEvent(
        predicate: (ServerEvent) -> Boolean,
        timeoutMs: Long,
    ): ServerEvent {
        val pending = PendingWaiter(predicate, CompletableDeferred())
        mutex.withLock {
            val index = parked.indexOfFirst(predicate)
            if (index >= 0) {
                return parked.removeAt(index)
            }
            waiters.add(pending)
        }
        return try {
            withTimeout(timeoutMs) { pending.deferred.await() }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock { waiters.remove(pending) }
            }
        }
    }

    private suspend fun dropLeaseEvents() {
        mutex.withLock {
            val iterator = parked.iterator()
            while (iterator.hasNext()) {
                if (iterator.next() is ServerEvent.LeaseEvent) iterator.remove()
            }
        }
    }

    private suspend fun onInboundClosed(cause: Throwable?) {
        if (closedIntentionally) return
        val error = cause ?: TransportException("WebSocket closed")
        _lastError.value = error.message ?: "connection closed"
        _state.value = _state.value.copy(phase = SessionPhase.ERROR, detail = error.message, leased = false)
        leased = false
        mutex.withLock {
            waiters.forEach { it.deferred.completeExceptionally(error) }
            waiters.clear()
        }
    }

    private fun startHeartbeat() {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = scope.launch {
            while (isActive && leased && !closedIntentionally) {
                delay(heartbeatIntervalMs())
                if (!leased || closedIntentionally) continue
                runCatching {
                    transport.send(JsonMessages.encode(JsonMessages.heartbeat()))
                }.onFailure { error ->
                    _lastError.value = "heartbeat failed: ${error.message}"
                    leased = false
                    _state.value = _state.value.copy(
                        phase = SessionPhase.ERROR,
                        detail = "heartbeat failed",
                        leased = false,
                    )
                }
            }
        }
    }

    private fun startInputLoop() {
        if (inputJob?.isActive == true) return
        inputJob = scope.launch {
            while (isActive && leased && !closedIntentionally) {
                sendControlFrame(desiredInput.get())
                delay(inputIntervalMs())
            }
        }
    }

    private suspend fun sendControlFrame(input: ControlInput, force: Boolean = false) {
        if (!leased && !force) return
        val next = sequence.incrementAndGet()
        if (config.transport == TransportKind.PROTO) {
            transport.sendBinary(
                ProtoMessages.control(input, next, deviceId(), System.currentTimeMillis()),
            )
        } else {
            transport.send(JsonMessages.encode(JsonMessages.control(next, input)))
        }
    }

    /** Only the three documented telemetry channels are kept in the export history. */
    private fun isRecordedTelemetry(type: String): Boolean =
        type == "battery" || type == "imu" || type == "motors"

    private fun randomHex(): String {
        val bytes = SecureRandom().generateSeed(8)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun heartbeatIntervalMs(): Long = (leaseTtlMs / 3).coerceIn(MIN_HEARTBEAT_MS, MAX_HEARTBEAT_MS)

    private fun inputIntervalMs(): Long = (inputTimeoutMs / 10).coerceIn(MIN_INPUT_MS, MAX_INPUT_MS)

    private companion object {
        const val DEFAULT_LEASE_TTL_MS = 3_000L
        const val DEFAULT_INPUT_TIMEOUT_MS = 500L
        const val MIN_HEARTBEAT_MS = 200L
        const val MAX_HEARTBEAT_MS = 5_000L
        const val MIN_INPUT_MS = 20L
        const val MAX_INPUT_MS = 100L
        const val AUTH_TIMEOUT_MS = 5_000L
        const val RESPONSE_TIMEOUT_MS = 5_000L
        const val RELEASE_ACK_TIMEOUT_MS = 2_000L
        const val TELEMETRY_HISTORY_LIMIT = 300
        const val PARKED_LIMIT = 64
    }
}
