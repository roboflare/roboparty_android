package io.github.roboflare.roboparty.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

data class UpdateInfo(
    val versionName: String,
    val versionCode: Long,
    val apkUrl: String,
)

interface UpdateSource {
    suspend fun latest(): UpdateInfo?
}

@Serializable
internal data class UpdateManifest(
    val versionName: String = "",
    val versionCode: Long = 0,
    val apkUrl: String = "",
)

internal object UpdateManifestParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): UpdateInfo? {
        val manifest = runCatching { json.decodeFromString<UpdateManifest>(text) }.getOrNull() ?: return null
        val name = manifest.versionName.takeIf { it.matches(Regex("\\d+\\.\\d+\\.\\d+")) } ?: return null
        val code = manifest.versionCode.takeIf { it > 0 } ?: return null
        val url = manifest.apkUrl.takeIf { it.startsWith("https://") } ?: return null
        return UpdateInfo(name, code, url)
    }
}

class HttpUpdateSource(
    private val client: OkHttpClient = OkHttpClient(),
    private val url: String = DEFAULT_URL,
) : UpdateSource {
    override suspend fun latest(): UpdateInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                UpdateManifestParser.parse(response.body?.string().orEmpty())
            }
        }.getOrNull()
    }

    private companion object {
        const val DEFAULT_URL =
            "https://raw.githubusercontent.com/roboflare/roboparty_android/main/update-manifest.json"
    }
}
