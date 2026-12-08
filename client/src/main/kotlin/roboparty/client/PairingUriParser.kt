package roboparty.client

import kotlinx.serialization.json.jsonObject
import roboparty.protocol.PairingPayload
import roboparty.protocol.ProtocolJson
import roboparty.protocol.canonicalPairingJson
import roboparty.protocol.expiresAtMillis
import java.net.URI
import java.util.Base64

/** A pairing URI decoded into the typed payload and the exact bytes the robot signed. */
data class ParsedPairing(
    val payload: PairingPayload,
    val signedJson: String,
)

object PairingUriParser {
    fun parse(uri: String): ParsedPairing {
        require(uri.startsWith("roboparty://pair", ignoreCase = true)) {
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
        val document = ProtocolJson.json.parseToJsonElement(json).jsonObject
        val payload = ProtocolJson.json.decodeFromJsonElement(PairingPayload.serializer(), document)

        require(payload.version == 1) { "unsupported pairing payload version: ${payload.version}" }
        require(payload.code.length == 6) { "invalid pairing code" }
        // rp_server issues float seconds; older fixtures used milliseconds. Non-finite values
        // are already rejected by the decoder (`ProtocolJson` forbids them).
        require(payload.expiresAtMillis() > System.currentTimeMillis()) { "pairing URI expired" }
        require(payload.tlsEnabled) { "v2 clients require TLS-enabled pairing" }
        require(!payload.tlsSpkiSha256.isNullOrBlank()) { "pairing URI has no TLS SPKI pin" }
        require(!payload.deviceSpkiSha256.isNullOrBlank()) { "pairing URI has no device SPKI pin" }
        return ParsedPairing(payload = payload, signedJson = canonicalPairingJson(document))
    }
}
