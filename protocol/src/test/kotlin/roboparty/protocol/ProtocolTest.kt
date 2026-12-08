package roboparty.protocol

import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ProtocolTest {

    @Test
    fun `control frame uses server json keys and clamps inputs`() {
        val frame = JsonMessages.control(
            sequence = 7,
            input = ControlInput(
                leftStickX = 2f,
                leftStickY = -0.5f,
                rightStickX = 0f,
                rightStickY = 0f,
                leftTrigger = -2f,
                buttons = setOf(GameButton.A, GameButton.DPAD_UP),
            ),
            timestamp = 1234L,
        )

        assertEquals("control", frame.type)
        assertEquals(7, frame.sequence)
        assertEquals(1f, frame.left_stick_x)
        assertEquals(-0.5f, frame.left_stick_y)
        assertEquals(-1f, frame.lt)
        assertEquals(0f, frame.rt)
        assertTrue(frame.btn_a)
        assertTrue(frame.dpad_up)
        assertEquals(false, frame.btn_b)

        val json = ProtocolJson.json.parseToJsonElement(ProtocolJson.encode(frame)).jsonObject
        assertEquals("control", json.getValue("type").jsonPrimitive.content)
        assertEquals(1.0, json.getValue("left_stick_x").jsonPrimitive.content.toDouble())
    }

    @Test
    fun `direction axes mirror cli right stick mapping`() {
        assertEquals(0f to -1f, Controls.directionAxes(Direction.FORWARD, 1f))
        assertEquals(0f to 0.5f, Controls.directionAxes(Direction.BACK, 0.5f))
        assertEquals(-1f to 0f, Controls.directionAxes(Direction.LEFT, 1f))
        assertEquals(1f to 0f, Controls.directionAxes(Direction.RIGHT, 1f))
        assertEquals(0f to 0f, Controls.directionAxes(Direction.STOP))
    }

    @Test
    fun `server error codes map to typed exceptions`() {
        assertIs<AuthException>(ServerErrors.from("INVALID_TOKEN", "bad token"))
        assertIs<LeaseBusyException>(ServerErrors.from("CONTROL_BUSY", "busy"))
        assertIs<StoppedException>(ServerErrors.fromLeaseStatus("stopped"))
        assertIs<LeaseBusyException>(ServerErrors.fromLeaseStatus("BUSY"))
    }

    @Test
    fun `server events parse auth lease and telemetry`() {
        val auth = ServerEvents.parse(
            """{"type":"auth_result","ok":true,"token":"t","protocol_version":2,"features":["stop-receipt-v2"]}"""
        )
        val authEvent = assertIs<ServerEvent.AuthResultEvent>(auth)
        assertEquals(2, authEvent.value.protocolVersionInt)

        val lease = ServerEvents.parse(
            """{"type":"lease","status":"acquired","ttl_ms":3000,"input_timeout_ms":500}"""
        )
        val leaseEvent = assertIs<ServerEvent.LeaseEvent>(lease)
        assertEquals("acquired", leaseEvent.value.status)
        assertEquals(3000L, leaseEvent.value.ttl_ms)

        val battery = ServerEvents.parse("""{"type":"battery","timestamp":1,"soc":0.8}""")
        assertIs<ServerEvent.TelemetryServerEvent>(battery)
    }

    @Test
    fun `pairing canonical json sorts keys and excludes signature`() {
        val payload = PairingPayload(
            version = 1,
            code = "123456",
            expiresAt = 99L,
            tlsEnabled = true,
            tlsSpkiSha256 = "tls",
            deviceSpkiSha256 = "device",
            softwareSn = "sn",
            serial = "serial",
            machineId = "machine",
            signature = "ignored",
        )

        assertEquals(
            """{"code":"123456","deviceSpkiSha256":"device","expiresAt":99,"machineId":"machine","serial":"serial","softwareSn":"sn","tlsEnabled":true,"tlsSpkiSha256":"tls","version":1}""",
            payload.canonicalJson(),
        )
    }
}
