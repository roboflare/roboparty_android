package roboparty.protocol

import roboparty.v1.BatteryState
import roboparty.v1.ConnResponse
import roboparty.v1.Envelope
import roboparty.v1.Error
import roboparty.v1.ImuSample
import roboparty.v1.LeaseResponse
import roboparty.v1.MotorState
import roboparty.v1.MotorStates
import roboparty.v1.PolicyResponse
import roboparty.v1.ResetResponse
import roboparty.v1.ResponseStatus
import roboparty.v1.StopAck
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ProtoServerEventsTest {
    @Test
    fun `decodes conn policy and reset envelopes`() {
        val conn = ProtoServerEvents.parse(
            Envelope.ADAPTER.encode(
                Envelope(conn = ConnResponse(connected = true, hardware_ok = false, protocol_version = 2, features = listOf("policy-ready-v2"))),
            ),
        )
        assertEquals(listOf("policy-ready-v2"), (conn as ServerEvent.ConnEvent).value.features)
        assertEquals(2, conn.value.protocolVersion)
        assertEquals(true, conn.value.connected)
        assertEquals(false, conn.value.hardwareOk)

        val policy = ProtoServerEvents.parse(
            Envelope(
                policy_response = PolicyResponse(
                    name = "walk",
                    state = PolicyResponse.State.STATE_RUNNING,
                    pid = 42,
                    exit_code = -1,
                    message = "ready",
                    ready = true,
                    updated_at_ms = 99L,
                ),
            ),
        )
        val status = (policy as ServerEvent.PolicyEvent).value
        assertEquals("walk", status.name)
        assertEquals("STATE_RUNNING", status.state)
        assertEquals(42, status.pid)
        assertEquals(-1, status.exitCode)
        assertEquals("ready", status.message)
        assertTrueCompat(status.ready)
        assertEquals(99L, status.updatedAtMs)

        val ok = ProtoServerEvents.parse(Envelope(reset_response = ResetResponse(status = ResponseStatus.RESPONSE_STATUS_OK)))
        assertIs<ServerEvent.ResetEvent>(ok)
        assertEquals(true, (ok as ServerEvent.ResetEvent).value.ok)

        val fail = ProtoServerEvents.parse(Envelope(reset_response = ResetResponse(status = ResponseStatus.RESPONSE_STATUS_FAIL)))
        assertEquals(false, (fail as ServerEvent.ResetEvent).value.ok)
    }

    @Test
    fun `decodes lease stop error and unknown envelopes`() {
        val lease = ProtoServerEvents.parse(
            Envelope(
                lease_response = LeaseResponse(
                    status = LeaseResponse.Status.STATUS_ACQUIRED,
                    request_id = "req-1",
                    ttl_ms = 3000,
                    input_timeout_ms = 500,
                    message = "granted",
                ),
            ),
        )
        val leaseState = (lease as ServerEvent.LeaseEvent).value
        assertEquals("acquired", leaseState.status)
        assertEquals(3000L, leaseState.ttl_ms)
        assertEquals("req-1", leaseState.code)
        assertEquals("granted", leaseState.message)

        val blankLease = ProtoServerEvents.parse(
            Envelope(
                lease_response = LeaseResponse(
                    status = LeaseResponse.Status.STATUS_ACQUIRED,
                    request_id = "",
                    ttl_ms = 3000,
                    input_timeout_ms = 500,
                    message = "",
                ),
            ),
        )
        val blankLeaseState = (blankLease as ServerEvent.LeaseEvent).value
        assertEquals(null, blankLeaseState.code)
        assertEquals(null, blankLeaseState.message)

        val stopped = ProtoServerEvents.parse(
            Envelope(
                stop_ack = StopAck(
                    status = "stopped",
                    request_id = "req-2",
                    state = StopAck.State.STATE_STOPPED,
                    confirmed = true,
                    reason = "software",
                    confirmed_at_ms = 7L,
                    software_stopped = true,
                    motor_state = "disabled",
                    estop_state = "unknown",
                ),
            ),
        )
        val ack = (stopped as ServerEvent.StopEvent).value
        assertEquals("STATE_STOPPED", ack.state)
        assertEquals(true, ack.confirmed)
        assertEquals(7L, ack.timestamp)

        val blankReason = ProtoServerEvents.parse(
            Envelope(
                stop_ack = StopAck(
                    status = "stopped",
                    request_id = "req-3",
                    state = StopAck.State.STATE_STOPPED,
                    confirmed = true,
                    reason = "",
                    confirmed_at_ms = 8L,
                    software_stopped = true,
                    motor_state = "disabled",
                    estop_state = "unknown",
                ),
            ),
        )
        assertEquals(null, (blankReason as ServerEvent.StopEvent).value.reason)

        val error = ProtoServerEvents.parse(Envelope(error = Error(code = 44, message = "bad frame")))
        assertEquals("44", (error as ServerEvent.ErrorServerEvent).value.code)

        val unknown = ProtoServerEvents.parse(Envelope())
        assertEquals("unknown", (unknown as ServerEvent.UnknownServerEvent).value.type)
    }

    @Test
    fun `decodes telemetry into json objects the existing UI can render`() {
        val battery = ProtoServerEvents.parse(Envelope(battery = BatteryState(voltage = 12.3, soc = 0.75)))
        val batteryEvent = battery as ServerEvent.TelemetryServerEvent
        assertEquals("battery", batteryEvent.value.type)
        assertEquals("0.75", batteryEvent.value.raw.getValue("soc").toString())

        val imu = ProtoServerEvents.parse(Envelope(imu = ImuSample(w = 1.0, x = 0.0, y = 0.0, z = 0.0)))
        assertEquals("imu", (imu as ServerEvent.TelemetryServerEvent).value.type)

        val motors = ProtoServerEvents.parse(Envelope(motors = MotorStates(motors = listOf(MotorState(id = 3), MotorState(id = 4)))))
        assertEquals(
            "[3, 4]",
            (motors as ServerEvent.TelemetryServerEvent).value.raw.getValue("id").toString().trim('"'),
        )
    }

    private fun assertTrueCompat(value: Boolean) {
        if (!value) throw AssertionError("expected true")
    }
}
