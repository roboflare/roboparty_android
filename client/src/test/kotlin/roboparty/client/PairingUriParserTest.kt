package roboparty.client

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import roboparty.protocol.Challenge
import roboparty.protocol.PairingPayload
import roboparty.protocol.ProtocolJson
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private fun pairingPayload(
    version: Int = 1,
    code: String = "123456",
    expiresAt: Double = System.currentTimeMillis() / 1000.0 + 300,
    tlsEnabled: Boolean = true,
    tlsSpkiSha256: String? = "aa".repeat(32),
    deviceSpkiSha256: String? = "bb".repeat(32),
    softwareSn: String? = "SN1",
    serial: String? = "serial",
    machineId: String? = "machine",
    signature: String? = "sig",
) = PairingPayload(
    version = version,
    code = code,
    expiresAt = expiresAt,
    tlsEnabled = tlsEnabled,
    tlsSpkiSha256 = tlsSpkiSha256,
    deviceSpkiSha256 = deviceSpkiSha256,
    softwareSn = softwareSn,
    serial = serial,
    machineId = machineId,
    signature = signature,
)

private fun pairingUri(payload: PairingPayload, scheme: String = "roboparty://pair"): String {
    val data = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ProtocolJson.encode(payload).toByteArray(Charsets.UTF_8))
    return "$scheme?x=1&data=$data&y=2"
}

private fun pairingUriFor(json: String, scheme: String = "roboparty://pair"): String {
    val data = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(json.toByteArray(Charsets.UTF_8))
    return "$scheme?data=$data"
}

class PairingUriParserTest {

    @Test
    fun `parses valid pairing uri`() {
        val payload = pairingPayload()

        val parsed = PairingUriParser.parse(pairingUri(payload))

        assertEquals(payload.version, parsed.payload.version)
        assertEquals(payload.code, parsed.payload.code)
        assertEquals(payload.expiresAt, parsed.payload.expiresAt)
        assertEquals(payload.tlsEnabled, parsed.payload.tlsEnabled)
        assertEquals(payload.tlsSpkiSha256, parsed.payload.tlsSpkiSha256)
        assertEquals(payload.deviceSpkiSha256, parsed.payload.deviceSpkiSha256)
        assertEquals(payload.softwareSn, parsed.payload.softwareSn)
        assertEquals(payload.serial, parsed.payload.serial)
        assertEquals(payload.machineId, parsed.payload.machineId)
        assertEquals(payload.signature, parsed.payload.signature)
        assertTrue(parsed.signedJson.startsWith("""{"code":"123456","""))
    }

    @Test
    fun `parses the float expiresAt rp_server emits`() {
        // Copied from a real /pair/code payload: expiresAt is time.time() + ttl.
        val json = """{"version":1,"code":"303059","expiresAt":4102444800.123456,"tlsEnabled":true,"tlsSpkiSha256":"tls-pin","deviceSpkiSha256":"device-pin","softwareSn":"sn","serial":"serial","machineId":"machine","signature":"vIOCRdbU"}"""

        val parsed = PairingUriParser.parse(pairingUriFor(json))

        assertEquals(4102444800.123456, parsed.payload.expiresAt)
        assertEquals("303059", parsed.payload.code)
        // The signed bytes keep the literal fraction; re-encoding would yield `4.1E9`.
        assertTrue(parsed.signedJson.contains(""""expiresAt":4102444800.123456,"""))
        assertTrue(!parsed.signedJson.contains("E9"))
    }

    @Test
    fun `accepts upper case scheme and data among query params`() {
        val parsed = PairingUriParser.parse(pairingUri(pairingPayload(), "ROBOPARTY://PAIR"))
        assertEquals("123456", parsed.payload.code)
    }

    @Test
    fun `rejects malformed pairing uri`() {
        val data = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ProtocolJson.encode(pairingPayload()).toByteArray(Charsets.UTF_8))

        assertEquals(
            "not a roboparty pairing URI",
            assertFailsWith<IllegalArgumentException> { PairingUriParser.parse("https://pair?data=$data") }.message,
        )
        assertEquals(
            "pairing URI has no data",
            assertFailsWith<IllegalArgumentException> { PairingUriParser.parse("roboparty://pair?x=1") }.message,
        )
        assertEquals(
            "pairing URI has no data",
            assertFailsWith<IllegalArgumentException> { PairingUriParser.parse("roboparty://pair?data=") }.message,
        )
        assertEquals(
            "pairing URI has no data",
            assertFailsWith<IllegalArgumentException> { PairingUriParser.parse("roboparty://pair") }.message,
        )
    }

    @Test
    fun `rejects invalid payload values`() {
        val checks = listOf(
            pairingPayload(version = 2) to "unsupported pairing payload version: 2",
            pairingPayload(code = "12345") to "invalid pairing code",
            pairingPayload(expiresAt = System.currentTimeMillis() / 1000.0 - 1) to "pairing URI expired",
            pairingPayload(tlsEnabled = false) to "v2 clients require TLS-enabled pairing",
            pairingPayload(tlsSpkiSha256 = "  ") to "pairing URI has no TLS SPKI pin",
            pairingPayload(tlsSpkiSha256 = null) to "pairing URI has no TLS SPKI pin",
            pairingPayload(deviceSpkiSha256 = null) to "pairing URI has no device SPKI pin",
            pairingPayload(deviceSpkiSha256 = "  ") to "pairing URI has no device SPKI pin",
        )
        checks.forEach { (payload, message) ->
            assertEquals(message, assertFailsWith<IllegalArgumentException> {
                PairingUriParser.parse(pairingUri(payload))
            }.message)
        }

        // A JSON literal such as 1e400 decodes to infinity, which the decoder itself refuses
        // (`ProtocolJson` does not allow special floating-point values).
        assertFailsWith<SerializationException> {
            PairingUriParser.parse(
                pairingUriFor(
                    """{"version":1,"code":"123456","expiresAt":1e400,"tlsEnabled":true,"tlsSpkiSha256":"aa","deviceSpkiSha256":"bb"}"""
                )
            )
        }
    }

    @Test
    fun `normalises tls pin`() {
        assertEquals(
            "abcdef0123456789",
            TlsPinTrust.normalise("sha256:AB:CD:EF 01 23 45 67 89"),
        )
        assertEquals("00bbcc", TlsPinTrust.normalise("  SHA256:00:BB CC  "))
        assertEquals("a".repeat(64), TlsPinTrust.normalise("a".repeat(64)))
    }

    @Test
    fun `builds pinning client and rejects invalid pins`() {
        val client = TlsPinTrust.buildClient("robot.local", "sha256:${"A".repeat(64)}")
        val digitClient = TlsPinTrust.buildClient("robot.local", "0123456789abcdef".repeat(4))
        assertEquals(5_000, digitClient.connectTimeoutMillis)
        assertEquals(5_000, client.connectTimeoutMillis)
        assertEquals(5_000, client.readTimeoutMillis)
        assertEquals(5_000, client.writeTimeoutMillis)
        assertEquals(10_000, client.pingIntervalMillis)
        assertEquals(64, TlsPinTrust.normalise("sha256:${"A".repeat(64)}").length)

        listOf("a".repeat(63), "a".repeat(63) + "g", "a".repeat(66)).forEach { pin ->
            assertEquals(
                "TLS SPKI pin must be 64 hex characters",
                assertFailsWith<IllegalArgumentException> {
                    TlsPinTrust.buildClient("robot.local", pin)
                }.message,
            )
        }
    }

    @Test
    fun `robot connection config validates host and port`() {
        val config = RobotConnectionConfig("robot.local", 9000, "Pocket Robot", "service-token")
        assertEquals("robot.local", config.host)
        assertEquals(9000, config.port)
        assertEquals("Pocket Robot", config.deviceName)
        assertEquals("service-token", config.serviceToken)
        assertEquals("https://robot.local:9000", config.httpBase)
        assertEquals("wss://robot.local:9000/ws-json", config.wsUrl)

        assertEquals(1, RobotConnectionConfig("robot.local", 1).port)
        assertEquals(65535, RobotConnectionConfig("robot.local", 65535).port)
        assertEquals("wss://robot.local:9000/ws-json", RobotConnectionConfig("robot.local").wsUrl)
        assertFailsWith<IllegalArgumentException> { RobotConnectionConfig(" ") }
        assertFailsWith<IllegalArgumentException> { RobotConnectionConfig("robot.local", 0) }
        assertFailsWith<IllegalArgumentException> { RobotConnectionConfig("robot.local", 65536) }
    }

    @Test
    fun `paired robot exposes all fields`() {
        val paired = PairedRobot(
            host = "robot.local",
            port = 9001,
            serial = "serial",
            softwareSn = "sn",
            tlsSpkiSha256 = "tls",
            deviceSpkiSha256 = "device",
            appKeyId = "key",
            replaced = listOf("old"),
        )
        assertEquals("robot.local", paired.host)
        assertEquals(9001, paired.port)
        assertEquals("serial", paired.serial)
        assertEquals("sn", paired.softwareSn)
        assertEquals("tls", paired.tlsSpkiSha256)
        assertEquals("device", paired.deviceSpkiSha256)
        assertEquals("key", paired.appKeyId)
        assertEquals(listOf("old"), paired.replaced)
        assertEquals(paired, paired.copy())
    }

    @Test
    fun `challenge auth signs the expected challenge message`() {
        val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val appKey = FakeAppKeyProvider(keyPair)

        val authRequest = ProtocolJson.json.parseToJsonElement(ChallengeAuth.authRequest(appKey.appKeyId)).jsonObject
        assertEquals("auth_request", authRequest.getValue("type").jsonPrimitive.content)
        assertEquals(appKey.appKeyId, authRequest.getValue("device_id").jsonPrimitive.content)
        assertEquals(16, appKey.appKeyId.length)
        assertTrue(appKey.publicKeyDerBase64.isNotBlank())

        val response = ProtocolJson.json.parseToJsonElement(
            ChallengeAuth.challengeResponse(appKey.appKeyId, Challenge("challenge-code"), appKey)
        ).jsonObject
        assertEquals("challenge_response", response.getValue("type").jsonPrimitive.content)
        assertEquals(appKey.appKeyId, response.getValue("device_id").jsonPrimitive.content)

        val signature = Base64.getDecoder().decode(response.getValue("signature").jsonPrimitive.content)
        val verifier = Signature.getInstance("SHA256withECDSA").apply {
            initVerify(keyPair.public)
            update("${appKey.appKeyId}:challenge-code".toByteArray(Charsets.UTF_8))
        }
        assertTrue(verifier.verify(signature))
    }
}
