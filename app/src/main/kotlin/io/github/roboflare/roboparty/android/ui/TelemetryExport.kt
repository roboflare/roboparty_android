package io.github.roboflare.roboparty.android.ui

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import roboparty.client.TelemetryFrame

/** Serialises buffered telemetry frames as newline-delimited JSON for sharing or archiving. */
object TelemetryExport {
    fun toJsonLines(frames: List<TelemetryFrame>): String = frames.joinToString("\n") { frame ->
        buildJsonObject {
            put("type", JsonPrimitive(frame.type))
            put("receivedAtMs", JsonPrimitive(frame.receivedAtMs))
            put("payload", frame.payload)
        }.toString()
    }
}
