package roboparty.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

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

data class ConnInfo(
    val connected: Boolean,
    val hardwareOk: Boolean,
    val protocolVersion: Int,
    val features: List<String>,
)

data class PolicyStatus(
    val name: String,
    val state: String,
    val pid: Int,
    val exitCode: Int,
    val message: String,
    val ready: Boolean,
    val updatedAtMs: Long,
)

data class ResetStatus(val ok: Boolean)

sealed interface ServerEvent {
    data class AuthResultEvent(val value: AuthResult) : ServerEvent
    data class ChallengeEvent(val value: Challenge) : ServerEvent
    data class HeartbeatEvent(val value: HeartbeatAck) : ServerEvent
    data class LeaseEvent(val value: LeaseState) : ServerEvent
    data class StopEvent(val value: StopAck) : ServerEvent
    data class ErrorServerEvent(val value: ErrorEvent) : ServerEvent
    data class ConnEvent(val value: ConnInfo) : ServerEvent
    data class PolicyEvent(val value: PolicyStatus) : ServerEvent
    data class ResetEvent(val value: ResetStatus) : ServerEvent
    data class TelemetryServerEvent(val value: TelemetryEvent) : ServerEvent
    data class UnknownServerEvent(val value: UnknownEvent) : ServerEvent
}

object ServerEvents {
    fun parse(text: String): ServerEvent {
        val raw = ProtocolJson.json.parseToJsonElement(text).jsonObject
        val type = (raw["type"] as? JsonPrimitive)?.content.orEmpty()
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
    /**
     * Float epoch seconds: rp_server signs `time.time() + ttl`. Older fixtures used
     * epoch milliseconds, which [expiresAtMillis] also accepts.
     */
    val expiresAt: Double,
    val tlsEnabled: Boolean = false,
    val tlsSpkiSha256: String? = null,
    val deviceSpkiSha256: String? = null,
    val softwareSn: String? = null,
    val serial: String? = null,
    val machineId: String? = null,
    val signature: String? = null,
)

/** Anything below this is treated as seconds rather than milliseconds. */
private const val EXPIRY_SECONDS_MAX = 100_000_000_000.0

/** [PairingPayload.expiresAt] in epoch milliseconds; [Long.MIN_VALUE] when not a finite number. */
fun PairingPayload.expiresAtMillis(): Long = when {
    !expiresAt.isFinite() -> Long.MIN_VALUE
    expiresAt < EXPIRY_SECONDS_MAX -> (expiresAt * 1000).toLong()
    else -> expiresAt.toLong()
}

/** Exactly the fields rp_server signs, in `json.dumps(sort_keys=True)` order. */
private val PAIRING_SIGNED_KEYS = listOf(
    "code",
    "deviceSpkiSha256",
    "expiresAt",
    "machineId",
    "serial",
    "softwareSn",
    "tlsEnabled",
    "tlsSpkiSha256",
    "version",
)

/**
 * Bytes the robot signed: `json.dumps(subset, sort_keys=True, separators=(",", ":"))`.
 *
 * Every literal is copied from the payload text instead of being rebuilt from a typed
 * model: `expiresAt` arrives as a float such as `1796731046.1488352`, which Kotlin would
 * re-encode as `1.7967310461488352E9`, and any such difference breaks the Ed25519 signature.
 */
fun canonicalPairingJson(payload: JsonObject): String =
    PAIRING_SIGNED_KEYS.joinToString(",", "{", "}") { key ->
        "\"$key\":" + signedLiteral(payload[key])
    }

private fun signedLiteral(element: JsonElement?): String = when {
    // Python's data.get(key) yields None for both a missing key and an explicit null.
    element == null || element is JsonNull -> "null"
    element is JsonPrimitive ->
        if (element.isString) pythonJsonString(element.content) else element.content
    // The signed fields are scalars; anything else cannot match the server's bytes.
    else -> "null"
}

/** Escaping rules of `json.dumps(..., ensure_ascii=True)`. */
private fun pythonJsonString(value: String): String = buildString(value.length + 2) {
    append('"')
    for (character in value) {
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
