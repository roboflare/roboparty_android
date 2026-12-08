package roboparty.client

import roboparty.protocol.PairingPayload
import roboparty.protocol.ProtocolJson
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PairingUriParserTest {

    @Test
    fun `parses valid pairing uri`() {
        val payload = PairingPayload(
            version = 1,
            code = "123456",
            expiresAt = System.currentTimeMillis() / 1000 + 300,
            tlsEnabled = true,
            tlsSpkiSha256 = "aa",
            deviceSpkiSha256 = "bb",
            softwareSn = "SN1",
            serial = "serial",
            machineId = "machine",
            signature = "sig",
        )
        val data = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ProtocolJson.encode(payload).toByteArray())

        val parsed = PairingUriParser.parse("roboparty://pair?data=$data")

        assertEquals(payload.code, parsed.code)
        assertEquals(payload.tlsSpkiSha256, parsed.tlsSpkiSha256)
    }

    @Test
    fun `rejects expired uri`() {
        val payload = PairingPayload(
            version = 1,
            code = "123456",
            expiresAt = System.currentTimeMillis() / 1000 - 1,
            tlsEnabled = true,
            tlsSpkiSha256 = "aa",
            deviceSpkiSha256 = "bb",
        )
        val data = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ProtocolJson.encode(payload).toByteArray())

        assertFailsWith<IllegalArgumentException> {
            PairingUriParser.parse("roboparty://pair?data=$data")
        }
    }

    @Test
    fun `normalises tls pin`() {
        assertEquals(
            "abcdef0123456789",
            TlsPinTrust.normalise("sha256:AB:CD:EF 01 23 45 67 89"),
        )
    }
}
