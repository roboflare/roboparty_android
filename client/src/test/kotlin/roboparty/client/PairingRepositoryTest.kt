package roboparty.client

import kotlinx.coroutines.runBlocking
import roboparty.client.e2e.MockRobotServer
import java.security.KeyPairGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * JVM coverage of the pairing HTTP surface: the pinned `/identity` fetch, `/pair/register`
 * error decoding and the Ed25519 signature checks. Uses the in-process TLS mock server.
 */
class PairingRepositoryTest {

    private fun newAppKey(): FakeAppKeyProvider {
        val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        return FakeAppKeyProvider(keyPair)
    }

    @Test
    fun `fetches identity and registers over pinned TLS`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            val repository = PairingRepository(RobotConnectionConfig("localhost", robot.port), robot.pinHex)
            val payload = robot.signedPairingPayload()

            val identity = repository.fetchIdentity()
            assertEquals(robot.pinHex, identity.tlsSpkiSha256)
            assertEquals(2, identity.protocolVersionInt)
            assertTrue(repository.verifyPairingSignature(payload, identity, robot.signedJsonFor(payload)))

            val result = repository.register(payload, appKey)
            assertTrue(result.ok)
            assertEquals("app-key-e2e", result.appKeyId)
            assertEquals(listOf("stale-key"), result.replaced)
            assertTrue(robot.registerBodies.single().contains(appKey.publicKeyDerBase64))
            assertTrue(robot.registerBodies.single().contains("\"deviceName\":\"RoboParty Android\""))
        }
    }

    @Test
    fun `identity failure reports the HTTP status`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            robot.identityStatus = 500
            val repository = PairingRepository(RobotConnectionConfig("localhost", robot.port), robot.pinHex)

            val error = assertFailsWith<IllegalStateException> { repository.fetchIdentity() }

            assertTrue(error.message.orEmpty().contains("HTTP 500"))
        }
    }

    @Test
    fun `register decodes every error shape`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            val repository = PairingRepository(RobotConnectionConfig("localhost", robot.port), robot.pinHex)
            val payload = robot.signedPairingPayload()
            robot.registerStatus = 400

            robot.registerBody = """{"error":{"code":"CODE_EXPIRED"}}"""
            assertFailureMessage(repository, payload, appKey, "CODE_EXPIRED")

            robot.registerBody = """{"error":{"message":"bad code"}}"""
            assertFailureMessage(repository, payload, appKey, "bad code")

            robot.registerBody = """{"error":"boom"}"""
            assertFailureMessage(repository, payload, appKey, "boom")

            robot.registerBody = "not-json"
            assertFailureMessage(repository, payload, appKey, "HTTP 400")
        }
    }

    @Test
    fun `register rejects non-json success and reports missing fields`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            val repository = PairingRepository(RobotConnectionConfig("localhost", robot.port), robot.pinHex)
            val payload = robot.signedPairingPayload()

            robot.registerBody = "not-json"
            val error = assertFailsWith<IllegalArgumentException> { repository.register(payload, appKey) }
            assertTrue(error.message.orEmpty().contains("not JSON"))

            robot.registerBody = """{"ok":false}"""
            val rejected = repository.register(payload, appKey)
            assertFalse(rejected.ok)
            assertNull(rejected.appKeyId)
            assertTrue(rejected.replaced.isEmpty())
        }
    }

    @Test
    fun `signature verification rejects malformed material`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            val repository = PairingRepository(RobotConnectionConfig("localhost", robot.port), robot.pinHex)
            val identity = repository.fetchIdentity()
            val payload = robot.signedPairingPayload()
            val signedJson = robot.signedJsonFor(payload)
            assertTrue(repository.verifyPairingSignature(payload, identity, signedJson))

            assertFalse(repository.verifyPairingSignature(payload.copy(signature = null), identity, signedJson))
            assertFalse(repository.verifyPairingSignature(payload, identity.copy(devicePublicKey = null), signedJson))
            assertFalse(
                repository.verifyPairingSignature(
                    payload,
                    identity.copy(devicePublicKey = "!!!not-base64"),
                    signedJson,
                )
            )
            // Different pin length and equal length with different bytes.
            assertFalse(repository.verifyPairingSignature(payload.copy(deviceSpkiSha256 = "00"), identity, signedJson))
            assertFalse(
                repository.verifyPairingSignature(
                    payload.copy(deviceSpkiSha256 = "0".repeat(64)),
                    identity,
                    signedJson,
                )
            )
            // Matching pin but a signature that is not valid Ed25519 material.
            assertFalse(repository.verifyPairingSignature(payload.copy(signature = "AAAA"), identity, signedJson))
        }
    }

    @Test
    fun `signature verification rejects a reformatted expiresAt`() = runBlocking {
        val appKey = newAppKey()
        MockRobotServer(appKey).use { robot ->
            val repository = PairingRepository(RobotConnectionConfig("localhost", robot.port), robot.pinHex)
            val identity = repository.fetchIdentity()
            val payload = robot.signedPairingPayload()
            val signedJson = robot.signedJsonFor(payload)
            assertTrue(repository.verifyPairingSignature(payload, identity, signedJson))

            // rp_server signs the float literal, so re-encoding the payload as whole seconds
            // (what a typed rebuild does) must not verify.
            val literal = java.math.BigDecimal(payload.expiresAt.toString()).toPlainString()
            val truncated = signedJson.replace("\"expiresAt\":$literal", "\"expiresAt\":${payload.expiresAt.toLong()}")
            assertTrue(truncated != signedJson)
            assertFalse(repository.verifyPairingSignature(payload, identity, truncated))
        }
    }

    private suspend fun assertFailureMessage(
        repository: PairingRepository,
        payload: roboparty.protocol.PairingPayload,
        appKey: AppKeyProvider,
        expected: String,
    ) {
        val error = assertFailsWith<IllegalStateException> { repository.register(payload, appKey) }
        assertTrue(
            error.message.orEmpty().contains(expected),
            "expected message containing $expected, saw ${error.message}",
        )
    }
}
