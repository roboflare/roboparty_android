package roboparty.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import roboparty.protocol.IdentityResponse
import roboparty.protocol.PairingPayload
import roboparty.protocol.ProtocolJson
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

data class PairRegisterResult(
    val ok: Boolean,
    val appKeyId: String?,
    val replaced: List<String>,
)

class PairingRepository(
    private val config: RobotConnectionConfig,
    pin: String,
) {
    private val client: OkHttpClient = TlsPinTrust.buildClient(config.host, pin)

    suspend fun fetchIdentity(): IdentityResponse = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${config.httpBase}/identity")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("identity request failed: HTTP ${response.code}")
            val body = response.body?.string().orEmpty()
            ProtocolJson.json.decodeFromString(IdentityResponse.serializer(), body)
        }
    }

    suspend fun register(
        payload: PairingPayload,
        appKey: AppKeyProvider,
    ): PairRegisterResult = withContext(Dispatchers.IO) {
        val bodyJson = buildJsonObject {
            put("code", payload.code)
            put("appPublicKey", appKey.publicKeyDerBase64)
            put("deviceName", config.deviceName)
        }
        val request = Request.Builder()
            .url("${config.httpBase}/pair/register")
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            val result = runCatching { ProtocolJson.json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            if (!response.isSuccessful) {
                val errorObject = result?.get("error") as? JsonObject
                val code = errorObject?.get("code")?.jsonPrimitive?.content
                    ?: errorObject?.get("message")?.jsonPrimitive?.content
                    ?: result?.get("error")?.toString()
                    ?: "HTTP ${response.code}"
                error("pairing failed: $code")
            }
            require(result != null) { "pairing response was not JSON" }
            PairRegisterResult(
                ok = result["ok"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false,
                appKeyId = result["appKeyId"]?.jsonPrimitive?.content,
                replaced = result["replaced"]?.jsonArray
                    ?.map { it.jsonPrimitive.content }
                    .orEmpty(),
            )
        }
    }

    /**
     * [signedJson] must be the canonical bytes from the pairing URI, not a re-encoded
     * payload: rp_server signs float `expiresAt`, so reformatting breaks the signature.
     */
    fun verifyPairingSignature(
        payload: PairingPayload,
        identity: IdentityResponse,
        signedJson: String,
    ): Boolean {
        val signature = payload.signature ?: return false
        val publicKeyBase64 = identity.devicePublicKey ?: return false
        val der = runCatching { Base64.getDecoder().decode(publicKeyBase64) }.getOrNull() ?: return false

        val observedPin = sha256Hex(der)
        val expectedPin = TlsPinTrust.normalise(payload.deviceSpkiSha256.orEmpty())
        if (!constantTimeEquals(observedPin, expectedPin)) return false

        return try {
            val publicKey = KeyFactory.getInstance("Ed25519")
                .generatePublic(X509EncodedKeySpec(der))
            val verifier = Signature.getInstance("Ed25519")
            verifier.initVerify(publicKey)
            verifier.update(signedJson.toByteArray(Charsets.UTF_8))
            verifier.verify(Base64.getDecoder().decode(signature))
        } catch (_: Exception) {
            false
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
