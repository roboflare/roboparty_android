package roboparty.client

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import roboparty.protocol.AuthException
import roboparty.protocol.AuthResult
import roboparty.protocol.Challenge
import roboparty.protocol.ControlInput
import roboparty.protocol.Direction
import roboparty.protocol.ErrorEvent
import roboparty.protocol.GameButton
import roboparty.protocol.LeaseBusyException
import roboparty.protocol.LeaseState
import roboparty.protocol.ProtocolException
import roboparty.protocol.ProtocolJson
import roboparty.protocol.ServerEvent
import roboparty.protocol.StopAck
import roboparty.protocol.StopFailedException
import roboparty.protocol.StoppedException
import roboparty.protocol.TelemetryEvent
import roboparty.protocol.UnknownEvent
import java.io.IOException
import java.security.KeyPairGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
private fun String.asJsonObject() = ProtocolJson.json.parseToJsonElement(this).jsonObject

private fun fakeAppKey(): FakeAppKeyProvider {
    val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    return FakeAppKeyProvider(keyPair)
}

private fun authResult(
    ok: Boolean = true,
    token: String? = "token",
    version: Int? = 2,
    features: List<String> = listOf("stop-receipt-v2"),
    reason: String? = null,
) = AuthResult(
    ok = ok,
    token = token,
    expires_at = 42L,
    protocol_version = version?.let(::JsonPrimitive),
    features = features,
    reason = reason,
)

@OptIn(ExperimentalCoroutinesApi::class)
private class FakeTransport(
    var failOnMessage: String? = null,
) : RobotTransport {
    override val incoming = Channel<ServerEvent>(Channel.UNLIMITED)
    val sent = mutableListOf<String>()
    val sentBinary = mutableListOf<ByteArray>()
    val connectCalls = mutableListOf<String?>()
    var closeCount = 0
    var closeCode = 0
    var closeReason = ""

    override suspend fun connect(bearerToken: String?) {
        connectCalls.add(bearerToken)
    }

    override suspend fun send(text: String) {
        sent.add(text)
        val failure = failOnMessage
        if (failure != null && text.contains(failure)) {
            throw IOException("send failed")
        }
    }

    override suspend fun sendBinary(bytes: ByteArray) {
        sentBinary += bytes
    }

    override suspend fun close(code: Int, reason: String) {
        closeCount++
        closeCode = code
        closeReason = reason
        incoming.close()
    }

    fun emit(event: ServerEvent) {
        incoming.trySend(event)
    }

    fun fail(error: Throwable) {
        incoming.close(error)
    }

    fun types(): List<String> = sent.map { it.asJsonObject().getValue("type").jsonPrimitive.content }

    fun lastJson() = sent.last().asJsonObject()
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun newSession(
    scheduler: TestCoroutineScheduler,
    transport: FakeTransport = FakeTransport(),
    appKey: AppKeyProvider? = fakeAppKey(),
) = RobotSession(
    config = RobotConnectionConfig("127.0.0.1"),
    tlsPin = "a".repeat(64),
    appKey = appKey,
    transportFactory = { _, _ -> transport },
    dispatcher = StandardTestDispatcher(scheduler),
)

@OptIn(ExperimentalCoroutinesApi::class)
private fun <T> TestScope.detached(block: suspend CoroutineScope.() -> T): Deferred<T> =
    CoroutineScope(coroutineContext + SupervisorJob()).async(block = block)

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun TestScope.connectWithBearer(
    session: RobotSession,
    transport: FakeTransport,
    scheduler: TestCoroutineScheduler,
    token: String = "service-token",
    result: AuthResult = authResult(),
) {
    val job = launch { session.connect(token) }
    scheduler.runCurrent()
    transport.emit(ServerEvent.AuthResultEvent(result))
    scheduler.runCurrent()
    job.join()
}

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun TestScope.connectWithChallenge(
    session: RobotSession,
    transport: FakeTransport,
    scheduler: TestCoroutineScheduler,
    result: AuthResult = authResult(),
) {
    val job = launch { session.connect() }
    scheduler.runCurrent()
    transport.emit(ServerEvent.ChallengeEvent(Challenge("challenge-code")))
    scheduler.runCurrent()
    transport.emit(ServerEvent.AuthResultEvent(result))
    scheduler.runCurrent()
    job.join()
}

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun TestScope.acquireLease(
    session: RobotSession,
    transport: FakeTransport,
    scheduler: TestCoroutineScheduler,
    status: String = "acquired",
) {
    val job = launch { session.acquire() }
    scheduler.runCurrent()
    transport.emit(ServerEvent.LeaseEvent(LeaseState(status, 3000L, 500L)))
    scheduler.runCurrent()
    job.join()
}

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun TestScope.failureOf(
    @Suppress("UNUSED_PARAMETER") scheduler: TestCoroutineScheduler,
    block: suspend () -> Unit,
): Throwable {
    var failure: Throwable? = null
    try {
        block()
    } catch (error: Throwable) {
        failure = error
    }
    return requireNotNull(failure) { "expected failure but block completed" }
}

private fun RobotSession.setLeasedForTest(value: Boolean) {
    val field = RobotSession::class.java.getDeclaredField("leased")
    field.isAccessible = true
    field.setBoolean(this, value)
}

private fun lastControlFrame(transport: FakeTransport): JsonObject = transport.sent
    .map { it.asJsonObject() }
    .last { it.getValue("type").jsonPrimitive.content == "control" }

private fun RobotSession.setHeartbeatJobForTest(job: Job?) {
    val field = RobotSession::class.java.getDeclaredField("heartbeatJob")
    field.isAccessible = true
    field.set(this, job)
}

@OptIn(ExperimentalCoroutinesApi::class)
class RobotSessionTest {

    @Test
    fun `challenge auth then lease acquire sends expected frames`() = runTest {
        val appKey = fakeAppKey()
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport, appKey)

        val connectJob = launch { session.connect() }
        testScheduler.runCurrent()
        assertEquals("auth_request", transport.lastJson().getValue("type").jsonPrimitive.content)

        transport.emit(ServerEvent.ChallengeEvent(Challenge("challenge-code")))
        testScheduler.runCurrent()
        val response = transport.lastJson()
        assertEquals("challenge_response", response.getValue("type").jsonPrimitive.content)
        assertEquals(appKey.appKeyId, response.getValue("device_id").jsonPrimitive.content)

        transport.emit(ServerEvent.AuthResultEvent(authResult()))
        testScheduler.runCurrent()
        connectJob.join()
        assertEquals(SessionPhase.IDLE, session.state.value.phase)
        assertEquals(2, session.state.value.protocolVersion)
        assertEquals(listOf("stop-receipt-v2"), session.state.value.features)

        val acquireJob = launch { session.acquire() }
        testScheduler.runCurrent()
        assertEquals("lease.acquire", transport.lastJson().getValue("type").jsonPrimitive.content)
        transport.emit(ServerEvent.LeaseEvent(LeaseState("acquired", 3000L, 500L)))
        testScheduler.runCurrent()
        acquireJob.join()
        assertEquals(SessionPhase.LEASED, session.state.value.phase)
        assertTrue(transport.types().contains("control"))

        session.close()
    }

    @Test
    fun `bearer connect uses token and exposes session state`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport, appKey = null)

        connectWithBearer(session, transport, testScheduler)

        assertEquals(listOf<String?>("service-token"), transport.connectCalls)
        assertEquals("token", session.sessionToken)
        assertEquals(SessionPhase.IDLE, session.state.value.phase)
        assertNull(session.state.value.detail)
        session.close()
    }

    @Test
    fun `connect validates state app key and auth failures`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)

        assertIs<IllegalStateException>(failureOf(testScheduler) { session.connect("again") })
        session.close()

        val noKeyTransport = FakeTransport()
        val noKeySession = newSession(testScheduler, noKeyTransport, appKey = null)
        val noKeyError = failureOf(testScheduler) { noKeySession.connect(" ") }
        assertIs<AuthException>(noKeyError)
        assertEquals("AUTH_REQUIRED", noKeyError.code)
        noKeySession.close()

        val failedTransport = FakeTransport()
        val failedSession = newSession(testScheduler, failedTransport)
        val failedJob = detached {
            failedSession.connect("token")
        }
        testScheduler.runCurrent()
        failedTransport.emit(ServerEvent.AuthResultEvent(authResult(ok = false, reason = "denied")))
        testScheduler.runCurrent()
        assertIs<AuthException>(assertFailsWith<Throwable> { failedJob.await() })
        failedSession.close()

        val missingTokenTransport = FakeTransport()
        val missingTokenSession = newSession(testScheduler, missingTokenTransport)
        val missingTokenJob = detached { missingTokenSession.connect("token") }
        testScheduler.runCurrent()
        missingTokenTransport.emit(ServerEvent.AuthResultEvent(authResult(token = null)))
        testScheduler.runCurrent()
        assertIs<AuthException>(assertFailsWith<Throwable> { missingTokenJob.await() })
        missingTokenSession.close()

        val noVersionTransport = FakeTransport()
        val noVersionSession = newSession(testScheduler, noVersionTransport)
        val noVersionJob = detached { noVersionSession.connect("token") }
        testScheduler.runCurrent()
        noVersionTransport.emit(ServerEvent.AuthResultEvent(authResult(version = null)))
        testScheduler.runCurrent()
        assertIs<ProtocolException>(assertFailsWith<Throwable> { noVersionJob.await() })
        noVersionSession.close()

        val oldVersionTransport = FakeTransport()
        val oldVersionSession = newSession(testScheduler, oldVersionTransport)
        val oldVersionJob = detached { oldVersionSession.connect("token") }
        testScheduler.runCurrent()
        oldVersionTransport.emit(ServerEvent.AuthResultEvent(authResult(version = 1)))
        testScheduler.runCurrent()
        assertIs<ProtocolException>(assertFailsWith<Throwable> { oldVersionJob.await() })
        oldVersionSession.close()
    }

    @Test
    fun `connect consumes parked events and error waiters`() = runTest {
        val parkedTransport = FakeTransport()
        val parkedSession = newSession(testScheduler, parkedTransport, appKey = null)
        repeat(70) { parkedTransport.emit(ServerEvent.UnknownServerEvent(UnknownEvent("noise", JsonObject(emptyMap())))) }
        parkedTransport.emit(ServerEvent.AuthResultEvent(authResult()))
        parkedSession.connect("token")
        assertEquals(SessionPhase.IDLE, parkedSession.state.value.phase)
        parkedSession.close()

        val errorTransport = FakeTransport()
        val errorSession = newSession(testScheduler, errorTransport, appKey = null)
        val errorJob = detached { errorSession.connect("token") }
        testScheduler.runCurrent()
        errorTransport.emit(ServerEvent.ErrorServerEvent(ErrorEvent("UNAUTHORIZED", "bad token")))
        testScheduler.runCurrent()
        assertIs<AuthException>(assertFailsWith<Throwable> { errorJob.await() })
        errorSession.close()
    }

    @Test
    fun `inbound closure transitions to error and fails waiters`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport, appKey = null)
        connectWithBearer(session, transport, testScheduler)

        transport.incoming.close()
        testScheduler.runCurrent()
        assertEquals(SessionPhase.ERROR, session.state.value.phase)
        assertEquals("WebSocket closed", session.lastError.value)
        session.close()

        val causeTransport = FakeTransport()
        val causeSession = newSession(testScheduler, causeTransport, appKey = null)
        connectWithBearer(causeSession, causeTransport, testScheduler)
        causeTransport.fail(IOException("boom"))
        testScheduler.runCurrent()
        assertEquals("boom", causeSession.lastError.value)
        causeSession.close()

        val waitingTransport = FakeTransport()
        val waitingSession = newSession(testScheduler, waitingTransport, appKey = null)
        val waitingJob = detached { waitingSession.connect("token") }
        testScheduler.runCurrent()
        waitingTransport.fail(IOException("dropped"))
        testScheduler.runCurrent()
        assertIs<IOException>(assertFailsWith<Throwable> { waitingJob.await() })
        waitingSession.close()
    }

    @Test
    fun `acquire validates lease responses and connection state`() = runTest {
        val disconnected = newSession(testScheduler)
        assertIs<IllegalStateException>(failureOf(testScheduler) { disconnected.acquire() })
        disconnected.close()

        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)

        val busyJob = detached { session.acquire() }
        testScheduler.runCurrent()
        transport.emit(ServerEvent.LeaseEvent(LeaseState("BUSY")))
        testScheduler.runCurrent()
        assertIs<LeaseBusyException>(assertFailsWith<Throwable> { busyJob.await() })

        val stoppedJob = detached { session.acquire() }
        testScheduler.runCurrent()
        transport.emit(ServerEvent.LeaseEvent(LeaseState("STOPPED")))
        testScheduler.runCurrent()
        assertIs<StoppedException>(assertFailsWith<Throwable> { stoppedJob.await() })

        val unexpectedJob = detached { session.acquire() }
        testScheduler.runCurrent()
        transport.emit(ServerEvent.LeaseEvent(LeaseState("denied")))
        testScheduler.runCurrent()
        assertIs<ProtocolException>(assertFailsWith<Throwable> { unexpectedJob.await() })

        val clearedJob = detached { session.acquire() }
        testScheduler.runCurrent()
        transport.emit(ServerEvent.LeaseEvent(LeaseState("cleared")))
        testScheduler.runCurrent()
        assertIs<ProtocolException>(assertFailsWith<Throwable> { clearedJob.await() })

        acquireLease(session, transport, testScheduler)
        acquireLease(session, transport, testScheduler, status = "heartbeat")
        assertEquals(SessionPhase.LEASED, session.state.value.phase)
        session.close()
    }

    @Test
    fun `control busy error keeps the session retryable`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)

        // rp_server answers a contended acquire with an error frame, not a lease{status:busy}.
        val busyJob = detached { session.acquire() }
        testScheduler.runCurrent()
        transport.emit(ServerEvent.ErrorServerEvent(ErrorEvent("CONTROL_BUSY", "another session owns control")))
        testScheduler.runCurrent()

        assertIs<LeaseBusyException>(assertFailsWith<Throwable> { busyJob.await() })
        assertEquals(SessionPhase.IDLE, session.state.value.phase)
        assertTrue(!session.state.value.leased)
        assertTrue(session.lastError.value.orEmpty().startsWith("CONTROL_BUSY"))

        acquireLease(session, transport, testScheduler)
        assertEquals(SessionPhase.LEASED, session.state.value.phase)
        assertNull(session.lastError.value)
        session.close()
    }

    @Test
    fun `control stopped error moves the session to stopped`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)
        acquireLease(session, transport, testScheduler)

        transport.emit(ServerEvent.ErrorServerEvent(ErrorEvent("CONTROL_STOPPED", "software stop")))
        testScheduler.runCurrent()

        assertEquals(SessionPhase.STOPPED, session.state.value.phase)
        assertTrue(!session.state.value.leased)

        val clearJob = launch { session.clearStop() }
        testScheduler.runCurrent()
        transport.emit(ServerEvent.StopEvent(StopAck(status = "cleared")))
        testScheduler.runCurrent()
        clearJob.join()
        assertEquals(SessionPhase.IDLE, session.state.value.phase)
        assertNull(session.lastError.value)
        session.close()
    }

    @Test
    fun `lease and telemetry events update session state`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)
        acquireLease(session, transport, testScheduler)

        transport.emit(ServerEvent.LeaseEvent(LeaseState("heartbeat")))
        testScheduler.runCurrent()
        assertEquals(SessionPhase.LEASED, session.state.value.phase)

        transport.emit(ServerEvent.LeaseEvent(LeaseState("stopped")))
        testScheduler.runCurrent()
        assertEquals(SessionPhase.STOPPED, session.state.value.phase)

        transport.emit(ServerEvent.LeaseEvent(LeaseState("released")))
        testScheduler.runCurrent()
        assertEquals(SessionPhase.IDLE, session.state.value.phase)

        transport.emit(ServerEvent.LeaseEvent(LeaseState("expired")))
        testScheduler.runCurrent()
        assertEquals(SessionPhase.IDLE, session.state.value.phase)

        transport.emit(ServerEvent.LeaseEvent(LeaseState("mystery")))
        testScheduler.runCurrent()
        assertEquals(SessionPhase.IDLE, session.state.value.phase)

        transport.emit(ServerEvent.StopEvent(StopAck(status = "stopped")))
        testScheduler.runCurrent()
        assertEquals(SessionPhase.STOPPED, session.state.value.phase)

        transport.emit(ServerEvent.ErrorServerEvent(ErrorEvent("E", "m")))
        testScheduler.runCurrent()
        assertEquals(SessionPhase.ERROR, session.state.value.phase)
        assertEquals("E: m", session.lastError.value)

        transport.emit(ServerEvent.AuthResultEvent(authResult(features = listOf("new-feature"))))
        testScheduler.runCurrent()
        assertEquals(listOf("new-feature"), session.state.value.features)

        val battery = JsonObject(mapOf("soc" to JsonPrimitive(0.5)))
        val imu = JsonObject(mapOf("yaw" to JsonPrimitive(1)))
        val motors = JsonObject(mapOf("left" to JsonPrimitive(2)))
        transport.emit(ServerEvent.TelemetryServerEvent(TelemetryEvent("battery", battery)))
        transport.emit(ServerEvent.TelemetryServerEvent(TelemetryEvent("imu", imu)))
        transport.emit(ServerEvent.TelemetryServerEvent(TelemetryEvent("motors", motors)))
        transport.emit(ServerEvent.TelemetryServerEvent(TelemetryEvent("other", JsonObject(emptyMap()))))
        testScheduler.runCurrent()
        assertEquals(battery, session.telemetry.value.battery)
        assertEquals(imu, session.telemetry.value.imu)
        assertEquals(motors, session.telemetry.value.motors)
        assertTrue(session.telemetry.value.updatedAtMs > 0L)

        session.close()
    }

    @Test
    fun `release closes lease and clear is idempotent`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)
        acquireLease(session, transport, testScheduler)

        session.release()
        assertEquals(SessionPhase.IDLE, session.state.value.phase)
        assertTrue(transport.types().contains("lease.release"))
        assertEquals(listOf("control", "lease.release"), transport.types().takeLast(2))

        session.close()
        session.close()
        assertEquals(SessionPhase.DISCONNECTED, session.state.value.phase)
        assertEquals(1, transport.closeCount)
        assertEquals(1000, transport.closeCode)
        assertEquals("client closed", transport.closeReason)
    }

    @Test
    fun `release preserves error phase and close survives send failure`() = runTest {
        val errorTransport = FakeTransport()
        val errorSession = newSession(testScheduler, errorTransport)
        connectWithBearer(errorSession, errorTransport, testScheduler)
        errorTransport.emit(ServerEvent.ErrorServerEvent(ErrorEvent("E", "m")))
        testScheduler.runCurrent()
        errorSession.release()
        assertEquals(SessionPhase.ERROR, errorSession.state.value.phase)
        errorSession.close()

        val failingTransport = FakeTransport()
        val failingSession = newSession(testScheduler, failingTransport)
        connectWithBearer(failingSession, failingTransport, testScheduler)
        acquireLease(failingSession, failingTransport, testScheduler)
        failingTransport.failOnMessage = "control"
        failingSession.close()
        assertEquals(SessionPhase.DISCONNECTED, failingSession.state.value.phase)
    }

    @Test
    fun `input updates buttons and enable sequence`() = runTest {
        val baseTransport = FakeTransport()
        val baseSession = newSession(testScheduler, baseTransport)
        connectWithBearer(baseSession, baseTransport, testScheduler)
        baseSession.updateInput(ControlInput(leftStickX = 1f))
        testScheduler.runCurrent()
        assertTrue(baseTransport.types().none { it == "control" })
        baseSession.close()

        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)
        session.setLeasedForTest(true)

        session.updateInput(ControlInput(leftStickX = 1f))
        testScheduler.runCurrent()
        assertEquals(1.0, transport.lastJson().getValue("left_stick_x").jsonPrimitive.content.toDouble())
        session.updateInput(ControlInput(leftStickX = 1f))
        testScheduler.runCurrent()

        assertIs<IllegalStateException>(failureOf(testScheduler) {
            newSession(testScheduler).pressButton(GameButton.X, holdMs = 0)
        })

        session.stopInput(sendNeutral = false)
        val beforePress = transport.types().count { it == "control" }
        session.pressButton(GameButton.A, holdMs = 0)
        val pressed = transport.sent[beforePress].asJsonObject()
        val released = transport.sent[beforePress + 1].asJsonObject()
        assertEquals(true, pressed.getValue("btn_a").jsonPrimitive.content.toBoolean())
        assertEquals(false, released.getValue("btn_a").jsonPrimitive.content.toBoolean())

        val beforeStop = transport.types().count { it == "control" }
        session.stopInput(sendNeutral = false)
        assertEquals(beforeStop, transport.types().count { it == "control" })
        session.stopInput(sendNeutral = true)
        assertEquals(beforeStop + 1, transport.types().count { it == "control" })

        val beforeSequence = transport.types().count { it == "control" }
        session.enableSequence()
        val sequenceFrames = transport.sent.drop(beforeSequence).map { it.asJsonObject() }
        assertTrue(sequenceFrames.any { it.getValue("btn_x").jsonPrimitive.content.toBoolean() })
        assertTrue(sequenceFrames.any { it.getValue("btn_a").jsonPrimitive.content.toBoolean() })
        assertTrue(sequenceFrames.any { it.getValue("btn_b").jsonPrimitive.content.toBoolean() })

        session.close()
    }

    @Test
    fun `stop request failure keeps session active`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)
        acquireLease(session, transport, testScheduler)
        session.stopInput(sendNeutral = false)

        val stopJob = detached { session.requestStop() }
        testScheduler.runCurrent()
        val requestId = transport.lastJson().getValue("request_id").jsonPrimitive.content
        assertEquals("request", transport.lastJson().getValue("status").jsonPrimitive.content)
        transport.emit(ServerEvent.StopEvent(StopAck(status = "failed", reason = "bad", request_id = requestId)))
        testScheduler.runCurrent()
        assertIs<StopFailedException>(assertFailsWith<Throwable> { stopJob.await() })
        assertEquals(SessionPhase.LEASED, session.state.value.phase)
        session.close()
    }

    @Test
    fun `stop and clear stop update phase`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)
        acquireLease(session, transport, testScheduler)

        val stopJob = async { session.requestStop() }
        testScheduler.runCurrent()
        val requestId = transport.lastJson().getValue("request_id").jsonPrimitive.content
        transport.emit(ServerEvent.StopEvent(StopAck(status = "stopped", request_id = requestId)))
        testScheduler.runCurrent()
        val ack = stopJob.await()
        assertEquals(SessionPhase.STOPPED, session.state.value.phase)
        assertEquals("stopped", ack.status)
        assertEquals(16, requestId.length)

        val clearJob = launch { session.clearStop() }
        testScheduler.runCurrent()
        assertEquals("clear", transport.lastJson().getValue("status").jsonPrimitive.content)
        transport.emit(ServerEvent.StopEvent(StopAck(status = "stopped", request_id = null)))
        testScheduler.runCurrent()
        clearJob.join()
        assertEquals(SessionPhase.IDLE, session.state.value.phase)
        session.close()
    }

    @Test
    fun `stop commands require connection`() = runTest {
        val session = newSession(testScheduler)
        assertIs<IllegalStateException>(failureOf(testScheduler) { session.requestStop() })
        assertIs<IllegalStateException>(failureOf(testScheduler) { session.clearStop() })
        session.close()
    }

    @Test
    fun `heartbeat failure marks session error`() = runTest {
        val transport = FakeTransport(failOnMessage = "heartbeat")
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)
        acquireLease(session, transport, testScheduler)

        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        assertEquals(SessionPhase.ERROR, session.state.value.phase)
        assertTrue(session.lastError.value.orEmpty().startsWith("heartbeat failed:"))

        transport.emit(ServerEvent.LeaseEvent(LeaseState("released")))
        testScheduler.runCurrent()
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        session.close()
    }

    @Test
    fun `default constructor and fresh session close`() = runTest {
        val session = RobotSession(RobotConnectionConfig("127.0.0.1"), "a".repeat(64))
        session.close()
        assertEquals(SessionPhase.DISCONNECTED, session.state.value.phase)
    }

    @Test
    fun `auth failure without reason and error event fallbacks`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        val job = detached { session.connect("token") }
        testScheduler.runCurrent()
        transport.emit(ServerEvent.AuthResultEvent(authResult(ok = false, reason = null)))
        testScheduler.runCurrent()
        val error = assertFailsWith<Throwable> { job.await() }
        assertIs<AuthException>(error)
        assertEquals("authentication failed", error.message)
        session.close()

        val errorTransport = FakeTransport()
        val errorSession = newSession(testScheduler, errorTransport)
        connectWithBearer(errorSession, errorTransport, testScheduler)
        errorTransport.emit(ServerEvent.ErrorServerEvent(ErrorEvent()))
        testScheduler.runCurrent()
        assertEquals("ERROR: ", errorSession.lastError.value)
        errorSession.close()
    }

    @Test
    fun `stop request fallbacks and matching clear response`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)
        acquireLease(session, transport, testScheduler)
        session.stopInput(sendNeutral = false)

        val failedJob = detached { session.requestStop() }
        testScheduler.runCurrent()
        val failedRequestId = transport.lastJson().getValue("request_id").jsonPrimitive.content
        transport.emit(ServerEvent.StopEvent(StopAck(status = "failed", request_id = failedRequestId)))
        testScheduler.runCurrent()
        val error = assertFailsWith<Throwable> { failedJob.await() }
        assertIs<StopFailedException>(error)
        assertEquals("stop failed", error.message)

        val successJob = detached { session.requestStop() }
        testScheduler.runCurrent()
        transport.emit(ServerEvent.StopEvent(StopAck(status = "stopped", request_id = null)))
        testScheduler.runCurrent()
        successJob.await()
        assertEquals(SessionPhase.STOPPED, session.state.value.phase)

        val clearJob = detached { session.clearStop() }
        testScheduler.runCurrent()
        val clearRequestId = transport.lastJson().getValue("request_id").jsonPrimitive.content
        transport.emit(ServerEvent.StopEvent(StopAck(status = "stopped", request_id = clearRequestId)))
        testScheduler.runCurrent()
        clearJob.await()
        assertEquals(SessionPhase.IDLE, session.state.value.phase)
        session.close()
    }

    @Test
    fun `concurrent waiters both resolve and null lease status is ignored`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)

        val first = detached { session.acquire() }
        testScheduler.runCurrent()
        val stopJob = detached { session.requestStop() }
        testScheduler.runCurrent()

        transport.emit(ServerEvent.LeaseEvent(LeaseState("acquired", 3000L, 500L)))
        testScheduler.runCurrent()
        first.await()
        assertEquals(SessionPhase.LEASED, session.state.value.phase)

        val requestId = transport.sent
            .map { it.asJsonObject() }
            .last { it.getValue("type").jsonPrimitive.content == "stop" }
            .getValue("request_id").jsonPrimitive.content
        transport.emit(ServerEvent.StopEvent(StopAck(status = "stopped", request_id = requestId)))
        testScheduler.runCurrent()
        stopJob.await()
        assertEquals(SessionPhase.STOPPED, session.state.value.phase)

        transport.emit(ServerEvent.LeaseEvent(LeaseState()))
        testScheduler.runCurrent()
        assertEquals(SessionPhase.STOPPED, session.state.value.phase)
        session.close()
    }

    @Test
    fun `released status is not accepted as an acquire grant`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)

        val job = detached { session.acquire() }
        testScheduler.runCurrent()
        transport.emit(ServerEvent.LeaseEvent(LeaseState("released")))
        testScheduler.runCurrent()

        assertIs<TimeoutCancellationException>(assertFailsWith<Throwable> { job.await() })
        assertTrue(session.state.value.phase != SessionPhase.LEASED)
        assertTrue(!session.state.value.leased)
        session.close()
    }

    @Test
    fun `lease ttl and input timeout drive the loops`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)

        val job = launch { session.acquire() }
        testScheduler.runCurrent()
        transport.emit(ServerEvent.LeaseEvent(LeaseState("acquired", ttl_ms = 600L, input_timeout_ms = 200L)))
        testScheduler.runCurrent()
        job.join()

        assertEquals(600L, session.state.value.leaseTtlMs)
        assertEquals(200L, session.state.value.inputTimeoutMs)

        val before = transport.types().count { it == "heartbeat" }
        testScheduler.advanceTimeBy(200)
        testScheduler.runCurrent()
        assertEquals(before + 1, transport.types().count { it == "heartbeat" })
        session.close()
    }

    @Test
    fun `telemetry history keeps a bounded window per type`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)

        repeat(305) { index ->
            transport.emit(
                ServerEvent.TelemetryServerEvent(
                    TelemetryEvent("battery", JsonObject(mapOf("i" to JsonPrimitive(index))))
                )
            )
        }
        transport.emit(
            ServerEvent.TelemetryServerEvent(TelemetryEvent("imu", JsonObject(mapOf("q" to JsonPrimitive(1)))))
        )
        testScheduler.runCurrent()

        assertEquals(300, session.telemetryHistory.value.count { it.type == "battery" })
        assertEquals(1, session.telemetryHistory.value.count { it.type == "imu" })
        assertEquals(301, session.telemetryHistory.value.size)
        session.close()
    }

    @Test
    fun `move writes the right stick and clears the joystick axes`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)

        session.updateInput(ControlInput(leftStickX = 0.5f, leftStickY = -0.5f))
        session.move(Direction.FORWARD)
        testScheduler.runCurrent()
        assertTrue(transport.types().none { it == "control" })

        acquireLease(session, transport, testScheduler)
        session.updateInput(ControlInput(leftStickX = 0.5f, leftStickY = -0.5f))
        testScheduler.runCurrent()
        session.move(Direction.FORWARD)
        testScheduler.advanceTimeBy(60)
        testScheduler.runCurrent()

        val forward = lastControlFrame(transport)
        assertEquals(0.0, forward.getValue("left_stick_x").jsonPrimitive.content.toDouble(), 0.001)
        assertEquals(0.0, forward.getValue("left_stick_y").jsonPrimitive.content.toDouble(), 0.001)
        assertEquals(-1.0, forward.getValue("right_stick_y").jsonPrimitive.content.toDouble(), 0.001)

        session.move(Direction.RIGHT, speed = 0.5f)
        testScheduler.advanceTimeBy(60)
        testScheduler.runCurrent()
        val right = lastControlFrame(transport)
        assertEquals(0.5, right.getValue("right_stick_x").jsonPrimitive.content.toDouble(), 0.001)
        assertEquals(0.0, right.getValue("right_stick_y").jsonPrimitive.content.toDouble(), 0.001)

        session.move(Direction.STOP)
        testScheduler.advanceTimeBy(60)
        testScheduler.runCurrent()
        val stopped = lastControlFrame(transport)
        assertEquals(0.0, stopped.getValue("right_stick_x").jsonPrimitive.content.toDouble(), 0.001)
        assertEquals(0.0, stopped.getValue("right_stick_y").jsonPrimitive.content.toDouble(), 0.001)
        session.close()
    }

    @Test
    fun `press button keeps an already held button pressed`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)
        acquireLease(session, transport, testScheduler)

        session.updateInput(ControlInput(buttons = setOf(GameButton.A)))
        testScheduler.runCurrent()
        val before = transport.sent.size
        session.pressButton(GameButton.A, holdMs = 0)

        val pressed = transport.sent[before].asJsonObject()
        val restored = transport.sent[before + 1].asJsonObject()
        assertEquals(true, pressed.getValue("btn_a").jsonPrimitive.content.toBoolean())
        assertEquals(true, restored.getValue("btn_a").jsonPrimitive.content.toBoolean())

        testScheduler.advanceTimeBy(60)
        testScheduler.runCurrent()
        assertEquals(true, lastControlFrame(transport).getValue("btn_a").jsonPrimitive.content.toBoolean())
        session.close()
    }

    @Test
    fun `default stop and press button arguments`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)
        session.setLeasedForTest(true)

        session.stopInput()
        val before = transport.sent.size
        session.pressButton(GameButton.X)
        assertEquals(before + 2, transport.sent.size)
        assertEquals(true, transport.sent[before].asJsonObject().getValue("btn_x").jsonPrimitive.content.toBoolean())
        assertEquals(false, transport.sent[before + 1].asJsonObject().getValue("btn_x").jsonPrimitive.content.toBoolean())
        session.close()
    }

    @Test
    fun `heartbeat loop skips when lease is lost and reuses active job`() = runTest {
        val activeTransport = FakeTransport()
        val activeSession = newSession(testScheduler, activeTransport)
        connectWithBearer(activeSession, activeTransport, testScheduler)
        val activeJob = Job()
        activeSession.setHeartbeatJobForTest(activeJob)
        acquireLease(activeSession, activeTransport, testScheduler)
        assertTrue(activeJob.isActive)
        activeJob.cancel()
        activeSession.close()

        val loopTransport = FakeTransport()
        val loopSession = newSession(testScheduler, loopTransport)
        connectWithBearer(loopSession, loopTransport, testScheduler)
        acquireLease(loopSession, loopTransport, testScheduler)
        loopSession.setLeasedForTest(false)
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        loopSession.close()
    }

    @Test
    fun `leased loops emit control frames and heartbeats`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)
        acquireLease(session, transport, testScheduler)
        val baseline = transport.sent.size

        testScheduler.advanceTimeBy(60)
        testScheduler.runCurrent()
        assertTrue(transport.sent.size > baseline)
        assertEquals("control", transport.types().last())

        session.updateInput(ControlInput(leftStickX = 0.5f))
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        assertTrue(transport.types().contains("heartbeat"))
        session.close()
    }

    @Test
    fun `unclaimed events are parked and reused`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)

        transport.emit(ServerEvent.StopEvent(StopAck(status = "stopped")))
        testScheduler.runCurrent()
        assertEquals(SessionPhase.STOPPED, session.state.value.phase)

        val ack = session.requestStop()
        assertEquals("stopped", ack.status)
        session.close()
    }

    @Test
    fun `inbound closure without message reports fallback`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)

        transport.fail(IOException())
        testScheduler.runCurrent()
        assertEquals(SessionPhase.ERROR, session.state.value.phase)
        assertEquals("connection closed", session.lastError.value)
        session.close()
    }

    @Test
    fun `error phase rejects further commands`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)
        transport.emit(ServerEvent.ErrorServerEvent(ErrorEvent("E", "m")))
        testScheduler.runCurrent()

        val error = assertFailsWith<Throwable> { session.acquire() }
        assertIs<IllegalStateException>(error)
        assertTrue(error.message.orEmpty().contains("ERROR"))
        session.close()
    }

    @Test
    fun `stop input ignores send failures while leased`() = runTest {
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connectWithBearer(session, transport, testScheduler)
        acquireLease(session, transport, testScheduler)
        transport.failOnMessage = "control"

        session.stopInput(sendNeutral = true)
        assertEquals(SessionPhase.LEASED, session.state.value.phase)
        session.close()
    }
}
