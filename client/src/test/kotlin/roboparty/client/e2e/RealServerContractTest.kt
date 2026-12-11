package roboparty.client.e2e

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import roboparty.client.FakeAppKeyProvider
import roboparty.client.OkHttpWssTransport
import roboparty.client.PairedRobot
import roboparty.client.PairingStore
import roboparty.client.RobotClient
import roboparty.client.SessionPhase
import roboparty.client.TokenStore
import roboparty.protocol.ControlInput
import roboparty.protocol.TransportKind
import java.security.KeyPairGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Optional contract test against a running rp_server.
 *
 * It is skipped unless ROBOPARTY_PAIRING_URI is present. The JSON path only needs the
 * pairing URI; the PROTO path additionally needs ROBOPARTY_SERVICE_TOKEN for admin
 * operations such as reset.
 */
@Tag("real-server")
@EnabledIfEnvironmentVariable(named = "ROBOPARTY_PAIRING_URI", matches = ".+")
class RealServerContractTest {

    @Test
    fun `pairs and drives the configured transport`() = runBlocking {
        val uri = System.getenv("ROBOPARTY_PAIRING_URI")!!
        val host = System.getenv("ROBOPARTY_RP_HOST")?.takeIf { it.isNotBlank() } ?: "127.0.0.1"
        val port = System.getenv("ROBOPARTY_RP_PORT")?.toIntOrNull() ?: 9000
        val transport = if (System.getenv("ROBOPARTY_TRANSPORT").equals("proto", ignoreCase = true)) {
            TransportKind.PROTO
        } else {
            TransportKind.JSON
        }
        val serviceToken = System.getenv("ROBOPARTY_SERVICE_TOKEN")?.takeIf { it.isNotBlank() }
        assumeTrue(
            transport != TransportKind.PROTO || serviceToken != null,
            "PROTO contract tests require ROBOPARTY_SERVICE_TOKEN",
        )

        val pairingStore = InMemoryPairingStore()
        val tokenStore = InMemoryTokenStore()
        val appKey = FakeAppKeyProvider(
            KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair(),
        )
        val client = RobotClient(pairingStore, tokenStore, appKey) { config, pin ->
            OkHttpWssTransport(config, pin)
        }

        val paired = client.pair(uri, host, port)
        assertEquals(host, paired.host)
        assertEquals(port, paired.port)
        assertNotNull(pairingStore.current)

        val session = client.connect(serviceToken = serviceToken, transport = transport)
        try {
            assertEquals(SessionPhase.IDLE, session.state.value.phase)
            assertTrue(session.state.value.protocolVersion != null)

            session.acquire()
            assertEquals(SessionPhase.LEASED, session.state.value.phase)
            session.updateInput(ControlInput())
            delay(200)

            session.release()
            assertEquals(SessionPhase.IDLE, session.state.value.phase)

            val ack = session.requestStop()
            assertEquals("stopped", ack.status)
            assertEquals(SessionPhase.STOPPED, session.state.value.phase)
        } finally {
            session.close()
            client.clear()
        }
    }

    private class InMemoryPairingStore : PairingStore {
        var current: PairedRobot? = null

        override suspend fun pairedRobot(): PairedRobot? = current
        override suspend fun save(paired: PairedRobot) {
            current = paired
        }

        override suspend fun clear() {
            current = null
        }
    }

    private class InMemoryTokenStore : TokenStore {
        private var token: String? = null

        override suspend fun save(token: String) {
            this.token = token
        }

        override suspend fun load(): String? = token
        override suspend fun clear() {
            token = null
        }
    }
}
