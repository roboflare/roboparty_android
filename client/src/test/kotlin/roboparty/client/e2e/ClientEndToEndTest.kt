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
import roboparty.protocol.ControlInput
import roboparty.protocol.GameButton
import roboparty.protocol.LeaseBusyException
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

                val payload = PairingUriParser.parse(robot.pairingUri(robot.signedPairingPayload()))
                assertEquals("E2E123", payload.code)

                val repository = PairingRepository(config, robot.pinHex)
                val identity = repository.fetchIdentity()
                assertEquals(
                    TlsPinTrust.normalise("sha256:${robot.pinHex}"),
                    TlsPinTrust.normalise(identity.tlsSpkiSha256!!),
                )
                assertEquals(2, identity.protocolVersionInt)
                assertTrue(repository.verifyPairingSignature(payload, identity))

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

                    // Another operator owns the robot now: the client must report CONTROL_BUSY
                    // instead of reusing the previous release receipt as an acquire grant.
                    robot.leaseStatus = "busy"
                    val busy = runCatching { session.acquire() }.exceptionOrNull()
                    assertIs<LeaseBusyException>(busy)
                    assertEquals(SessionPhase.LEASE_PENDING, session.state.value.phase)

                    robot.leaseStatus = "acquired"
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
                val payload = PairingUriParser.parse(robot.pairingUri(robot.signedPairingPayload()))
                val repository = PairingRepository(config, robot.pinHex)
                val identity = repository.fetchIdentity()

                assertTrue(repository.verifyPairingSignature(payload, identity))
                assertTrue(!repository.verifyPairingSignature(payload.copy(signature = null), identity))
                assertTrue(
                    !repository.verifyPairingSignature(payload.copy(deviceSpkiSha256 = "00".repeat(32)), identity),
                )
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
