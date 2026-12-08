package roboparty.client

import roboparty.protocol.PairingPayload
import roboparty.protocol.ProtocolJson
import java.net.URI
import java.util.Base64

object PairingUriParser {
    fun parse(uri: String): PairingPayload {
        require(uri.startsWith("roboparty://pair?", ignoreCase = true)) {
            "not a roboparty pairing URI"
        }
        val query = URI.create(uri).query.orEmpty()
        val encoded = query.split("&")
            .firstOrNull { it.startsWith("data=") }
            ?.removePrefix("data=")
            ?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("pairing URI has no data")

        val padded = encoded + "=".repeat((4 - encoded.length % 4) % 4)
        val json = String(Base64.getUrlDecoder().decode(padded), Charsets.UTF_8)
        val payload = ProtocolJson.json.decodeFromString(PairingPayload.serializer(), json)

        require(payload.version == 1) { "unsupported pairing payload version: ${payload.version}" }
        require(payload.code.length == 6) { "invalid pairing code" }
        require(payload.expiresAt > System.currentTimeMillis() / 1000) { "pairing URI expired" }
        require(payload.tlsEnabled) { "v2 clients require TLS-enabled pairing" }
        require(!payload.tlsSpkiSha256.isNullOrBlank()) { "pairing URI has no TLS SPKI pin" }
        require(!payload.deviceSpkiSha256.isNullOrBlank()) { "pairing URI has no device SPKI pin" }
        return payload
    }
}
