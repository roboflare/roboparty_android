package roboparty.client

import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.TestCoroutineScheduler
import roboparty.protocol.AuthException
import roboparty.protocol.ConnInfo
import roboparty.protocol.ControlInput
import roboparty.protocol.GameButton
import roboparty.protocol.LeaseState
import roboparty.protocol.PolicyStatus
import roboparty.protocol.ProtocolException
import roboparty.protocol.ProtoButton
import roboparty.protocol.ResetStatus
import roboparty.protocol.ServerEvent
import roboparty.protocol.TransportException
import roboparty.protocol.TransportKind
import roboparty.v1.Envelope
import roboparty.v1.PolicyCommand
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RobotSessionProtoTest {
    private class FakeTransport : RobotTransport {
        override val incoming = Channel<ServerEvent>(Channel.UNLIMITED)
        val sentText = mutableListOf<String>()
        val sentBinary = mutableListOf<ByteArray>()
        val connectedTokens = mutableListOf<String?>()

        override suspend fun connect(bearerToken: String?) {
            connectedTokens += bearerToken
        }

        override suspend fun send(text: String) {
            sentText += text
        }

        override suspend fun sendBinary(bytes: ByteArray) {
            sentBinary += bytes
        }

        override suspend fun close(code: Int, reason: String) {
            incoming.close()
        }

        fun emit(event: ServerEvent) {
            incoming.trySend(event)
        }
    }

    private fun fakeAppKey(): AppKeyProvider = object : AppKeyProvider {
        override val appKeyId = "app-key-id"
        override val publicKeyDerBase64 = "der"
        override fun sign(message: String) = "signature"
    }

    private fun newSession(
        scheduler: TestCoroutineScheduler,
        transport: FakeTransport,
        transportKind: TransportKind = TransportKind.PROTO,
        appKey: AppKeyProvider? = fakeAppKey(),
    ) = RobotSession(
        config = RobotConnectionConfig("robot.local", 9000, transport = transportKind),
        tlsPin = "a".repeat(64),
        appKey = appKey,
        transportFactory = { _, _ -> transport },
        dispatcher = StandardTestDispatcher(scheduler),
    )

    private fun conn(version: Int = 2) = ServerEvent.ConnEvent(
        ConnInfo(connected = true, hardwareOk = true, protocolVersion = version, features = listOf("policy-ready-v2")),
    )

    private suspend fun connect(
        scheduler: TestCoroutineScheduler,
        session: RobotSession,
        transport: FakeTransport,
        version: Int = 2,
    ) = coroutineScope {
        val job = async { session.connect("bearer-token") }
        yield()
        scheduler.runCurrent()
        transport.emit(conn(version))
        scheduler.runCurrent()
        job.join()
    }

    private suspend fun lease(
        scheduler: TestCoroutineScheduler,
        session: RobotSession,
        transport: FakeTransport,
    ) = coroutineScope {
        val job = async { session.acquire() }
        yield()
        scheduler.runCurrent()
        transport.emit(ServerEvent.LeaseEvent(LeaseState("acquired", 3000L, 500L)))
        scheduler.runCurrent()
        job.join()
    }

    private fun decode(bytes: ByteArray): Envelope = Envelope.ADAPTER.decode(bytes)

    @Test
    fun `proto connect uses bearer auth and conn envelope`() = runBlocking {
        val testScheduler = TestCoroutineScheduler()
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connect(testScheduler, session, transport)

        assertEquals(listOf<String?>("bearer-token"), transport.connectedTokens)
        assertEquals("bearer-token", session.sessionToken)
        assertEquals(listOf("policy-ready-v2"), session.state.value.features)
        assertEquals(2, session.state.value.protocolVersion)
    }

    @Test
    fun `proto connect requires a bearer token`() = runBlocking {
        val testScheduler = TestCoroutineScheduler()
        val session = newSession(testScheduler, FakeTransport())
        assertFailsWith<AuthException> { session.connect(null) }
        Unit
    }

    @Test
    fun `proto connect rejects protocol version one`() = runBlocking {
        val testScheduler = TestCoroutineScheduler()
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        val job = async { assertFailsWith<ProtocolException> { session.connect("bearer-token") } }
        yield()
        testScheduler.runCurrent()
        transport.emit(conn(version = 1))
        testScheduler.runCurrent()
        assertIs<ProtocolException>(job.await())
        Unit
    }

    @Test
    fun `policy start acquires a lease then sends action start`() = runBlocking {
        val testScheduler = TestCoroutineScheduler()
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connect(testScheduler, session, transport)

        val job = async { session.policyStart("walk") }
        yield()
        testScheduler.runCurrent()
        transport.emit(ServerEvent.LeaseEvent(LeaseState("acquired", 3000L, 500L)))
        testScheduler.runCurrent()
        yield()
        val started = transport.sentBinary.map(::decode).first { it.policy_command != null }.policy_command!!
        assertEquals(PolicyCommand.Action.ACTION_START, started.action)
        transport.emit(ServerEvent.PolicyEvent(PolicyStatus("walk", "STATE_RUNNING", 1, 0, "ok", true, 2L)))
        testScheduler.runCurrent()
        yield()
        job.await()

        assertTrue(transport.sentText.any { it.contains("lease.acquire") })
    }

    @Test
    fun `policy failures surface a typed exception and blank message fallback`() = runBlocking {
        val testScheduler = TestCoroutineScheduler()
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connect(testScheduler, session, transport)
        lease(testScheduler, session, transport)

        val start = async { assertFailsWith<TransportException> { session.policyStart("walk") } }
        yield()
        testScheduler.runCurrent()
        transport.emit(ServerEvent.PolicyEvent(PolicyStatus("walk", "STATE_FAIL", 0, 1, "", false, 2L)))
        testScheduler.runCurrent()
        yield()
        start.await()
        assertEquals("policy failed", session.lastError.value)

        val stop = async { assertFailsWith<TransportException> { session.policyStop("walk") } }
        yield()
        testScheduler.runCurrent()
        val stopped = transport.sentBinary.map(::decode).filter { it.policy_command?.action == PolicyCommand.Action.ACTION_STOP }
        assertEquals(1, stopped.size)
        transport.emit(ServerEvent.PolicyEvent(PolicyStatus("walk", "STATE_FAIL", 0, 1, "cannot stop", false, 3L)))
        testScheduler.runCurrent()
        yield()
        assertEquals("cannot stop", stop.await().message)

    }

    @Test
    fun `policy stop does not acquire a lease`() = runBlocking {
        val testScheduler = TestCoroutineScheduler()
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connect(testScheduler, session, transport)

        val job = async { session.policyStop("walk") }
        yield()
        testScheduler.runCurrent()
        transport.emit(ServerEvent.PolicyEvent(PolicyStatus("walk", "STATE_STOPPED", 0, 0, "", false, 4L)))
        testScheduler.runCurrent()
        yield()
        job.await()

        assertTrue(transport.sentText.isEmpty())
    }

    @Test
    fun `reset requires admin and decodes the response status`() = runBlocking {
        val testScheduler = TestCoroutineScheduler()
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connect(testScheduler, session, transport)

        val ok = async { session.reset("service-token") }
        yield()
        testScheduler.runCurrent()
        transport.emit(ServerEvent.LeaseEvent(LeaseState("acquired", 3000L, 500L)))
        testScheduler.runCurrent()
        yield()
        assertEquals("service-token", transport.sentBinary.map(::decode).first { it.reset != null }.reset!!.token)
        transport.emit(ServerEvent.ResetEvent(ResetStatus(true)))
        testScheduler.runCurrent()
        yield()
        ok.await()

        val denied = async { assertFailsWith<AuthException> { session.reset(null) } }
        yield()
        testScheduler.runCurrent()
        transport.emit(ServerEvent.ResetEvent(ResetStatus(false)))
        testScheduler.runCurrent()
        yield()
        assertEquals("FORBIDDEN", denied.await().code)
        assertEquals("reset rejected", session.lastError.value)

    }

    @Test
    fun `skill action is fire and forget`() = runBlocking {
        val testScheduler = TestCoroutineScheduler()
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport)
        connect(testScheduler, session, transport)
        lease(testScheduler, session, transport)

        session.skillAction("wave", "req-1")
        testScheduler.runCurrent()
        val skillEnvelope = transport.sentBinary.map(::decode).first { it.skill_action != null }
        val skill = skillEnvelope.skill_action!!
        assertEquals("wave", skill.action_id)
        assertEquals("req-1", skill.request_id)
        assertEquals("app-key-id", skillEnvelope.header_!!.device_id)
    }

    @Test
    fun `proto commands are rejected on json sessions`() = runBlocking {
        val testScheduler = TestCoroutineScheduler()
        val session = newSession(testScheduler, FakeTransport(), transportKind = TransportKind.JSON)
        assertFailsWith<UnsupportedOperationException> { session.policyStart("walk") }
        assertFailsWith<UnsupportedOperationException> { session.policyStop("walk") }
        assertFailsWith<UnsupportedOperationException> { session.reset(null) }
        assertFailsWith<UnsupportedOperationException> { session.skillAction("wave", "req") }
        Unit
    }

    @Test
    fun `control frames use proto buttons and host as fallback device id`() = runBlocking {
        val testScheduler = TestCoroutineScheduler()
        val transport = FakeTransport()
        val session = newSession(testScheduler, transport, appKey = null)
        connect(testScheduler, session, transport)
        lease(testScheduler, session, transport)

        session.updateInput(
            ControlInput(buttons = setOf(GameButton.A), protoButtons = setOf(ProtoButton.LS)),
        )
        testScheduler.runCurrent()
        val envelope = decode(transport.sentBinary.last())
        assertEquals("robot.local", envelope.header_!!.device_id)
        assertEquals(true, envelope.control!!.buttons.any { it.id == 12 && it.state.name == "BUTTON_STATE_DOWN" })
    }
}
