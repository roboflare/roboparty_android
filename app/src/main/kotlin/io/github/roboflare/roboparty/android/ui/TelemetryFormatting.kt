package io.github.roboflare.roboparty.android.ui

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import roboparty.client.TelemetrySnapshot

object TelemetryFormatting {
    fun soc(snapshot: TelemetrySnapshot): String? = number(snapshot.battery, "soc")?.let {
        "${(it * 100).toInt()}%"
    }

    fun voltage(snapshot: TelemetrySnapshot): String? = number(snapshot.battery, "voltage")?.let {
        "%.1f V".format(it)
    }

    fun quaternion(snapshot: TelemetrySnapshot): String? {
        val quat = text(snapshot.imu?.get("quat")) ?: return null
        return quat.trim('[', ']').trim()
    }

    fun motorCount(snapshot: TelemetrySnapshot): String? {
        val ids = text(snapshot.motors?.get("id")) ?: return null
        return "${ids.trim('[', ']').split(',').count { it.isNotBlank() }}"
    }

    /** Locale-neutral, machine-readable text; the UI adds localized labels. */
    fun summary(snapshot: TelemetrySnapshot): String = listOfNotNull(
        soc(snapshot)?.let { "soc=$it" },
        voltage(snapshot)?.let { "voltage=$it" },
        motorCount(snapshot)?.let { "motors=$it" },
    ).joinToString(" ").ifBlank { "none" }

    private fun number(raw: JsonObject?, key: String): Float? =
        raw?.get(key)?.jsonPrimitive?.content?.toFloatOrNull()

    /** Arrays are rendered as their compact JSON text; strings keep their unquoted content. */
    private fun text(element: JsonElement?): String? = when (element) {
        null, JsonNull -> null
        is JsonPrimitive -> element.content
        else -> element.toString()
    }
}
