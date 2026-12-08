package io.github.roboflare.roboparty.android.ui

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import roboparty.client.TelemetryFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TelemetryExportTest {

    @Test
    fun `serialises frames as newline delimited json`() {
        val frames = listOf(
            TelemetryFrame("battery", buildJsonObject { put("soc", JsonPrimitive(0.5)) }, 1L),
            TelemetryFrame("imu", buildJsonObject { put("quat", JsonPrimitive(1)) }, 2L),
        )

        val lines = TelemetryExport.toJsonLines(frames).lines()

        assertEquals(2, lines.size)
        assertTrue(lines[0].contains("\"type\":\"battery\""))
        assertTrue(lines[0].contains("\"receivedAtMs\":1"))
        assertTrue(lines[0].contains("\"payload\":{\"soc\":0.5}"))
        assertTrue(lines[1].contains("\"type\":\"imu\""))
    }

    @Test
    fun `empty history exports an empty string`() {
        assertEquals("", TelemetryExport.toJsonLines(emptyList()))
    }
}
