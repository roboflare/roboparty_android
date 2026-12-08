package roboparty.client

import android.content.Context
import roboparty.protocol.AuthException
import roboparty.protocol.ProtocolException

class RobotClient(
    context: Context,
) : RobotGateway {
    private val preferences = RobotPreferences(context)
    private val tokenStore = SecureTokenStore(context)
    private val appKey = AndroidAppKeyProvider()

    override suspend fun pairedRobot(): PairedRobot? = preferences.pairedRobot()

    override suspend fun pair(uri: String, host: String, port: Int): PairedRobot {
        val payload = PairingUriParser.parse(uri)
        val config = RobotConnectionConfig(host = host, port = port)
        val repository = PairingRepository(config, payload.tlsSpkiSha256.orEmpty())
        val identity = repository.fetchIdentity()

        val observedTlsPin = identity.tlsSpkiSha256
            ?: throw ProtocolException("robot identity has no tlsSpkiSha256")
        if (TlsPinTrust.normalise(observedTlsPin) != TlsPinTrust.normalise(payload.tlsSpkiSha256.orEmpty())) {
            throw ProtocolException("pairing URI TLS pin does not match robot identity")
        }
        if (!repository.verifyPairingSignature(payload, identity)) {
            throw AuthException("pairing URI signature is invalid", "INVALID_PAIRING")
        }

        val registration = repository.register(payload, appKey)
        if (!registration.ok) {
            throw AuthException("pairing registration was rejected", "PAIR_FAILED")
        }

        val paired = PairedRobot(
            host = host,
            port = port,
            serial = payload.serial,
            softwareSn = payload.softwareSn,
            tlsSpkiSha256 = TlsPinTrust.normalise(payload.tlsSpkiSha256.orEmpty()),
            deviceSpkiSha256 = payload.deviceSpkiSha256,
            appKeyId = registration.appKeyId ?: appKey.appKeyId,
            replaced = registration.replaced,
        )
        preferences.save(paired)
        tokenStore.clear()
        return paired
    }

    override suspend fun connect(
        host: String?,
        port: Int?,
        serviceToken: String?,
    ): RobotSessionApi {
        val saved = preferences.pairedRobot()
            ?: throw AuthException("no paired robot; scan a pairing URI first", "NOT_PAIRED")
        val config = RobotConnectionConfig(
            host = host ?: saved.host,
            port = port ?: saved.port,
            serviceToken = serviceToken,
        )
        val pin = saved.tlsSpkiSha256
        val initialToken = serviceToken ?: tokenStore.load()

        val first = RobotSession(config, pin, appKey)
        try {
            first.connect(initialToken)
            first.sessionToken?.let { tokenStore.save(it) }
            return first
        } catch (error: AuthException) {
            if (initialToken.isNullOrBlank()) throw error
            first.close()
        }

        val fallback = RobotSession(config, pin, appKey)
        fallback.connect(null)
        fallback.sessionToken?.let { tokenStore.save(it) }
        return fallback
    }

    override suspend fun clear() {
        tokenStore.clear()
    }
}
