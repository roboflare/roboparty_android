package io.github.roboflare.roboparty.android

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class UpdateSourceTest {
    private val server = MockWebServer()

    @AfterTest
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    @Test
    fun `default constructors keep the manifest decoder usable`() {
        val defaults = UpdateManifest()
        assertEquals("", defaults.versionName)
        assertEquals(0L, defaults.versionCode)
        assertEquals("", defaults.apkUrl)
        assertNotNull(HttpUpdateSource())
    }

    @Test
    fun `parses a valid manifest and rejects malformed ones`() {
        val info = UpdateManifestParser.parse(
            """{"versionName":"0.6.0","versionCode":6,"apkUrl":"https://example.test/app.apk"}""",
        )
        assertEquals(UpdateInfo("0.6.0", 6, "https://example.test/app.apk"), info)

        assertNull(UpdateManifestParser.parse("not json"))
        assertNull(UpdateManifestParser.parse("""{"versionName":"v0.6","versionCode":6,"apkUrl":"https://x.test/a"}"""))
        assertNull(UpdateManifestParser.parse("""{"versionName":"0.6.0","versionCode":0,"apkUrl":"https://x.test/a"}"""))
        assertNull(UpdateManifestParser.parse("""{"versionName":"0.6.0","versionCode":6,"apkUrl":"http://x.test/a"}"""))
    }

    @Test
    fun `fetches and parses the manifest over http`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"versionName":"0.6.0","versionCode":6,"apkUrl":"https://example.test/app.apk"}"""),
        )
        server.start()

        val source = HttpUpdateSource(OkHttpClient(), server.url("/update-manifest.json").toString())
        assertEquals(
            UpdateInfo("0.6.0", 6, "https://example.test/app.apk"),
            source.latest(),
        )
        assertEquals("/update-manifest.json", server.takeRequest().path)
    }

    @Test
    fun `returns null on http and transport failures`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.start()
        val url = server.url("/missing.json").toString()
        val source = HttpUpdateSource(OkHttpClient(), url)
        assertNull(source.latest())

        server.shutdown()
        assertNull(source.latest())
    }
}
