package roboparty.client

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumentation coverage for the Keystore-backed token store: the AES-GCM wrapping key
 * lives in `AndroidKeyStore`, which the JVM unit tests cannot exercise.
 */
@RunWith(AndroidJUnit4::class)
class SecureTokenStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = SecureTokenStore(context, alias = "roboparty-instrumented-token")

    @Before
    fun reset() = runBlocking { store.clear() }

    @After
    fun cleanUp() = runBlocking { store.clear() }

    @Test
    fun tokenRoundTrip() = runBlocking {
        assertNull(store.load())

        store.save("session-token-value")
        assertEquals("session-token-value", store.load())

        store.clear()
        assertNull(store.load())
    }
}
