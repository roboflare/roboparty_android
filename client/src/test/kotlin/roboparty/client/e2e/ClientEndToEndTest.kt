package roboparty.client.e2e

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Tag
import roboparty.client.FakeAppKeyProvider
import roboparty.client.PairingRepository
import roboparty.client.PairingUriParser
import roboparty.client.RobotConnectionConfig
import roboparty.client.RobotSession
import roboparty.client.SessionPhase
import roboparty.client.TlsPinTrust
import roboparty.protocol.AuthException
import roboparty.protocol.ControlInput
import roboparty.protocol.Direction
import roboparty.protocol.GameButton
import roboparty.protocol.LeaseBusyException
import roboparty.protocol.ProtocolException
import roboparty.protocol.ProtoButton
import roboparty.protocol.StopFailedException
import roboparty.protocol.StoppedException
import roboparty.protocol.TransportException
import roboparty.protocol.TransportKind
import java.io.IOException
import java.security.KeyPairGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * End-to-end coverage of the Android client against a real TLS/WebSocket server:
 * pairing URI -> HTTPS identity -> signed registration -> challenge auth -> lease ->
 * control frames -> telemetry -> stop.
 */
@Tag("e2e")
class ClientEndToEndTest {

    @Test
    fun `pairs and drives a robot over TLS and WebSocket`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                val config = RobotConnectionConfig(host = "localhost", port = robot.port)

                val parsed = PairingUriParser.parse(robot.pairingUri(robot.signedPairingPayload()))
                val payload = parsed.payload
                assertEquals("E2E123", payload.code)

                val repository = PairingRepository(config, robot.pinHex)
                val identity = repository.fetchIdentity()
                assertEquals(
                    TlsPinTrust.normalise("sha256:${robot.pinHex}"),
                    TlsPinTrust.normalise(identity.tlsSpkiSha256!!),
                )
                assertEquals(2, identity.protocolVersionInt)
                assertEquals(robot.signedJsonFor(payload), parsed.signedJson)
                assertTrue(repository.verifyPairingSignature(payload, identity, parsed.signedJson))

                val registration = repository.register(payload, appKey)
                assertTrue(registration.ok)
                assertEquals("app-key-e2e", registration.appKeyId)
                assertEquals(listOf("stale-key"), registration.replaced)
                assertTrue(robot.registerBodies.single().contains(appKey.publicKeyDerBase64))

                val session = RobotSession(config, robot.pinHex, appKey)
                try {
                    session.connect()
                    assertEquals(SessionPhase.IDLE, session.state.value.phase)
                    assertEquals(2, session.state.value.protocolVersion)
                    assertTrue(session.state.value.features.contains("stop-receipt-v2"))
                    assertTrue(session.state.value.features.contains("policy-ready-v2"))
                    assertEquals("e2e-session-token", session.sessionToken)

                    awaitTrue { session.telemetry.value.battery != null }
                    assertEquals(
                        0.82,
                        session.telemetry.value.battery!!["soc"]!!.jsonPrimitive.content.toDouble(),
                        0.001,
                    )
                    awaitTrue { session.telemetry.value.imu != null }

                    session.acquire()
                    assertEquals(SessionPhase.LEASED, session.state.value.phase)

                    session.updateInput(ControlInput(leftStickX = 0.5f, buttons = setOf(GameButton.A)))
                    val control = robot.awaitFrame { frame ->
                        frame.typeOrNull() == "control" &&
                            frame["left_stick_x"]?.jsonPrimitive?.content?.toDouble() == 0.5
                    }
                    assertEquals("true", control["btn_a"]!!.jsonPrimitive.content)

                    robot.awaitFrame("heartbeat", timeoutMs = 3_000)

                    session.release()
                    assertEquals(SessionPhase.IDLE, session.state.value.phase)
                    robot.awaitFrame { it.typeOrNull() == "lease.release" }
                    val neutral = robot.frames("control").last()
                    assertEquals(0.0, neutral["left_stick_x"]!!.jsonPrimitive.content.toDouble(), 0.001)

                    // Another operator owns the robot now: rp_server answers with an
                    // error{CONTROL_BUSY} frame, which must not brick the session.
                    robot.leaseErrorCode = "CONTROL_BUSY"
                    val busy = runCatching { session.acquire() }.exceptionOrNull()
                    assertIs<LeaseBusyException>(busy)
                    assertEquals(SessionPhase.IDLE, session.state.value.phase)
                    assertTrue(session.lastError.value.orEmpty().startsWith("CONTROL_BUSY"))

                    robot.leaseErrorCode = null
                    session.acquire()
                    assertEquals(SessionPhase.LEASED, session.state.value.phase)
                    val ack = session.requestStop()
                    assertEquals("stopped", ack.status)
                    assertEquals(SessionPhase.STOPPED, session.state.value.phase)
                    assertTrue(robot.frames("stop").any { it["status"]?.jsonPrimitive?.content == "request" })
                } finally {
                    session.close()
                }
                assertEquals(SessionPhase.DISCONNECTED, session.state.value.phase)
            }
        }
    }

    @Test
    fun `release receipt is never reused as an acquire grant`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                val config = RobotConnectionConfig(host = "localhost", port = robot.port)
                val session = RobotSession(config, robot.pinHex, appKey)
                try {
                    session.connect()
                    session.acquire()
                    assertEquals(SessionPhase.LEASED, session.state.value.phase)

                    // `released` answers a release, never an acquire. Keeping the server on
                    // that status must leave the client unleased instead of granting control.
                    robot.leaseStatus = "released"
                    session.release()
                    val error = runCatching { session.acquire() }.exceptionOrNull()
                    assertNotNull(error, "acquire must not succeed on a released receipt")
                    assertTrue(session.state.value.phase != SessionPhase.LEASED)
                } finally {
                    session.close()
                }
            }
        }
    }

    @Test
    fun `bearer token connect skips the challenge handshake`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                val config = RobotConnectionConfig(host = "localhost", port = robot.port)
                val session = RobotSession(config, robot.pinHex, appKey)
                try {
                    session.connect("e2e-service-token")
                    assertEquals(SessionPhase.IDLE, session.state.value.phase)
                    assertEquals("e2e-session-token", session.sessionToken)
                    assertTrue(robot.frames("auth_request").isEmpty())
                    assertTrue(
                        robot.wsRequests.any { it.getHeader("Authorization") == "Bearer e2e-service-token" },
                    )
                } finally {
                    session.close()
                }
            }
        }
    }

    @Test
    fun `rejects a server whose certificate does not match the pin`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                val config = RobotConnectionConfig(host = "localhost", port = robot.port)
                val repository = PairingRepository(config, "00".repeat(32))

                val error = assertFailsWith<Throwable> { repository.fetchIdentity() }
                val messages = generateSequence(error) { it.cause }
                    .mapNotNull { it.message }
                    .toList()
                assertTrue(
                    messages.any { it.contains("pin", ignoreCase = true) },
                    "expected a pin failure, saw: $messages",
                )
            }
        }
    }

    @Test
    fun `rejects a pairing payload signed for another robot`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                val config = RobotConnectionConfig(host = "localhost", port = robot.port)
                val parsed = PairingUriParser.parse(robot.pairingUri(robot.signedPairingPayload()))
                val payload = parsed.payload
                val repository = PairingRepository(config, robot.pinHex)
                val identity = repository.fetchIdentity()

                assertTrue(repository.verifyPairingSignature(payload, identity, parsed.signedJson))
                assertTrue(
                    !repository.verifyPairingSignature(payload.copy(signature = null), identity, parsed.signedJson),
                )
                assertTrue(
                    !repository.verifyPairingSignature(
                        payload.copy(deviceSpkiSha256 = "00".repeat(32)),
                        identity,
                        parsed.signedJson,
                    ),
                )
            }
        }
    }

    @Test
    fun `stop latch must be cleared before control is re-acquired`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                val session = RobotSession(
                    RobotConnectionConfig("localhost", robot.port),
                    robot.pinHex,
                    appKey,
                )
                try {
                    session.connect()
                    session.acquire()
                    assertEquals(SessionPhase.LEASED, session.state.value.phase)

                    session.requestStop()
                    assertEquals(SessionPhase.STOPPED, session.state.value.phase)

                    robot.leaseStatus = "stopped"
                    val stopped = assertFailsWith<StoppedException> { session.acquire() }
                    assertTrue(stopped.message.orEmpty().contains("stop latch"))

                    session.clearStop()
                    assertEquals(SessionPhase.IDLE, session.state.value.phase)
                    assertTrue(robot.frames("stop").any { it["status"]?.jsonPrimitive?.content == "clear" })

                    robot.leaseStatus = "acquired"
                    session.acquire()
                    assertEquals(SessionPhase.LEASED, session.state.value.phase)
                } finally {
                    session.close()
                }
            }
        }
    }

    @Test
    fun `telemetry history and direction frames reach the wire`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                val session = RobotSession(
                    RobotConnectionConfig("localhost", robot.port),
                    robot.pinHex,
                    appKey,
                )
                try {
                    session.connect()
                    session.acquire()

                    robot.pushBatteryFrames(3)
                    // One frame is pushed on auth, three more here.
                    awaitTrue {
                        session.telemetryHistory.value.count { it.type == "battery" } >= 4
                    }
                    val receivedAt = session.telemetryHistory.value
                        .filter { it.type == "battery" }
                        .map { it.receivedAtMs }
                    assertEquals(receivedAt.sorted(), receivedAt, "history must stay ordered")

                    session.move(Direction.FORWARD, speed = 0.5f)
                    val control = robot.awaitFrame { frame ->
                        frame.typeOrNull() == "control" &&
                            frame["right_stick_y"]?.jsonPrimitive?.content?.toDouble() == -0.5
                    }
                    assertEquals(0.0, control["left_stick_x"]!!.jsonPrimitive.content.toDouble(), 0.001)
                    assertEquals(0.0, control["left_stick_y"]!!.jsonPrimitive.content.toDouble(), 0.001)
                } finally {
                    session.close()
                }
            }
        }
    }

    @Test
    fun `a dropped socket moves the session to error`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                val session = RobotSession(
                    RobotConnectionConfig("localhost", robot.port),
                    robot.pinHex,
                    appKey,
                )
                try {
                    session.connect()
                    session.acquire()

                    robot.dropSockets()

                    awaitTrue { session.state.value.phase == SessionPhase.ERROR }
                    assertTrue(!session.state.value.leased)
                    assertTrue(session.lastError.value != null, "a dropped socket must surface an error")
                } finally {
                    session.close()
                }
            }
        }
    }

    @Test
    fun `challenge auth is rejected for an unregistered app key`() = runBlocking {
        val serverKey = newAppKey()
        MockRobotServer(serverKey).use { robot ->
            withTimeout(30_000) {
                // The client signs the challenge with a key the robot never registered.
                val session = RobotSession(
                    RobotConnectionConfig("localhost", robot.port),
                    robot.pinHex,
                    newAppKey(),
                )
                try {
                    val error = assertFailsWith<AuthException> { session.connect() }
                    assertEquals("AUTH_FAILED", error.code)
                    assertTrue(robot.frames("control").isEmpty())
                } finally {
                    session.close()
                }
            }
        }
    }

    @Test
    fun `the server advertised ttl drives heartbeat and input loops`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                robot.leaseTtlMs = 600
                robot.inputTimeoutMs = 100
                val session = RobotSession(
                    RobotConnectionConfig("localhost", robot.port),
                    robot.pinHex,
                    appKey,
                )
                try {
                    session.connect()
                    session.acquire()
                    assertEquals(600L, session.state.value.leaseTtlMs)
                    assertEquals(100L, session.state.value.inputTimeoutMs)

                    awaitTrue { robot.frames("heartbeat").size >= 2 }
                    awaitTrue { robot.frames("control").size >= 3 }
                } finally {
                    session.close()
                }
            }
        }
    }

    @Test
    fun `drives proto ws policy reset skill and extra buttons`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                val config = RobotConnectionConfig(
                    host = "localhost",
                    port = robot.port,
                    transport = TransportKind.PROTO,
                )
                val session = RobotSession(config, robot.pinHex, appKey)
                try {
                    session.connect("e2e-service-token")
                    assertEquals(SessionPhase.IDLE, session.state.value.phase)
                    assertTrue(session.state.value.features.contains("policy-ready-v2"))
                    val request = robot.wsRequests.last()
                    assertEquals("Bearer e2e-service-token", request.getHeader("Authorization"))
                    assertEquals(
                        RobotConnectionConfig.PROTO_SUBPROTOCOL,
                        request.getHeader("Sec-WebSocket-Protocol"),
                    )

                    session.acquire()
                    session.policyStart("walk")
                    awaitTrue { robot.receivedBinary.any { it.policy_command?.name == "walk" } }
                    session.policyStop("walk")
                    awaitTrue { robot.receivedBinary.count { it.policy_command != null } == 2 }

                    session.reset("service-token")
                    awaitTrue { robot.receivedBinary.any { it.reset?.token == "service-token" } }

                    session.skillAction("wave", "req-e2e")
                    awaitTrue { robot.receivedBinary.any { it.skill_action?.action_id == "wave" } }

                    session.updateInput(
                        ControlInput(
                            buttons = setOf(GameButton.B),
                            protoButtons = setOf(
                                ProtoButton.LS,
                                ProtoButton.RS,
                                ProtoButton.START,
                                ProtoButton.SELECT,
                                ProtoButton.MODE,
                            ),
                        ),
                    )
                    awaitTrue {
                        robot.receivedBinary.any { envelope ->
                            val downNames = envelope.control?.buttons
                                ?.filter { it.state.name == "BUTTON_STATE_DOWN" }
                                ?.map { it.button.name }
                                .orEmpty()
                            setOf(
                                "BUTTON_LS",
                                "BUTTON_RS",
                                "BUTTON_START",
                                "BUTTON_SELECT",
                                "BUTTON_MODE",
                            ).all(downNames::contains)
                        }
                    }
                } finally {
                    session.close()
                }
            }
        }
    }

    @Test
    fun `expired pairing uri is rejected before any network call`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            val uri = robot.pairingUri(robot.signedPairingPayload(expiresInSeconds = -1))
            val error = assertFailsWith<IllegalArgumentException> { PairingUriParser.parse(uri) }
            assertTrue(error.message.orEmpty().contains("expired", ignoreCase = true))
        }
    }

    @Test
    fun `pairing endpoint failures surface over https`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                val config = RobotConnectionConfig("localhost", robot.port)
                val payload = robot.signedPairingPayload()

                robot.identityStatus = 500
                val identityError = assertFailsWith<IllegalStateException> {
                    PairingRepository(config, robot.pinHex).fetchIdentity()
                }
                assertTrue(identityError.message.orEmpty().contains("HTTP 500"))

                robot.identityStatus = 200
                robot.registerStatus = 400
                robot.registerBody = """{"error":{"code":"PAIR_DENIED"}}"""
                val registerError = assertFailsWith<IllegalStateException> {
                    PairingRepository(config, robot.pinHex).register(payload, appKey)
                }
                assertTrue(registerError.message.orEmpty().contains("PAIR_DENIED"))
            }
        }
    }

    @Test
    fun `json auth rejects an expired bearer and an old protocol version`(): Unit = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                robot.expectedBearerToken = "valid-token"
                val bearerSession = RobotSession(
                    RobotConnectionConfig("localhost", robot.port),
                    robot.pinHex,
                    appKey,
                )
                try {
                    val error = assertFailsWith<AuthException> { bearerSession.connect("expired-token") }
                    assertEquals("AUTH_FAILED", error.code)
                    assertTrue(error.message.orEmpty().contains("token expired"))
                } finally {
                    bearerSession.close()
                }

                robot.expectedBearerToken = null
                robot.authProtocolVersion = 1
                val oldVersionSession = RobotSession(
                    RobotConnectionConfig("localhost", robot.port),
                    robot.pinHex,
                    appKey,
                )
                try {
                    assertFailsWith<ProtocolException> { oldVersionSession.connect() }
                } finally {
                    oldVersionSession.close()
                }
            }
        }
    }

    @Test
    fun `stop failure keeps the lease and surfaces a typed error`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                robot.stopStatus = "failed"
                val session = RobotSession(
                    RobotConnectionConfig("localhost", robot.port),
                    robot.pinHex,
                    appKey,
                )
                try {
                    session.connect()
                    session.acquire()
                    val error = assertFailsWith<StopFailedException> { session.requestStop() }
                    assertTrue(error.message.orEmpty().contains("operator"))
                    assertEquals(SessionPhase.LEASED, session.state.value.phase)
                } finally {
                    session.close()
                }
            }
        }
    }

    @Test
    fun `proto handshake rejects a missing subprotocol echo and an old conn version`(): Unit = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                val config = RobotConnectionConfig(
                    "localhost",
                    robot.port,
                    transport = TransportKind.PROTO,
                )

                robot.echoProtoSubprotocol = false
                val noEchoSession = RobotSession(config, robot.pinHex, appKey)
                try {
                    val error = assertFailsWith<IOException> { noEchoSession.connect("service-token") }
                    assertTrue(error.message.orEmpty().contains("did not negotiate"))
                } finally {
                    noEchoSession.close()
                }

                robot.echoProtoSubprotocol = true
                robot.connProtocolVersion = 1
                val oldConnSession = RobotSession(config, robot.pinHex, appKey)
                try {
                    assertFailsWith<ProtocolException> { oldConnSession.connect("service-token") }
                } finally {
                    oldConnSession.close()
                }
            }
        }
    }

    @Test
    fun `proto policy and reset rejections keep the session usable`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            withTimeout(30_000) {
                robot.policyFailure = true
                robot.resetDeny = true
                val config = RobotConnectionConfig(
                    "localhost",
                    robot.port,
                    transport = TransportKind.PROTO,
                )
                val session = RobotSession(config, robot.pinHex, appKey)
                try {
                    session.connect("service-token")
                    session.acquire()

                    val policy = assertFailsWith<TransportException> { session.policyStart("walk") }
                    assertEquals("POLICY_FAILED", policy.code)
                    assertTrue(policy.message.orEmpty().contains("policy rejected"))

                    val reset = assertFailsWith<AuthException> { session.reset("service-token") }
                    assertEquals("FORBIDDEN", reset.code)
                    assertEquals(SessionPhase.LEASED, session.state.value.phase)
                } finally {
                    session.close()
                }
            }
        }
    }

    private fun newAppKey(): FakeAppKeyProvider {
        val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        return FakeAppKeyProvider(keyPair)
    }

    private suspend fun awaitTrue(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(10)
        }
        error("condition not met within ${timeoutMs}ms")
    }
}
