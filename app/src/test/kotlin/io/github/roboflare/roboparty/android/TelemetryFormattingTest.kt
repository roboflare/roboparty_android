package io.github.roboflare.roboparty.android

import io.github.roboflare.roboparty.android.ui.TelemetryFormatting
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import roboparty.client.TelemetrySnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
