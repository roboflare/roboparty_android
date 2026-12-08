package roboparty.client.e2e

import kotlinx.coroutines.delay
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import roboparty.client.AppKeyProvider
import roboparty.protocol.PairingPayload
import roboparty.protocol.ProtocolJson
import roboparty.protocol.canonicalPairingJson
import java.io.Closeable
import java.io.IOException
import java.math.BigDecimal
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * In-process rp_server used by the end-to-end suite.
 *
 * Serves HTTPS pairing endpoints behind a pinned self-signed certificate and the JSON
 * `/ws-json` control channel, including challenge authentication, lease, heartbeat,
 * control, telemetry, and software stop.
 */
class MockRobotServer(
    private val appKey: AppKeyProvider,
) : Closeable {

    private val server = MockWebServer()
    private val deviceKeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    val pinHex: String
    val devicePinHex: String
    val received = CopyOnWriteArrayList<JsonObject>()
    val wsRequests = CopyOnWriteArrayList<RecordedRequest>()
    val registerBodies = CopyOnWriteArrayList<String>()
    private val sockets = CopyOnWriteArrayList<WebSocket>()

    @Volatile
    var telemetryOnAuth = true

    @Volatile
    var leaseStatus = "acquired"

    /**
     * When set, `lease.acquire` is answered with the `error` frame rp_server emits
     * (`{"type":"error","code":"CONTROL_BUSY",...}`) instead of a `lease` frame.
     */
    @Volatile
    var leaseErrorCode: String? = null

    /** Lease TTL advertised on acquire; the client derives its heartbeat interval from it. */
    @Volatile
    var leaseTtlMs = 5_000L

    /** Input freshness window advertised on acquire; null leaves the field out. */
    @Volatile
    var inputTimeoutMs: Long? = null

    @Volatile
    var stopStatus = "stopped"

    /** Protocol version advertised in `auth_result`; below 2 makes the client refuse. */
    @Volatile
    var authProtocolVersion: Int? = 2

    /** When set, only this bearer token is accepted; anything else gets `auth_result{ok:false}`. */
    @Volatile
    var expectedBearerToken: String? = null

    /** Overrides for pairing-endpoint tests; null keeps the default happy-path body. */
    @Volatile
    var identityStatus = 200

    @Volatile
    var identityBody: String? = null

    @Volatile
    var registerStatus = 200

    @Volatile
    var registerBody: String? = null

    init {
        val held = HeldCertificate.Builder()
            .commonName("mock-rp-server")
            .addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName("127.0.0.1")
            .build()
        pinHex = sha256Hex(held.certificate.publicKey.encoded)
        devicePinHex = sha256Hex(deviceKeyPair.public.encoded)

        val certificates = HandshakeCertificates.Builder()
            .heldCertificate(held)
            .build()
        server.useHttps(certificates.sslSocketFactory(), false)
        server.dispatcher = dispatcher()
        server.start()
    }

    val port: Int get() = server.port

    val devicePublicKeyBase64: String
        get() = Base64.getEncoder().encodeToString(deviceKeyPair.public.encoded)

    fun signedPairingPayload(
        code: String = "E2E123",
        expiresInSeconds: Long = 600,
    ): PairingPayload {
        val unsigned = PairingPayload(
            version = 1,
            code = code,
            // rp_server signs `time.time() + ttl`, i.e. float seconds, not a whole integer.
            expiresAt = System.currentTimeMillis() / 1000.0 + expiresInSeconds,
            tlsEnabled = true,
            tlsSpkiSha256 = "sha256:$pinHex",
            deviceSpkiSha256 = devicePinHex,
            softwareSn = "SW-E2E-001",
            serial = "SN-E2E-001",
            machineId = "machine-e2e",
        )
        val signer = Signature.getInstance("Ed25519")
        signer.initSign(deviceKeyPair.private)
        signer.update(signedJsonFor(unsigned).toByteArray(Charsets.UTF_8))
        return unsigned.copy(signature = Base64.getEncoder().encodeToString(signer.sign()))
    }

    fun pairingUri(payload: PairingPayload): String {
        val json = pairingPayloadJson(payload).toString()
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(json.toByteArray(Charsets.UTF_8))
        return "roboparty://pair?data=$encoded"
    }

    /** The canonical bytes the robot signs for [payload], i.e. what verification must consume. */
    fun signedJsonFor(payload: PairingPayload): String =
        canonicalPairingJson(pairingPayloadJson(payload))

    /** Mirrors rp_server's `json.dumps` output: float `expiresAt` written in plain decimal. */
    @OptIn(ExperimentalSerializationApi::class)
    private fun pairingPayloadJson(payload: PairingPayload): JsonObject = buildJsonObject {
        put("version", payload.version)
        put("code", payload.code)
        put("expiresAt", JsonUnquotedLiteral(BigDecimal(payload.expiresAt.toString()).toPlainString()))
        put("tlsEnabled", payload.tlsEnabled)
        payload.tlsSpkiSha256?.let { put("tlsSpkiSha256", it) }
        payload.deviceSpkiSha256?.let { put("deviceSpkiSha256", it) }
        payload.softwareSn?.let { put("softwareSn", it) }
        payload.serial?.let { put("serial", it) }
        payload.machineId?.let { put("machineId", it) }
        payload.signature?.let { put("signature", it) }
    }

    fun frames(type: String): List<JsonObject> = received.filter { it.typeOrNull() == type }

    suspend fun awaitFrame(
        timeoutMs: Long = 5_000,
        predicate: (JsonObject) -> Boolean,
    ): JsonObject {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            received.firstOrNull(predicate)?.let { return it }
            delay(10)
        }
        error("timed out after ${timeoutMs}ms waiting for a frame; saw ${received.map { it.typeOrNull() }}")
    }

    suspend fun awaitFrame(type: String, timeoutMs: Long = 5_000): JsonObject =
        awaitFrame(timeoutMs) { it.typeOrNull() == type }

    /** Pushes [count] extra battery frames on every open socket, for history/export checks. */
    fun pushBatteryFrames(count: Int) {
        for (index in 1..count) {
            val sequence = 1_000 + index
            val frame = buildJsonObject {
                put("type", "battery")
                put("timestamp", sequence.toLong())
                put("sequence", sequence)
                put("soc", 0.5)
                put("voltage", 12.0)
                put("current", 0.4)
                put("temp", 30)
            }.toString()
            sockets.forEach { it.send(frame) }
        }
    }

    /**
     * Shuts the server down without a WebSocket close handshake, like a robot losing power:
     * the client sees the TCP connection disappear instead of a clean close frame.
     */
    fun dropSockets() {
        sockets.clear()
        server.close()
    }

    override fun close() {
        for (socket in sockets) {
            try {
                socket.close(1000, "mock server shutting down")
            } catch (_: IOException) {
                // The client already dropped the socket.
            }
        }
        sockets.clear()
        try {
            server.close()
        } catch (_: IOException) {
            // MockWebServer reports a busy queue when the client vanished mid-close.
        }
    }

    private fun dispatcher() = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
            WS_PATH -> {
                wsRequests += request
                MockResponse().withWebSocketUpgrade(RobotSocket(request.getHeader("Authorization")))
            }

            "/identity" -> jsonResponse(identityBody ?: identityJson(), identityStatus)

            "/pair/register" -> {
                registerBodies += request.body.readUtf8()
                jsonResponse(
                    registerBody ?: DEFAULT_REGISTER_JSON,
                    registerStatus,
                )
            }

            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun identityJson(): String = buildJsonObject {
        put("serial", "SN-E2E-001")
        put("model", "roboto-origin")
        put("machineId", "machine-e2e")
        put("tlsSpkiSha256", pinHex)
        put("devicePublicKey", devicePublicKeyBase64)
        put("protocolVersion", 2)
        put("features", jsonArrayOf("telemetry", "stop-receipt-v2"))
    }.toString()

    private fun jsonResponse(body: String, status: Int = 200): MockResponse = MockResponse()
        .setResponseCode(status)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private inner class RobotSocket(
        private val authorization: String?,
    ) : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            sockets += webSocket
            if (authorization != null) {
                val expected = expectedBearerToken
                if (expected != null && authorization != "Bearer $expected") {
                    webSocket.send(authResult(ok = false, reason = "token expired"))
                    return
                }
                webSocket.send(authResult(ok = true))
                pushTelemetry(webSocket)
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            sockets -= webSocket
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            sockets -= webSocket
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val frame = runCatching { ProtocolJson.json.parseToJsonElement(text).jsonObject }.getOrNull()
                ?: return
            received += frame
            when (frame.typeOrNull()) {
                "auth_request" -> webSocket.send(challenge())
                "challenge_response" -> {
                    val ok = verifyChallenge(frame)
                    webSocket.send(authResult(ok, reason = "challenge signature rejected"))
                    if (ok) pushTelemetry(webSocket)
                }

                "lease.acquire" -> {
                    val errorCode = leaseErrorCode
                    if (errorCode != null) {
                        webSocket.send(errorFrame(errorCode, "another session owns control"))
                    } else {
                        webSocket.send(leaseResponse(leaseStatus, ttlMs = leaseTtlMs))
                    }
                }
                "lease.release" -> webSocket.send(leaseResponse("released"))
                "heartbeat" -> webSocket.send(leaseResponse("heartbeat"))
                "stop" -> webSocket.send(stopAck(frame["request_id"]?.jsonPrimitive?.contentOrNull))
                else -> Unit
            }
        }
    }

    private fun challenge(): String = buildJsonObject {
        put("type", "challenge")
        put("challenge_code", CHALLENGE_CODE)
        put("timestamp", 1)
    }.toString()

    private fun authResult(ok: Boolean, reason: String? = null): String = buildJsonObject {
        put("type", "auth_result")
        put("ok", ok)
        if (ok) {
            put("token", SESSION_TOKEN)
            put("expires_at", 3_600)
            authProtocolVersion?.let { put("protocol_version", it) }
            put("features", jsonArrayOf("telemetry", "stop-receipt-v2"))
        } else if (reason != null) {
            put("reason", reason)
        }
    }.toString()

    private fun leaseResponse(status: String, ttlMs: Long? = null): String = buildJsonObject {
        put("type", "lease")
        put("status", status)
        if (ttlMs != null) put("ttl_ms", ttlMs)
        inputTimeoutMs?.let { put("input_timeout_ms", it) }
    }.toString()

    private fun errorFrame(code: String, message: String): String = buildJsonObject {
        put("type", "error")
        put("code", code)
        put("message", message)
    }.toString()

    private fun stopAck(requestId: String?): String = buildJsonObject {
        put("type", "stop")
        put("status", stopStatus)
        if (requestId != null) put("request_id", requestId)
        put("reason", "operator")
        put("software_stopped", true)
    }.toString()

    private fun pushTelemetry(socket: WebSocket) {
        if (!telemetryOnAuth) return
        socket.send(
            buildJsonObject {
                put("type", "battery")
                put("timestamp", 1)
                put("sequence", 1)
                put("soc", 0.82)
                put("voltage", 12.4)
                put("current", 0.6)
                put("temp", 31)
            }.toString(),
        )
        socket.send(
            buildJsonObject {
                put("type", "imu")
                put("timestamp", 1)
                put("sequence", 2)
                put("quat", jsonArrayOf(1, 0, 0, 0))
            }.toString(),
        )
    }

    private fun verifyChallenge(frame: JsonObject): Boolean {
        val deviceId = frame["device_id"]?.jsonPrimitive?.contentOrNull ?: return false
        val signature = frame["signature"]?.jsonPrimitive?.contentOrNull ?: return false
        val der = Base64.getDecoder().decode(appKey.publicKeyDerBase64)
        return runCatching {
            val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey)
            verifier.update("$deviceId:$CHALLENGE_CODE".toByteArray(Charsets.UTF_8))
            verifier.verify(Base64.getDecoder().decode(signature))
        }.getOrDefault(false)
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val WS_PATH = "/ws-json"
        const val CHALLENGE_CODE = "challenge-e2e"
        const val SESSION_TOKEN = "e2e-session-token"
        const val DEFAULT_REGISTER_JSON = """{"ok":true,"appKeyId":"app-key-e2e","replaced":["stale-key"]}"""
    }
}

private fun jsonArrayOf(vararg values: String) = buildJsonArray {
    values.forEach { add(JsonPrimitive(it)) }
}

private fun jsonArrayOf(vararg values: Int) = buildJsonArray {
    values.forEach { add(JsonPrimitive(it)) }
}

internal fun JsonObject.typeOrNull(): String? = this["type"]?.jsonPrimitive?.contentOrNull
