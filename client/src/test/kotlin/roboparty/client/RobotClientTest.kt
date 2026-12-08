package roboparty.client

import kotlinx.coroutines.runBlocking
import roboparty.client.e2e.MockRobotServer
import roboparty.protocol.AuthException
import roboparty.protocol.ProtocolException
import java.security.KeyPairGenerator
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * JVM coverage of the pairing/connection orchestration in [RobotClient]: pairing persistence,
 * TLS-pin and signature checks, the stale-token fallback to challenge auth, and the
 * "clear credentials" path. Runs against the in-process TLS mock rp_server.
 */
class RobotClientTest {

    private val servers = mutableListOf<MockRobotServer>()

    @AfterTest
    fun closeServers() {
        servers.forEach { it.close() }
        servers.clear()
    }

    private fun newAppKey(): FakeAppKeyProvider {
        val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        return FakeAppKeyProvider(keyPair)
    }

    private fun newServer(appKey: AppKeyProvider): MockRobotServer =
        MockRobotServer(appKey).also { servers += it }

    private fun newClient(
        appKey: AppKeyProvider,
        preferences: PairingStore = MemoryPairingStore(),
        tokens: TokenStore = MemoryTokenStore(),
    ) = RobotClient(preferences, tokens, appKey) { config, pin -> OkHttpWssTransport(config, pin) }

    private fun savedPairing(robot: MockRobotServer) = PairedRobot(
        host = "localhost",
        port = robot.port,
        serial = "SN-E2E-001",
        softwareSn = "SW-E2E-001",
        tlsSpkiSha256 = robot.pinHex,
        deviceSpkiSha256 = robot.devicePinHex,
        appKeyId = "app-key-e2e",
        replaced = emptyList(),
    )

    @Test
    fun `pair persists the pairing and clears the cached token`() = runBlocking {
        val appKey = newAppKey()
        val robot = newServer(appKey)
        val preferences = MemoryPairingStore()
        val tokens = MemoryTokenStore(token = "stale")
        val client = newClient(appKey, preferences, tokens)

        val paired = client.pair(robot.pairingUri(robot.signedPairingPayload()), "localhost", robot.port)

        assertEquals("localhost", paired.host)
        assertEquals(robot.port, paired.port)
        assertEquals("SN-E2E-001", paired.serial)
        assertEquals("SW-E2E-001", paired.softwareSn)
        assertEquals(robot.pinHex, paired.tlsSpkiSha256)
        assertEquals(robot.devicePinHex, paired.deviceSpkiSha256)
        assertEquals("app-key-e2e", paired.appKeyId)
        assertEquals(listOf("stale-key"), paired.replaced)
        assertEquals(paired, preferences.saved)
        assertNull(tokens.token)
        assertEquals(paired, client.pairedRobot())
    }

    @Test
    fun `pair falls back to the legacy spki field and the local app key id`() = runBlocking {
        val appKey = newAppKey()
        val robot = newServer(appKey)
        robot.identityBody = """
            {"serial":"SN-E2E-001","spkiSha256":"${robot.pinHex}",
             "devicePublicKey":"${robot.devicePublicKeyBase64}"}
        """.trimIndent()
        robot.registerBody = """{"ok":true}"""
        val client = newClient(appKey)

        val paired = client.pair(robot.pairingUri(robot.signedPairingPayload()), "localhost", robot.port)

        assertEquals(appKey.appKeyId, paired.appKeyId)
        assertTrue(paired.replaced.isEmpty())
    }

    @Test
    fun `pair rejects an identity whose pin differs from the pairing uri`() = runBlocking {
        val appKey = newAppKey()
        val robot = newServer(appKey)
        robot.identityBody = """{"serial":"SN-E2E-001","tlsSpkiSha256":"${"00".repeat(32)}"}"""
        val client = newClient(appKey)

        val error = assertFailsWith<ProtocolException> {
            client.pair(robot.pairingUri(robot.signedPairingPayload()), "localhost", robot.port)
        }

        assertTrue(error.message.orEmpty().contains("does not match"))
    }

    @Test
    fun `pair rejects an identity without any pin`() = runBlocking {
        val appKey = newAppKey()
        val robot = newServer(appKey)
        robot.identityBody = """{"serial":"SN-E2E-001"}"""
        val client = newClient(appKey)

        val error = assertFailsWith<ProtocolException> {
            client.pair(robot.pairingUri(robot.signedPairingPayload()), "localhost", robot.port)
        }

        assertTrue(error.message.orEmpty().contains("no tlsSpkiSha256"))
    }

    @Test
    fun `pair rejects a forged signature`() = runBlocking {
        val appKey = newAppKey()
        val robot = newServer(appKey)
        val forged = robot.signedPairingPayload().copy(signature = "AAAA")
        val client = newClient(appKey)

        val error = assertFailsWith<AuthException> {
            client.pair(robot.pairingUri(forged), "localhost", robot.port)
        }

        assertEquals("INVALID_PAIRING", error.code)
    }

    @Test
    fun `pair reports a declined registration`() = runBlocking {
        val appKey = newAppKey()
        val robot = newServer(appKey)
        robot.registerStatus = 200
        robot.registerBody = """{"ok":false}"""
        val client = newClient(appKey)

        val error = assertFailsWith<AuthException> {
            client.pair(robot.pairingUri(robot.signedPairingPayload()), "localhost", robot.port)
        }

        assertEquals("PAIR_FAILED", error.code)
    }

    @Test
    fun `connect requires a saved pairing`() = runBlocking {
        val appKey = newAppKey()
        val client = newClient(appKey)

        val error = assertFailsWith<AuthException> { client.connect() }

        assertEquals("NOT_PAIRED", error.code)
    }

    @Test
    fun `connect uses the service token and caches the session token`() = runBlocking {
        val appKey = newAppKey()
        val robot = newServer(appKey)
        val tokens = MemoryTokenStore()
        val client = newClient(appKey, MemoryPairingStore(savedPairing(robot)), tokens)

        val session = client.connect(serviceToken = "service-token")
        try {
            assertEquals(SessionPhase.IDLE, session.state.value.phase)
            assertEquals("e2e-session-token", tokens.token)
            assertTrue(robot.wsRequests.any { it.getHeader("Authorization") == "Bearer service-token" })
        } finally {
            session.close()
        }
    }

    @Test
    fun `connect falls back to challenge auth when the cached token is rejected`() = runBlocking {
        val appKey = newAppKey()
        val robot = newServer(appKey)
        robot.expectedBearerToken = "e2e-session-token"
        val tokens = MemoryTokenStore(token = "expired-token")
        val client = newClient(appKey, MemoryPairingStore(savedPairing(robot)), tokens)

        val session = client.connect()
        try {
            assertEquals(SessionPhase.IDLE, session.state.value.phase)
            assertTrue(robot.frames("auth_request").isNotEmpty(), "expected the challenge handshake")
            assertEquals("e2e-session-token", tokens.token)
        } finally {
            session.close()
        }
    }

    @Test
    fun `connect rethrows a protocol error and keeps the cached token`() = runBlocking {
        val appKey = newAppKey()
        val robot = newServer(appKey)
        robot.authProtocolVersion = 1
        val tokens = MemoryTokenStore(token = "cached-token")
        val client = newClient(appKey, MemoryPairingStore(savedPairing(robot)), tokens)

        val error = assertFailsWith<ProtocolException> { client.connect() }

        assertTrue(error.message.orEmpty().contains("protocol v2"))
        assertEquals("cached-token", tokens.token)
    }

    @Test
    fun `a missing protocol version is not retried`() = runBlocking {
        val appKey = newAppKey()
        val robot = newServer(appKey)
        robot.authProtocolVersion = null
        val client = newClient(appKey, MemoryPairingStore(savedPairing(robot)), MemoryTokenStore())

        val error = assertFailsWith<ProtocolException> { client.connect() }

        assertTrue(error.message.orEmpty().contains("protocol_version"))
    }

    @Test
    fun `a blank service token still performs challenge auth`() = runBlocking {
        val appKey = newAppKey()
        val robot = newServer(appKey)
        val client = newClient(appKey, MemoryPairingStore(savedPairing(robot)), MemoryTokenStore())

        val session = client.connect(serviceToken = "   ")
        try {
            assertTrue(robot.frames("auth_request").isNotEmpty())
            assertTrue(robot.wsRequests.none { it.getHeader("Authorization") != null })
        } finally {
            session.close()
        }
    }

    @Test
    fun `connect rethrows when challenge auth is rejected and no token is cached`() = runBlocking {
        val robot = newServer(newAppKey())
        // The client signs the challenge with a key the robot never registered.
        val client = newClient(newAppKey(), MemoryPairingStore(savedPairing(robot)), MemoryTokenStore())

        val error = assertFailsWith<AuthException> { client.connect() }

        assertEquals("AUTH_FAILED", error.code)
    }

    @Test
    fun `connect clears a stale token when the retry also fails`() = runBlocking {
        val robot = newServer(newAppKey())
        robot.expectedBearerToken = "e2e-session-token"
        val tokens = MemoryTokenStore(token = "expired-token")
        val client = newClient(newAppKey(), MemoryPairingStore(savedPairing(robot)), tokens)

        assertFailsWith<AuthException> { client.connect() }

        assertNull(tokens.token)
    }

    @Test
    fun `clear removes both the pairing and the token`() = runBlocking {
        val appKey = newAppKey()
        val robot = newServer(appKey)
        val preferences = MemoryPairingStore(savedPairing(robot))
        val tokens = MemoryTokenStore(token = "cached-token")
        val client = newClient(appKey, preferences, tokens)

        client.clear()

        assertNull(preferences.saved)
        assertNull(tokens.token)
        assertNull(client.pairedRobot())
    }

    @Test
    fun `release failure while closing does not break the client`() = runBlocking {
        val appKey = newAppKey()
        val robot = newServer(appKey)
        val client = newClient(appKey, MemoryPairingStore(savedPairing(robot)), MemoryTokenStore())

        val session = client.connect(serviceToken = "service-token")
        robot.leaseStatus = "busy"
        val acquiring = runCatching { session.acquire() }
        assertNotNull(acquiring.exceptionOrNull())
        assertIs<roboparty.protocol.LeaseBusyException>(acquiring.exceptionOrNull())
        session.close()
        assertEquals(SessionPhase.DISCONNECTED, session.state.value.phase)
    }
}

private class MemoryPairingStore(
    var saved: PairedRobot? = null,
) : PairingStore {
    override suspend fun pairedRobot(): PairedRobot? = saved

    override suspend fun save(paired: PairedRobot) {
        saved = paired
    }

    override suspend fun clear() {
        saved = null
    }
}

private class MemoryTokenStore(
    var token: String? = null,
) : TokenStore {
    override suspend fun save(token: String) {
        this.token = token
    }

    override suspend fun load(): String? = token

    override suspend fun clear() {
        token = null
    }
}
