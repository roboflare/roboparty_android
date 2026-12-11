package roboparty.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProtocolTest {

    @Test
    fun `control frame uses server json keys and clamps inputs`() {
        val frame = JsonMessages.control(
            sequence = 7,
            input = ControlInput(
                leftStickX = 2f,
                leftStickY = -0.5f,
                rightStickX = -2f,
                rightStickY = 0.25f,
                leftTrigger = -2f,
                rightTrigger = 0.5f,
                buttons = GameButton.entries.toSet(),
            ),
            timestamp = 1234L,
        )

        assertEquals("control", frame.type)
        assertEquals(1234L, frame.timestamp)
        assertEquals(7, frame.sequence)
        assertEquals(1f, frame.left_stick_x)
        assertEquals(-0.5f, frame.left_stick_y)
        assertEquals(-1f, frame.right_stick_x)
        assertEquals(0.25f, frame.right_stick_y)
        assertEquals(-1f, frame.lt)
        assertEquals(0f, frame.rt)
        assertTrue(frame.btn_a)
        assertTrue(frame.btn_b)
        assertTrue(frame.btn_x)
        assertTrue(frame.btn_y)
        assertTrue(frame.btn_lb)
        assertTrue(frame.btn_rb)
        assertTrue(frame.btn_lt)
        assertTrue(frame.btn_rt)
        assertTrue(frame.dpad_up)
        assertTrue(frame.dpad_down)
        assertTrue(frame.dpad_left)
        assertTrue(frame.dpad_right)

        val json = ProtocolJson.json.parseToJsonElement(ProtocolJson.encode(frame)).jsonObject
        assertEquals("control", json.getValue("type").jsonPrimitive.content)
        assertEquals(1.0, json.getValue("left_stick_x").jsonPrimitive.content.toDouble())
        assertEquals(-1.0, json.getValue("right_stick_x").jsonPrimitive.content.toDouble())
    }

    @Test
    fun `clamp and axis handle every branch`() {
        assertEquals(0f, Controls.clamp(Float.NaN))
        assertEquals(-1f, Controls.clamp(-2f))
        assertEquals(1f, Controls.clamp(2f))
        assertEquals(0.25f, Controls.clamp(0.25f))
        assertEquals(-1f, Controls.clampTrigger(-2f))
        assertEquals(0f, Controls.clampTrigger(0.5f))

        val input = ControlInput(
            leftStickX = Float.NaN,
            leftStickY = 2f,
            rightStickX = -2f,
            rightStickY = 0.25f,
            leftTrigger = -2f,
            rightTrigger = Float.NaN,
        )
        assertEquals(0f, Controls.axis(input, Axis.LEFT_X))
        assertEquals(1f, Controls.axis(input, Axis.LEFT_Y))
        assertEquals(-1f, Controls.axis(input, Axis.RIGHT_X))
        assertEquals(0.25f, Controls.axis(input, Axis.RIGHT_Y))
        assertEquals(-1f, Controls.axis(input, Axis.LEFT_TRIGGER))
        assertEquals(0f, Controls.axis(input, Axis.RIGHT_TRIGGER))
    }

    @Test
    fun `enum wire keys and neutral input are exposed`() {
        assertEquals(
            listOf(
                "left_stick_x",
                "left_stick_y",
                "right_stick_x",
                "right_stick_y",
                "lt",
                "rt",
            ),
            Axis.entries.map { it.jsonKey },
        )
        assertEquals(
            listOf(
                "btn_a",
                "btn_b",
                "btn_x",
                "btn_y",
                "btn_lb",
                "btn_rb",
                "btn_lt",
                "btn_rt",
                "dpad_up",
                "dpad_down",
                "dpad_left",
                "dpad_right",
            ),
            GameButton.entries.map { it.jsonKey },
        )

        assertEquals(ControlInput(), Controls.neutral)
        assertEquals(0f, Controls.neutral.leftStickX)
        assertEquals(0f, Controls.neutral.leftStickY)
        assertEquals(0f, Controls.neutral.rightStickX)
        assertEquals(0f, Controls.neutral.rightStickY)
        assertEquals(0f, Controls.neutral.leftTrigger)
        assertEquals(0f, Controls.neutral.rightTrigger)
        assertTrue(Controls.neutral.buttons.isEmpty())
    }

    @Test
    fun `direction axes mirror cli right stick mapping`() {
        assertEquals(0f to -1f, Controls.directionAxes(Direction.FORWARD, 1f))
        assertEquals(0f to 0.5f, Controls.directionAxes(Direction.BACK, 0.5f))
        assertEquals(-1f to 0f, Controls.directionAxes(Direction.LEFT, 1f))
        assertEquals(1f to 0f, Controls.directionAxes(Direction.RIGHT, 1f))
        assertEquals(0f to 0f, Controls.directionAxes(Direction.STOP))
        assertEquals(0f to -1f, Controls.directionAxes(Direction.FORWARD, 2f))
        assertEquals(1f to 0f, Controls.directionAxes(Direction.RIGHT, Float.POSITIVE_INFINITY))
        assertEquals(0f to 0f, Controls.directionAxes(Direction.BACK, Float.NaN))
    }

    @Test
    fun `message builders and encoders use expected wire values`() {
        val acquire = JsonMessages.leaseAcquire()
        assertEquals("lease.acquire", acquire.type)
        val release = JsonMessages.leaseRelease()
        assertEquals("lease.release", release.type)
        val heartbeat = JsonMessages.heartbeat()
        assertEquals("heartbeat", heartbeat.type)

        val stopRequest = JsonMessages.stop(StopStatus.REQUEST, "req-1")
        assertEquals("stop", stopRequest.type)
        assertEquals("request", stopRequest.status)
        assertEquals("req-1", stopRequest.request_id)
        val stopClear = JsonMessages.stop(StopStatus.CLEAR, "req-2")
        assertEquals("clear", stopClear.status)
        assertEquals("request", StopStatus.REQUEST.wireValue)
        assertEquals("clear", StopStatus.CLEAR.wireValue)

        val auth = AuthRequestMessage(device_id = "device")
        assertEquals("auth_request", auth.type)
        assertEquals("device", auth.device_id)
        val challengeResponse = ChallengeResponseMessage(device_id = "device", signature = "sig")
        assertEquals("challenge_response", challengeResponse.type)
        assertEquals("device", challengeResponse.device_id)
        assertEquals("sig", challengeResponse.signature)

        val defaultTimestampFrame = JsonMessages.control(1, ControlInput())
        assertTrue(defaultTimestampFrame.timestamp > 0L)

        assertEquals("""{"type":"lease.acquire"}""", JsonMessages.encode(acquire))
        assertEquals(
            """{"type":"auth_request","device_id":"device"}""",
            ProtocolJson.encode(auth),
        )
    }

    @Test
    fun `server events parse every supported type`() {
        val auth = assertIs<ServerEvent.AuthResultEvent>(
            ServerEvents.parse(
                """{"type":"auth_result","ok":true,"token":"t","expires_at":10,"protocol_version":"v2","features":["f"],"reason":"r"}""",
            )
        )
        assertTrue(auth.value.ok)
        assertEquals("t", auth.value.token)
        assertEquals(10L, auth.value.expires_at)
        assertEquals("v2", auth.value.protocol_version?.jsonPrimitive?.content)
        assertEquals(listOf("f"), auth.value.features)
        assertEquals("r", auth.value.reason)
        assertNull(auth.value.protocolVersionInt)

        val challenge = assertIs<ServerEvent.ChallengeEvent>(
            ServerEvents.parse("""{"type":"challenge","challenge_code":"c","timestamp":1}""")
        )
        assertEquals("c", challenge.value.challenge_code)
        assertEquals(1L, challenge.value.timestamp)

        val heartbeat = assertIs<ServerEvent.HeartbeatEvent>(
            ServerEvents.parse("""{"type":"heartbeat","timestamp":2}""")
        )
        assertEquals(2L, heartbeat.value.timestamp)

        val lease = assertIs<ServerEvent.LeaseEvent>(
            ServerEvents.parse(
                """{"type":"lease","status":"acquired","ttl_ms":3000,"input_timeout_ms":500,"timestamp":3,"code":"c","message":"m"}""",
            )
        )
        assertEquals("acquired", lease.value.status)
        assertEquals(3000L, lease.value.ttl_ms)
        assertEquals(500L, lease.value.input_timeout_ms)
        assertEquals(3L, lease.value.timestamp)
        assertEquals("c", lease.value.code)
        assertEquals("m", lease.value.message)

        val leaseResponse = assertIs<ServerEvent.LeaseEvent>(
            ServerEvents.parse("""{"type":"lease_response","status":"busy"}""")
        )
        assertEquals("busy", leaseResponse.value.status)

        val stop = assertIs<ServerEvent.StopEvent>(
            ServerEvents.parse(
                """{"type":"stop","status":"cleared","request_id":"r","state":"stopped","confirmed":true,"reason":"none","timestamp":5,"software_stopped":true,"motor_state":"idle","estop_state":"released"}""",
            )
        )
        assertEquals("cleared", stop.value.status)
        assertEquals("r", stop.value.request_id)
        assertEquals("stopped", stop.value.state)
        assertEquals(true, stop.value.confirmed)
        assertEquals("none", stop.value.reason)
        assertEquals(5L, stop.value.timestamp)
        assertEquals(true, stop.value.software_stopped)
        assertEquals("idle", stop.value.motor_state)
        assertEquals("released", stop.value.estop_state)

        val stopAck = assertIs<ServerEvent.StopEvent>(
            ServerEvents.parse("""{"type":"stop_ack","status":"requested"}""")
        )
        assertEquals("requested", stopAck.value.status)

        val error = assertIs<ServerEvent.ErrorServerEvent>(
            ServerEvents.parse("""{"type":"error","code":"E","message":"m"}""")
        )
        assertEquals("E", error.value.code)
        assertEquals("m", error.value.message)

        listOf("battery", "imu", "motors").forEach { type ->
            val telemetry = assertIs<ServerEvent.TelemetryServerEvent>(
                ServerEvents.parse("""{"type":"$type","value":1}""")
            )
            assertEquals(type, telemetry.value.type)
            assertEquals("1", telemetry.value.raw.getValue("value").jsonPrimitive.content)
        }

        val unknown = assertIs<ServerEvent.UnknownServerEvent>(
            ServerEvents.parse("""{"type":"custom","x":1}""")
        )
        assertEquals("custom", unknown.value.type)
        assertEquals("1", unknown.value.raw.getValue("x").jsonPrimitive.content)

        val missingType = assertIs<ServerEvent.UnknownServerEvent>(
            ServerEvents.parse("""{"x":1}""")
        )
        assertEquals("", missingType.value.type)

        val nonPrimitiveType = assertIs<ServerEvent.UnknownServerEvent>(
            ServerEvents.parse("""{"type":{"x":1}}""")
        )
        assertEquals("", nonPrimitiveType.value.type)
    }

    @Test
    fun `model values expose all fields and protocol versions`() {
        val identity = IdentityResponse(
            serial = "serial",
            model = "model",
            machineId = "machine",
            spkiSha256 = "spki",
            tlsSpkiSha256 = "tls",
            devicePublicKey = "key",
            protocolVersion = JsonPrimitive(2),
            features = listOf("f"),
        )
        assertEquals("serial", identity.serial)
        assertEquals("model", identity.model)
        assertEquals("machine", identity.machineId)
        assertEquals("spki", identity.spkiSha256)
        assertEquals("tls", identity.tlsSpkiSha256)
        assertEquals("key", identity.devicePublicKey)
        assertEquals(JsonPrimitive(2), identity.protocolVersion)
        assertEquals(listOf("f"), identity.features)
        assertEquals(2, identity.protocolVersionInt)
        assertEquals(IdentityResponse(), IdentityResponse())
        assertNull(IdentityResponse().protocolVersionInt)
        assertNull(IdentityResponse(protocolVersion = JsonPrimitive("v2")).protocolVersionInt)

        assertNull(JsonNull.intOrNull())
        assertNull(JsonObject(emptyMap()).intOrNull())
        assertNull(JsonPrimitive("v2").intOrNull())
        assertEquals(2, JsonPrimitive(2).intOrNull())

        val authResult = AuthResult(
            ok = true,
            token = "t",
            expires_at = 10L,
            protocol_version = JsonPrimitive(3),
            features = listOf("f"),
            reason = "r",
        )
        assertTrue(authResult.ok)
        assertEquals("t", authResult.token)
        assertEquals(10L, authResult.expires_at)
        assertEquals(JsonPrimitive(3), authResult.protocol_version)
        assertEquals(listOf("f"), authResult.features)
        assertEquals("r", authResult.reason)
        assertEquals(3, authResult.protocolVersionInt)
        assertNull(AuthResult().protocolVersionInt)

        val challenge = Challenge(challenge_code = "c", timestamp = 1L)
        assertEquals("c", challenge.challenge_code)
        assertEquals(1L, challenge.timestamp)
        assertNull(Challenge("c").timestamp)

        val leaseState = LeaseState(
            status = "busy",
            ttl_ms = 1L,
            input_timeout_ms = 2L,
            timestamp = 3L,
            code = "c",
            message = "m",
        )
        assertEquals("busy", leaseState.status)
        assertEquals(1L, leaseState.ttl_ms)
        assertEquals(2L, leaseState.input_timeout_ms)
        assertEquals(3L, leaseState.timestamp)
        assertEquals("c", leaseState.code)
        assertEquals("m", leaseState.message)
        assertNull(LeaseState().status)

        val stopAck = StopAck(
            status = "s",
            request_id = "r",
            state = "st",
            confirmed = true,
            reason = "why",
            timestamp = 4L,
            software_stopped = true,
            motor_state = "idle",
            estop_state = "released",
        )
        assertEquals("s", stopAck.status)
        assertEquals("r", stopAck.request_id)
        assertEquals("st", stopAck.state)
        assertEquals(true, stopAck.confirmed)
        assertEquals("why", stopAck.reason)
        assertEquals(4L, stopAck.timestamp)
        assertEquals(true, stopAck.software_stopped)
        assertEquals("idle", stopAck.motor_state)
        assertEquals("released", stopAck.estop_state)
        assertNull(StopAck().status)

        val errorEvent = ErrorEvent(code = "E", message = "m")
        assertEquals("E", errorEvent.code)
        assertEquals("m", errorEvent.message)
        assertNull(ErrorEvent().code)

        val heartbeatAck = HeartbeatAck(timestamp = 6L)
        assertEquals(6L, heartbeatAck.timestamp)
        assertNull(HeartbeatAck().timestamp)

        val telemetry = TelemetryEvent(
            type = "battery",
            raw = JsonObject(mapOf("soc" to JsonPrimitive(0.5))),
        )
        assertEquals("battery", telemetry.type)
        assertEquals("0.5", telemetry.raw.getValue("soc").jsonPrimitive.content)

        val unknown = UnknownEvent(type = "custom", raw = JsonObject(emptyMap()))
        assertEquals("custom", unknown.type)
        assertTrue(unknown.raw.isEmpty())
    }

    @Test
    fun `pairing canonical json keeps the rp_server float literal`() {
        // Byte-for-byte the payload rp_server puts in the pairing URI: expiresAt is
        // time.time() + ttl, so it carries a fractional part.
        val payload = """{"version":1,"code":"303059","expiresAt":1796731046.1488352,"tlsEnabled":true,"tlsSpkiSha256":"tls","deviceSpkiSha256":"device","softwareSn":"sn","serial":"serial","machineId":"machine","signature":"vIOCRdbU"}"""

        assertEquals(
            """{"code":"303059","deviceSpkiSha256":"device","expiresAt":1796731046.1488352,"machineId":"machine","serial":"serial","softwareSn":"sn","tlsEnabled":true,"tlsSpkiSha256":"tls","version":1}""",
            canonicalPairingJson(ProtocolJson.json.parseToJsonElement(payload).jsonObject),
        )
    }

    @Test
    fun `pairing canonical json fills absent optionals with null`() {
        val payload = """{"version":1,"code":"123456","expiresAt":99,"serial":null}"""

        assertEquals(
            """{"code":"123456","deviceSpkiSha256":null,"expiresAt":99,"machineId":null,"serial":null,"softwareSn":null,"tlsEnabled":null,"tlsSpkiSha256":null,"version":1}""",
            canonicalPairingJson(ProtocolJson.json.parseToJsonElement(payload).jsonObject),
        )
    }

    @Test
    fun `pairing canonical json escapes strings like python`() {
        val payload = buildJsonObject {
            put("version", 1)
            put("code", "a\"b\\c\nd\re\tf\bg\u000Ch\u0001i\u00e9\u007f")
            put("expiresAt", 99)
            put("serial", JsonNull)
            put("machineId", JsonArray(listOf(JsonPrimitive(1))))
        }

        assertEquals(
            """{"code":"a\"b\\c\nd\re\tf\bg\fh\u0001i\u00e9\u007f","deviceSpkiSha256":null,"expiresAt":99,"machineId":null,"serial":null,"softwareSn":null,"tlsEnabled":null,"tlsSpkiSha256":null,"version":1}""",
            canonicalPairingJson(payload),
        )
    }

    @Test
    fun `pairing payload expiry normalises seconds and milliseconds`() {
        val payload = PairingPayload(
            version = 1,
            code = "123456",
            expiresAt = 1796731046.0,
            tlsEnabled = true,
            tlsSpkiSha256 = "tls",
            deviceSpkiSha256 = "device",
            softwareSn = "sn",
            serial = "serial",
            machineId = "machine",
            signature = "sig",
        )
        assertEquals(1, payload.version)
        assertEquals("123456", payload.code)
        assertTrue(payload.tlsEnabled)
        assertEquals("tls", payload.tlsSpkiSha256)
        assertEquals("device", payload.deviceSpkiSha256)
        assertEquals("sn", payload.softwareSn)
        assertEquals("serial", payload.serial)
        assertEquals("machine", payload.machineId)
        assertEquals("sig", payload.signature)
        assertEquals(payload, payload.copy())
        assertTrue(payload.toString().contains("PairingPayload(version=1"))

        assertEquals(1796731046000L, payload.expiresAtMillis())
        assertEquals(1796731046125L, PairingPayload(1, "123456", 1796731046.125).expiresAtMillis())
        assertEquals(1796731046148L, PairingPayload(1, "123456", 1796731046148.0).expiresAtMillis())
        assertEquals(Long.MIN_VALUE, PairingPayload(1, "123456", Double.POSITIVE_INFINITY).expiresAtMillis())
        assertEquals(Long.MIN_VALUE, PairingPayload(1, "123456", Double.NaN).expiresAtMillis())
    }

    @Test
    fun `recoverable server errors keep the session alive`() {
        listOf("CONTROL_BUSY", "lease_busy", "LEASE_REQUIRED", "CONTROL_STOPPED", "STOPPED", "STOP_FAILED")
            .forEach { assertTrue(ServerErrors.isRecoverable(it)) }
        listOf(null, "AUTH_FAILED", "INVALID_TOKEN", "PROTOCOL_VERSION", "OTHER")
            .forEach { assertTrue(!ServerErrors.isRecoverable(it)) }
    }

    @Test
    fun `server error codes map to typed exceptions`() {
        listOf("INVALID_TOKEN", "UNAUTHORIZED", "AUTH_FAILED").forEach { code ->
            assertIs<AuthException>(ServerErrors.from(code, "detail"))
        }
        listOf("CONTROL_BUSY", "LEASE_BUSY").forEach { code ->
            assertIs<LeaseBusyException>(ServerErrors.from(code, "detail"))
        }
        assertIs<LeaseRequiredException>(ServerErrors.from("LEASE_REQUIRED", "detail"))
        listOf("CONTROL_STOPPED", "STOPPED").forEach { code ->
            assertIs<StoppedException>(ServerErrors.from(code, "detail"))
        }
        assertIs<StopFailedException>(ServerErrors.from("STOP_FAILED", "detail"))
        assertIs<TransportException>(ServerErrors.from("OTHER", "detail"))
        assertIs<TransportException>(ServerErrors.from(null, "detail"))

        assertEquals("detail", ServerErrors.from("UNAUTHORIZED", "detail").message)
        assertEquals("server error: OTHER", ServerErrors.from("OTHER", null).message)
        assertEquals("server error: null", ServerErrors.from(null, "   ").message)
        assertEquals("OTHER", (ServerErrors.from("OTHER", "detail") as TransportException).code)

        assertEquals("CONTROL_BUSY", LeaseBusyException("busy").code)
        assertEquals("LEASE_REQUIRED", LeaseRequiredException("required").code)
        assertEquals("CONTROL_STOPPED", StoppedException("stopped").code)
        assertEquals("STOP_FAILED", StopFailedException("failed").code)
        assertEquals("PROTOCOL_VERSION", ProtocolException("version").code)
        assertNull(AuthException("auth").code)
        assertEquals("AUTH", AuthException("auth", "AUTH").code)
        assertNull(TransportException("transport").code)
        assertEquals("T", TransportException("transport", "T").code)
        assertEquals("auth", AuthException("auth").message)

        assertNull(ServerErrors.fromLeaseStatus(null))
        assertNull(ServerErrors.fromLeaseStatus("idle"))
        assertIs<LeaseBusyException>(ServerErrors.fromLeaseStatus("BUSY"))
        assertIs<LeaseBusyException>(ServerErrors.fromLeaseStatus("CONTROL_BUSY"))
        assertIs<StoppedException>(ServerErrors.fromLeaseStatus("STOPPED"))
        assertIs<StoppedException>(ServerErrors.fromLeaseStatus("CONTROL_STOPPED"))
    }
}
