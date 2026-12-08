package roboparty.protocol

import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer

object ProtocolJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @OptIn(InternalSerializationApi::class)
    fun encode(value: Any): String {
        @Suppress("UNCHECKED_CAST")
        val serializer = value::class.serializer() as KSerializer<Any>
        return json.encodeToString(serializer, value)
    }
}

@Serializable
data class AuthRequestMessage(
    val type: String = "auth_request",
    val device_id: String,
)

@Serializable
data class ChallengeResponseMessage(
    val type: String = "challenge_response",
    val device_id: String,
    val signature: String,
)

@Serializable
data class LeaseRequestMessage(
    val type: String,
)

@Serializable
data class HeartbeatMessage(
    val type: String = "heartbeat",
)

@Serializable
data class StopRequestMessage(
    val type: String = "stop",
    val status: String,
    val request_id: String,
)

@Serializable
data class ControlFrame(
    val type: String = "control",
    val timestamp: Long,
    val sequence: Int,
    val left_stick_x: Float,
    val left_stick_y: Float,
    val right_stick_x: Float,
    val right_stick_y: Float,
    val lt: Float,
    val rt: Float,
    val btn_a: Boolean,
    val btn_b: Boolean,
    val btn_x: Boolean,
    val btn_y: Boolean,
    val btn_lb: Boolean,
    val btn_rb: Boolean,
    val btn_lt: Boolean,
    val btn_rt: Boolean,
    val dpad_up: Boolean,
    val dpad_down: Boolean,
    val dpad_left: Boolean,
    val dpad_right: Boolean,
)

object JsonMessages {
    fun leaseAcquire(): LeaseRequestMessage = LeaseRequestMessage("lease.acquire")

    fun leaseRelease(): LeaseRequestMessage = LeaseRequestMessage("lease.release")

    fun heartbeat(): HeartbeatMessage = HeartbeatMessage()

    fun stop(status: StopStatus, requestId: String): StopRequestMessage =
        StopRequestMessage(status = status.wireValue, request_id = requestId)

    fun control(
        sequence: Int,
        input: ControlInput,
        timestamp: Long = System.currentTimeMillis(),
    ): ControlFrame = ControlFrame(
        timestamp = timestamp,
        sequence = sequence,
        left_stick_x = Controls.axis(input, Axis.LEFT_X),
        left_stick_y = Controls.axis(input, Axis.LEFT_Y),
        right_stick_x = Controls.axis(input, Axis.RIGHT_X),
        right_stick_y = Controls.axis(input, Axis.RIGHT_Y),
        lt = Controls.axis(input, Axis.LEFT_TRIGGER),
        rt = Controls.axis(input, Axis.RIGHT_TRIGGER),
        btn_a = GameButton.A in input.buttons,
        btn_b = GameButton.B in input.buttons,
        btn_x = GameButton.X in input.buttons,
        btn_y = GameButton.Y in input.buttons,
        btn_lb = GameButton.LB in input.buttons,
        btn_rb = GameButton.RB in input.buttons,
        btn_lt = GameButton.LT in input.buttons,
        btn_rt = GameButton.RT in input.buttons,
        dpad_up = GameButton.DPAD_UP in input.buttons,
        dpad_down = GameButton.DPAD_DOWN in input.buttons,
        dpad_left = GameButton.DPAD_LEFT in input.buttons,
        dpad_right = GameButton.DPAD_RIGHT in input.buttons,
    )

    fun encode(value: Any): String = ProtocolJson.encode(value)
}

enum class StopStatus(val wireValue: String) {
    REQUEST("request"),
    CLEAR("clear"),
}
