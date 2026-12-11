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
import okio.ByteString
import roboparty.protocol.ProtoMessages
import roboparty.protocol.ServerEvent
import roboparty.protocol.TransportKind
import roboparty.v1.ConnResponse
import roboparty.v1.Envelope
import java.io.IOException
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class OkHttpWssTransportProtoTest {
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
        val held = HeldCertificate.Builder().commonName("ws-proto-test").addSubjectAlternativeName("localhost").build()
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

    private fun transport(server: MockWebServer, pin: String) = OkHttpWssTransport(
        RobotConnectionConfig("localhost", server.port, transport = TransportKind.PROTO),
        pin,
    ).also { transports += it }

    private fun upgrade(
        listener: WebSocketListener,
        negotiate: Boolean = true,
    ): MockResponse {
        val response = MockResponse().withWebSocketUpgrade(listener)
        if (negotiate) response.addHeader("Sec-WebSocket-Protocol", RobotConnectionConfig.PROTO_SUBPROTOCOL)
        return response
    }

    @Test
    fun `negotiates the subprotocol and carries binary envelopes both ways`() = runBlocking {
        val (server, pin) = newServer()
        val received = CompletableDeferred<ByteArray>()
        server.enqueue(
            upgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(
                            ByteString.of(
                                *Envelope.ADAPTER.encode(
                                    Envelope(conn = ConnResponse(connected = true, protocol_version = 2, features = listOf("policy-ready-v2"))),
                                ),
                            ),
                        )
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        received.complete(bytes.toByteArray())
                    }
                },
            ),
        )

        val transport = transport(server, pin)
        transport.connect("token")

        val request = server.takeRequest()
        assertEquals("Bearer token", request.getHeader("Authorization"))
        assertEquals(RobotConnectionConfig.PROTO_SUBPROTOCOL, request.getHeader("Sec-WebSocket-Protocol"))
        assertEquals("wss://localhost:${server.port}/ws", "wss://localhost:${server.port}" + request.path)

        val event = withTimeout(5_000) { transport.incoming.receive() }
        assertEquals(listOf("policy-ready-v2"), (event as ServerEvent.ConnEvent).value.features)

        val payload = ProtoMessages.policy("walk", true, 1, "device", 2L)
        transport.sendBinary(payload)
        assertEquals("walk", Envelope.ADAPTER.decode(withTimeout(5_000) { received.await() }).policy_command!!.name)
    }

    @Test
    fun `fails when the server does not negotiate the subprotocol`() = runBlocking {
        val (server, pin) = newServer()
        server.enqueue(upgrade(object : WebSocketListener() {}, negotiate = false))

        val transport = transport(server, pin)
        val error = assertFailsWith<IOException> { transport.connect(null) }
        assertIs<IOException>(error)
        assertEquals(true, error.message!!.contains("did not negotiate"))
    }

    @Test
    fun `malformed binary frames close the incoming channel`() = runBlocking {
        val (server, pin) = newServer()
        server.enqueue(
            upgrade(
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(ByteString.of(0xff.toByte(), 0xff.toByte()))
                    }
                },
            ),
        )

        val transport = transport(server, pin)
        transport.connect(null)
        val error = assertFailsWith<IOException> { withTimeout(5_000) { transport.incoming.receive() } }
        assertEquals(true, error.message!!.contains("Invalid protobuf frame"))
    }

    @Test
    fun `binary send before connect fails loudly`() = runBlocking {
        val (server, pin) = newServer()
        val transport = transport(server, pin)

        val error = assertFailsWith<IOException> { transport.sendBinary(byteArrayOf(1)) }
        assertEquals(true, error.message!!.contains("not connected"))
    }

    @Test
    fun `proto config exposes the ws URL`() {
        val config = RobotConnectionConfig("robot.local", 9100, transport = TransportKind.PROTO)
        assertEquals("wss://robot.local:9100/ws", config.wsProtoUrl)
    }
}
