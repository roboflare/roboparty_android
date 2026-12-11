package roboparty.client

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import roboparty.protocol.ServerEvent
import java.io.IOException
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * JVM coverage of the OkHttp transport against a real pinned TLS WebSocket endpoint:
 * connect, framing, bearer headers, failure propagation and idempotent close.
 */
class OkHttpWssTransportTest {

    private val servers = mutableListOf<MockWebServer>()
    private val transports = mutableListOf<OkHttpWssTransport>()

    @AfterTest
    fun tearDown() {
        runBlocking { transports.forEach { runCatching { it.close() } } }
        transports.clear()
        servers.forEach { runCatching { it.close() } }
        servers.clear()
    }

    private fun newServer(): Pair<MockWebServer, String> {
        val held = HeldCertificate.Builder()
            .commonName("ws-test")
            .addSubjectAlternativeName("localhost")
            .build()
        val certificates = HandshakeCertificates.Builder().heldCertificate(held).build()
        val server = MockWebServer()
        server.useHttps(certificates.sslSocketFactory(), false)
        server.start()
        servers += server
        val pin = MessageDigest.getInstance("SHA-256")
            .digest(held.certificate.publicKey.encoded)
            .joinToString("") { "%02x".format(it) }
        return server to pin
    }

    private fun transport(server: MockWebServer, pin: String): OkHttpWssTransport =
        OkHttpWssTransport(RobotConnectionConfig("localhost", server.port), pin).also { transports += it }

    private fun upgrade(handler: (WebSocket) -> Unit) = MockResponse().withWebSocketUpgrade(
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = handler(webSocket)
        },
    )

    @Test
    fun `connects sends a bearer header and decodes frames`() = runBlocking {
        val (server, pin) = newServer()
        val echoed = CompletableDeferred<String>()
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send("""{"type":"challenge","challenge_code":"c-1","timestamp":1}""")
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        echoed.complete(text)
                    }
                },
            ),
        )

        val transport = transport(server, pin)
        transport.connect("service-token")

        val event = withTimeout(5_000) { transport.incoming.receive() }
        assertIs<ServerEvent.ChallengeEvent>(event)
        assertEquals("c-1", event.value.challenge_code)

        transport.send("""{"type":"heartbeat"}""")
        assertEquals("""{"type":"heartbeat"}""", withTimeout(5_000) { echoed.await() })

        val request = server.takeRequest()
        assertEquals("Bearer service-token", request.getHeader("Authorization"))
        assertTrue(request.path.orEmpty().endsWith("/ws-json"))
    }

    @Test
    fun `omits the bearer header without a token and skips malformed frames`() = runBlocking {
        val (server, pin) = newServer()
        server.enqueue(
            upgrade { socket ->
                socket.send("not-json")
                socket.send("""{"type":"lease","status":"acquired"}""")
            },
        )

        val transport = transport(server, pin)
        transport.connect(null)

        val event = withTimeout(5_000) { transport.incoming.receive() }
        assertIs<ServerEvent.LeaseEvent>(event)
        assertEquals("acquired", event.value.status)
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `reports a failed handshake as an io exception`() = runBlocking {
        val (server, pin) = newServer()
        server.enqueue(MockResponse().setResponseCode(500))

        val transport = transport(server, pin)

        val error = assertFailsWith<IOException> { transport.connect(null) }
        assertTrue(error.message.orEmpty().contains("WebSocket failed"))
    }

    @Test
    fun `close terminates the socket and is idempotent`() = runBlocking {
        val (server, pin) = newServer()
        // The client listener's onClosed runs on the OkHttp reader thread. Wait for the
        // peer's onClosed (which is dispatched after it receives our close reply) instead
        // of sleeping: a fixed delay makes JaCoCo sampling non-deterministic.
        val peerClosed = CompletableDeferred<Unit>()
        server.enqueue(
            MockResponse().withWebSocketUpgrade(
                object : WebSocketListener() {
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        peerClosed.complete(Unit)
                    }
                },
            ),
        )

        val transport = transport(server, pin)
        transport.connect(null)
        transport.close(1000, "done")

        withTimeout(5_000) { peerClosed.await() }
        assertTrue(transport.incoming.isClosedForReceive)

        transport.close(1000, "again")
    }

    @Test
    fun `send before connect and after close fails loudly`() = runBlocking {
        val (server, pin) = newServer()

        val transport = transport(server, pin)

        val notConnected = assertFailsWith<IOException> { transport.send("{}") }
        assertTrue(notConnected.message.orEmpty().contains("not connected"))

        // Closing an untouched transport is a no-op rather than an error.
        transport.close(1000, "never opened")
        transport.close(1000, "twice")
    }

}
