package roboparty.protocol

import kotlinx.serialization.decodeFromJsonElement
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

fun JsonElement.intOrNull(): Int? = (this as? JsonPrimitive)?.content?.toIntOrNull()

@Serializable
data class IdentityResponse(
    val serial: String? = null,
    val model: String? = null,
    val machineId: String? = null,
    val spkiSha256: String? = null,
    val tlsSpkiSha256: String? = null,
    val devicePublicKey: String? = null,
    val protocolVersion: JsonElement? = null,
    val features: List<String> = emptyList(),
) {
    val protocolVersionInt: Int? get() = protocolVersion?.intOrNull()
}

@Serializable
data class AuthResult(
    val ok: Boolean = false,
    val token: String? = null,
    val expires_at: Long? = null,
    val protocol_version: JsonElement? = null,
    val features: List<String> = emptyList(),
    val reason: String? = null,
) {
    val protocolVersionInt: Int? get() = protocol_version?.intOrNull()
}

@Serializable
data class Challenge(
    val challenge_code: String,
    val timestamp: Long? = null,
)

@Serializable
data class LeaseState(
    val status: String? = null,
    val ttl_ms: Long? = null,
    val input_timeout_ms: Long? = null,
    val timestamp: Long? = null,
    val code: String? = null,
    val message: String? = null,
)

@Serializable
data class StopAck(
    val status: String? = null,
    val request_id: String? = null,
    val state: String? = null,
    val confirmed: Boolean? = null,
    val reason: String? = null,
    val timestamp: Long? = null,
    val software_stopped: Boolean? = null,
    val motor_state: String? = null,
    val estop_state: String? = null,
)

@Serializable
data class ErrorEvent(
    val code: String? = null,
    val message: String? = null,
)

@Serializable
data class HeartbeatAck(
    val timestamp: Long? = null,
)

data class TelemetryEvent(
    val type: String,
    val raw: JsonObject,
)

data class UnknownEvent(
    val type: String,
    val raw: JsonObject,
)

sealed interface ServerEvent {
    data class AuthResultEvent(val value: AuthResult) : ServerEvent
    data class ChallengeEvent(val value: Challenge) : ServerEvent
    data class HeartbeatEvent(val value: HeartbeatAck) : ServerEvent
    data class LeaseEvent(val value: LeaseState) : ServerEvent
    data class StopEvent(val value: StopAck) : ServerEvent
    data class ErrorServerEvent(val value: ErrorEvent) : ServerEvent
    data class TelemetryServerEvent(val value: TelemetryEvent) : ServerEvent
    data class UnknownServerEvent(val value: UnknownEvent) : ServerEvent
}

object ServerEvents {
    fun parse(text: String): ServerEvent {
        val raw = ProtocolJson.json.parseToJsonElement(text).jsonObject
        val type = raw["type"]?.jsonPrimitive?.content.orEmpty()
        return when (type) {
            "auth_result" -> ServerEvent.AuthResultEvent(
                ProtocolJson.json.decodeFromJsonElement(AuthResult.serializer(), raw)
            )

            "challenge" -> ServerEvent.ChallengeEvent(
                ProtocolJson.json.decodeFromJsonElement(Challenge.serializer(), raw)
            )

            "heartbeat" -> ServerEvent.HeartbeatEvent(
                ProtocolJson.json.decodeFromJsonElement(HeartbeatAck.serializer(), raw)
            )

            "lease", "lease_response" -> ServerEvent.LeaseEvent(
                ProtocolJson.json.decodeFromJsonElement(LeaseState.serializer(), raw)
            )

            "stop", "stop_ack" -> ServerEvent.StopEvent(
                ProtocolJson.json.decodeFromJsonElement(StopAck.serializer(), raw)
            )

            "error" -> ServerEvent.ErrorServerEvent(
                ProtocolJson.json.decodeFromJsonElement(ErrorEvent.serializer(), raw)
            )

            "battery", "imu", "motors" -> ServerEvent.TelemetryServerEvent(TelemetryEvent(type, raw))

            else -> ServerEvent.UnknownServerEvent(UnknownEvent(type, raw))
        }
    }
}

@Serializable
data class PairingPayload(
    val version: Int,
    val code: String,
    val expiresAt: Long,
    val tlsEnabled: Boolean = false,
    val tlsSpkiSha256: String? = null,
    val deviceSpkiSha256: String? = null,
    val softwareSn: String? = null,
    val serial: String? = null,
    val machineId: String? = null,
    val signature: String? = null,
)

/** Server signs json.dumps(data, sort_keys=True, separators=(",", ":")). */
fun PairingPayload.canonicalJson(): String {
    fun stringOrNull(value: String?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull
    val fields = listOf(
        "code" to JsonPrimitive(code),
        "deviceSpkiSha256" to stringOrNull(deviceSpkiSha256),
        "expiresAt" to JsonPrimitive(expiresAt),
        "machineId" to stringOrNull(machineId),
        "serial" to stringOrNull(serial),
        "softwareSn" to stringOrNull(softwareSn),
        "tlsEnabled" to JsonPrimitive(tlsEnabled),
        "tlsSpkiSha256" to stringOrNull(tlsSpkiSha256),
        "version" to JsonPrimitive(version),
    ).sortedBy { it.first }
    return ProtocolJson.json.encodeToString(JsonObject(fields.toMap()))
}
