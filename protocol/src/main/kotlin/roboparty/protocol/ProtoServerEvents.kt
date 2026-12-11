package roboparty.protocol

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okio.ByteString
import roboparty.v1.Envelope

/** Decodes binary `/ws` Envelopes into the same ServerEvent stream used by `/ws-json`. */
object ProtoServerEvents {
    fun parse(bytes: ByteArray): ServerEvent = parse(Envelope.ADAPTER.decode(ByteString.of(*bytes)))

    fun parse(envelope: Envelope): ServerEvent = when {
        envelope.conn != null -> {
            val conn = envelope.conn
            ServerEvent.ConnEvent(
                ConnInfo(
                    connected = conn.connected,
                    hardwareOk = conn.hardware_ok,
                    protocolVersion = conn.protocol_version,
                    features = conn.features,
                ),
            )
        }

        envelope.policy_response != null -> {
            val response = envelope.policy_response
            ServerEvent.PolicyEvent(
                PolicyStatus(
                    name = response.name,
                    state = response.state.name,
                    pid = response.pid,
                    exitCode = response.exit_code,
                    message = response.message,
                    ready = response.ready,
                    updatedAtMs = response.updated_at_ms,
                ),
            )
        }

        envelope.reset_response != null -> ServerEvent.ResetEvent(
            ResetStatus(envelope.reset_response.status.name == "RESPONSE_STATUS_OK"),
        )

        envelope.lease_response != null -> {
            val lease = envelope.lease_response
            ServerEvent.LeaseEvent(
                LeaseState(
                    status = lease.status.name.removePrefix("STATUS_").lowercase(),
                    ttl_ms = lease.ttl_ms.toLong(),
                    input_timeout_ms = lease.input_timeout_ms.toLong(),
                    code = lease.request_id.ifBlank { null },
                    message = lease.message.ifBlank { null },
                ),
            )
        }

        envelope.stop_ack != null -> {
            val ack = envelope.stop_ack
            ServerEvent.StopEvent(
                StopAck(
                    status = ack.status,
                    request_id = ack.request_id,
                    state = ack.state.name,
                    confirmed = ack.confirmed,
                    reason = ack.reason.ifBlank { null },
                    timestamp = ack.confirmed_at_ms,
                    software_stopped = ack.software_stopped,
                    motor_state = ack.motor_state,
                    estop_state = ack.estop_state,
                ),
            )
        }

        envelope.error != null -> ServerEvent.ErrorServerEvent(
            ErrorEvent(code = envelope.error.code.toString(), message = envelope.error.message),
        )

        envelope.battery != null -> ServerEvent.TelemetryServerEvent(
            TelemetryEvent(
                type = "battery",
                raw = buildJsonObject {
                    put("voltage", JsonPrimitive(envelope.battery.voltage))
                    put("soc", JsonPrimitive(envelope.battery.soc))
                    put("current", JsonPrimitive(envelope.battery.current))
                    put("temp", JsonPrimitive(envelope.battery.temp))
                },
            ),
        )

        envelope.imu != null -> ServerEvent.TelemetryServerEvent(
            TelemetryEvent(
                type = "imu",
                raw = buildJsonObject {
                    val imu = envelope.imu
                    put("quat", "[${imu.w}, ${imu.x}, ${imu.y}, ${imu.z}]")
                    put("gyro", "[${imu.gx}, ${imu.gy}, ${imu.gz}]")
                    put("accel", "[${imu.ax}, ${imu.ay}, ${imu.az}]")
                },
            ),
        )

        envelope.motors != null -> ServerEvent.TelemetryServerEvent(
            TelemetryEvent(
                type = "motors",
                raw = buildJsonObject {
                    put("id", envelope.motors.motors.joinToString(prefix = "[", postfix = "]") { it.id.toString() })
                },
            ),
        )

        else -> ServerEvent.UnknownServerEvent(
            UnknownEvent(type = "unknown", raw = JsonObject(emptyMap())),
        )
    }
}
