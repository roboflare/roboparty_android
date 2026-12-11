package io.github.roboflare.roboparty.android

import io.github.roboflare.roboparty.android.ui.TelemetryFormatting
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import roboparty.client.TelemetrySnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TelemetryFormattingTest {

    @Test
    fun `formats battery and motor telemetry`() {
        val snapshot = TelemetrySnapshot(
            battery = buildJsonObject {
                put("soc", 0.5)
                put("voltage", 12.34)
            },
            motors = buildJsonObject {
                put("id", listOf(1, 2, 3).toString())
            },
        )

        assertEquals("50%", TelemetryFormatting.soc(snapshot))
        assertEquals("12.3 V", TelemetryFormatting.voltage(snapshot))
        assertEquals("3", TelemetryFormatting.motorCount(snapshot))
        assertTrue(TelemetryFormatting.summary(snapshot).contains("50%"))
    }

    @Test
    fun `formats quaternion and skips missing fields`() {
        val snapshot = TelemetrySnapshot(
            imu = buildJsonObject {
                put("quat", listOf(0.0, 0.1, 0.2, 0.3).toString())
            },
        )

        assertEquals("0.0, 0.1, 0.2, 0.3", TelemetryFormatting.quaternion(snapshot))
        assertNull(TelemetryFormatting.soc(snapshot))
        assertNull(TelemetryFormatting.voltage(snapshot))
        assertNull(TelemetryFormatting.motorCount(snapshot))
        assertNull(TelemetryFormatting.quaternion(TelemetrySnapshot()))
        assertEquals("none", TelemetryFormatting.summary(TelemetrySnapshot()))
    }

    @Test
    fun `ignores non numeric telemetry`() {
        val snapshot = TelemetrySnapshot(
            battery = buildJsonObject {
                put("soc", "unknown")
                put("voltage", "n/a")
            },
        )

        assertNull(TelemetryFormatting.soc(snapshot))
        assertNull(TelemetryFormatting.voltage(snapshot))
    }

    @Test
    fun `handles null and nested telemetry values`() {
        val snapshot = TelemetrySnapshot(
            imu = buildJsonObject {
                put("quat", JsonNull)
            },
            motors = buildJsonObject {
                put("id", buildJsonArray { add(JsonPrimitive(1)); add(JsonPrimitive(2)) })
            },
        )

        assertNull(TelemetryFormatting.quaternion(snapshot))
        assertEquals("2", TelemetryFormatting.motorCount(snapshot))

        val missingId = TelemetrySnapshot(motors = buildJsonObject { put("state", "ok") })
        assertNull(TelemetryFormatting.motorCount(missingId))

        val padded = TelemetrySnapshot(motors = buildJsonObject { put("id", "[1, , 3]") })
        assertEquals("2", TelemetryFormatting.motorCount(padded))
    }

    @Test
    fun `summary joins battery voltage and motors`() {
        val snapshot = TelemetrySnapshot(
            battery = buildJsonObject {
                put("soc", 1.0)
                put("voltage", 8.0)
            },
            motors = buildJsonObject {
                put("id", listOf(1, 2).toString())
            },
        )

        assertEquals("soc=100% voltage=8.0 V motors=2", TelemetryFormatting.summary(snapshot))
    }
}
