package roboparty.client.e2e

import kotlinx.coroutines.delay
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonObject
import okio.ByteString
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
import roboparty.v1.ConnResponse
import roboparty.v1.Envelope
import roboparty.v1.PolicyCommand
import roboparty.v1.PolicyResponse
import roboparty.v1.ResetResponse
import roboparty.v1.ResponseStatus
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
 * Serves HTTPS pairing endpoints behind a pinned self-signed certificate plus the
 * JSON `/ws-json` and binary `/ws` control channels, including authentication,
 * lease, heartbeat, control, telemetry, policy, reset and software stop.
 */
class MockRobotServer(
    private val appKey: AppKeyProvider,
) : Closeable {

    private val server = MockWebServer()
    private val deviceKeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    val pinHex: String
    val devicePinHex: String
    val received = CopyOnWriteArrayList<JsonObject>()
    val receivedBinary = CopyOnWriteArrayList<Envelope>()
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

    /** Protocol version advertised in the binary `conn` event on `/ws`. */
    @Volatile
    var connProtocolVersion = 2

    /** When false, `/ws` upgrades without echoing the negotiated subprotocol. */
    @Volatile
    var echoProtoSubprotocol = true

    /** Makes the mock answer `policy` envelopes with `STATE_FAIL`. */
    @Volatile
    var policyFailure = false

    /** Makes the mock answer `reset` envelopes with `RESPONSE_STATUS_FAIL`. */
    @Volatile
    var resetDeny = false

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

    /**
     * Independent reproduction of rp_server's `json.dumps(subset, sort_keys=True,
     * separators=(",", ":"))`. It intentionally does not call the production helper so
     * the e2e test can catch a regression in that encoder.
     */
    fun signedJsonFor(payload: PairingPayload): String = buildList {
        add("code" to pythonString(payload.code))
        add("deviceSpkiSha256" to (payload.deviceSpkiSha256?.let(::pythonString) ?: NULL))
        add("expiresAt" to BigDecimal(payload.expiresAt.toString()).toPlainString())
        add("machineId" to (payload.machineId?.let(::pythonString) ?: NULL))
        add("serial" to (payload.serial?.let(::pythonString) ?: NULL))
        add("softwareSn" to (payload.softwareSn?.let(::pythonString) ?: NULL))
        add("tlsEnabled" to payload.tlsEnabled.toString())
        add("tlsSpkiSha256" to (payload.tlsSpkiSha256?.let(::pythonString) ?: NULL))
        add("version" to payload.version.toString())
    }.sortedBy { it.first }.joinToString(",", "{", "}") { (key, value) ->
        "\"$key\":$value"
    }

    private fun pythonString(value: String): String = buildString(value.length + 2) {
        append('"')
        value.forEach { character ->
            when (character) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (character < ' ' || character > '\u007e') {
                    append("\\u" + character.code.toString(16).padStart(4, '0'))
                } else {
                    append(character)
                }
            }
        }
        append('"')
    }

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

            WS_PROTO_PATH -> {
                wsRequests += request
                val subprotocol = request.getHeader("Sec-WebSocket-Protocol")
                val response = MockResponse().withWebSocketUpgrade(
                    RobotSocket(request.getHeader("Authorization"), proto = true),
                )
                if (echoProtoSubprotocol && subprotocol != null) {
                    response.addHeader("Sec-WebSocket-Protocol", subprotocol)
                }
                response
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
        put("features", jsonArrayOf(*FEATURES))
    }.toString()

    private fun jsonResponse(body: String, status: Int = 200): MockResponse = MockResponse()
        .setResponseCode(status)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private inner class RobotSocket(
        private val authorization: String?,
        private val proto: Boolean = false,
    ) : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            sockets += webSocket
            if (proto) {
                if (authorization == null) {
                    webSocket.close(1008, "Bearer token required")
                    return
                }
                sendEnvelope(
                    webSocket,
                    Envelope(
                        conn = ConnResponse(
                            connected = true,
                            hardware_ok = true,
                            protocol_version = connProtocolVersion,
                            features = FEATURES.toList(),
                        ),
                    ),
                )
                return
            }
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
                "heartbeat" -> webSocket.send(heartbeatFrame())
                "stop" -> webSocket.send(stopAck(frame["request_id"]?.jsonPrimitive?.contentOrNull))
                else -> Unit
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            val envelope = runCatching { Envelope.ADAPTER.decode(bytes) }.getOrNull() ?: return
            receivedBinary += envelope
            envelope.policy_command?.let { command ->
                val state = when {
                    policyFailure -> PolicyResponse.State.STATE_FAIL
                    command.action == PolicyCommand.Action.ACTION_START -> PolicyResponse.State.STATE_RUNNING
                    else -> PolicyResponse.State.STATE_STOPPED
                }
                sendEnvelope(
                    webSocket,
                    Envelope(
                        policy_response = PolicyResponse(
                            name = command.name,
                            state = state,
                            pid = 42,
                            exit_code = if (policyFailure) 1 else 0,
                            message = if (policyFailure) "policy rejected" else "ok",
                            ready = !policyFailure,
                            updated_at_ms = System.currentTimeMillis(),
                        ),
                    ),
                )
            }
            envelope.reset?.let { command ->
                val status = if (resetDeny || command.token.isBlank()) {
                    ResponseStatus.RESPONSE_STATUS_FAIL
                } else {
                    ResponseStatus.RESPONSE_STATUS_OK
                }
                sendEnvelope(webSocket, Envelope(reset_response = ResetResponse(status = status)))
            }
            // skill_action is logged by rp_server and deliberately has no response frame.
        }
    }

    private fun sendEnvelope(webSocket: WebSocket, envelope: Envelope) {
        webSocket.send(ByteString.of(*Envelope.ADAPTER.encode(envelope)))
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
            put("features", jsonArrayOf(*FEATURES))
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

    private fun heartbeatFrame(): String = buildJsonObject {
        put("type", "heartbeat")
        put("timestamp", System.currentTimeMillis() / 1000)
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
        const val WS_PROTO_PATH = "/ws"
        const val CHALLENGE_CODE = "challenge-e2e"
        const val SESSION_TOKEN = "e2e-session-token"
        const val NULL = "null"
        val FEATURES = arrayOf(
            "pair-pin-v2",
            "policy-ready-v2",
            "stop-receipt-v2",
            "control-lock-v2",
        )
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
