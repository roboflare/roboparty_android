package io.github.roboflare.roboparty.android.ui

import kotlinx.serialization.json.JsonObject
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
        val quat = snapshot.imu?.get("quat")?.toString() ?: return null
        return quat.trim('[', ']')
    }

    fun motorCount(snapshot: TelemetrySnapshot): String? {
        val ids = snapshot.motors?.get("id")?.toString() ?: return null
        return "${ids.trim('[', ']').split(',').count { it.isNotBlank() }}"
    }

    fun summary(snapshot: TelemetrySnapshot): String = listOfNotNull(
        soc(snapshot)?.let { "电量 $it" },
        voltage(snapshot),
        motorCount(snapshot)?.let { "$it 个电机" },
    ).joinToString(" · ").ifBlank { "暂无遥测" }

    private fun number(raw: JsonObject?, key: String): Float? =
        raw?.get(key)?.jsonPrimitive?.content?.toFloatOrNull()
}
