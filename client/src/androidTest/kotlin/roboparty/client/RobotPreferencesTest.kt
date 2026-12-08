package roboparty.client

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumentation coverage for the DataStore-backed pairing record, including the new
 * [RobotPreferences.clear] path used by the "clear credentials" action.
 */
@RunWith(AndroidJUnit4::class)
class RobotPreferencesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val preferences = RobotPreferences(context)

    @Before
    fun reset() = runBlocking { preferences.clear() }

    @Test
    fun savesReadsAndClearsThePairing() = runBlocking {
        assertNull(preferences.pairedRobot())
        assertNull(preferences.config())
        assertNull(preferences.tlsPin())

        preferences.save(sampleRobot())
        val restored = preferences.pairedRobot()
        assertEquals("10.0.0.5", restored?.host)
        assertEquals(9100, restored?.port)
        assertEquals("SN-INSTRUMENTED", restored?.serial)
        assertEquals("SW-INSTRUMENTED", restored?.softwareSn)
        assertEquals("key-instrumented", restored?.appKeyId)
        assertEquals("10.0.0.5", preferences.config()?.host)
        assertEquals(9100, preferences.config()?.port)
        assertEquals(TLS_PIN, preferences.tlsPin())

        preferences.clear()
        assertNull(preferences.pairedRobot())
        assertNull(preferences.config())
        assertNull(preferences.tlsPin())
    }

    private fun sampleRobot() = PairedRobot(
        host = "10.0.0.5",
        port = 9100,
        serial = "SN-INSTRUMENTED",
        softwareSn = "SW-INSTRUMENTED",
        tlsSpkiSha256 = TLS_PIN,
        deviceSpkiSha256 = "b".repeat(64),
        appKeyId = "key-instrumented",
        replaced = emptyList(),
    )

    private companion object {
        const val TLS_PIN = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    }
}
