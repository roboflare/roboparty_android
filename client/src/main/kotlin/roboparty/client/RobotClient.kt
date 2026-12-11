package roboparty.client

import kotlinx.coroutines.TimeoutCancellationException
import roboparty.protocol.AuthException
import roboparty.protocol.ProtocolException
import roboparty.protocol.RobopartyException
import roboparty.protocol.TransportException
import roboparty.protocol.TransportKind

class RobotClient(
    private val preferences: PairingStore,
    private val tokenStore: TokenStore,
    private val appKey: AppKeyProvider,
    private val transportFactory: (RobotConnectionConfig, String) -> RobotTransport,
) : RobotGateway {

    override suspend fun pairedRobot(): PairedRobot? = preferences.pairedRobot()

    override suspend fun pair(uri: String, host: String, port: Int): PairedRobot {
        val parsed = PairingUriParser.parse(uri)
        val payload = parsed.payload
        val config = RobotConnectionConfig(host = host, port = port)
        val repository = PairingRepository(config, payload.tlsSpkiSha256.orEmpty())
        val identity = repository.fetchIdentity()

        // `spkiSha256` is the device Ed25519 key pin, not a TLS pin. Never use it here:
        // a missing TLS pin must fail closed rather than compare unrelated keys.
        val observedTlsPin = identity.tlsSpkiSha256
            ?: throw ProtocolException("robot identity has no tlsSpkiSha256")
        if (TlsPinTrust.normalise(observedTlsPin) != TlsPinTrust.normalise(payload.tlsSpkiSha256.orEmpty())) {
            throw ProtocolException("pairing URI TLS pin does not match robot identity")
        }
        if (!repository.verifyPairingSignature(payload, identity, parsed.signedJson)) {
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
        transport: TransportKind,
    ): RobotSessionApi {
        val saved = preferences.pairedRobot()
            ?: throw AuthException("no paired robot; scan a pairing URI first", "NOT_PAIRED")
        val config = RobotConnectionConfig(
            host = host ?: saved.host,
            port = port ?: saved.port,
            serviceToken = serviceToken,
            transport = transport,
        )
        val pin = saved.tlsSpkiSha256
        val cached = if (serviceToken.isNullOrBlank()) tokenStore.load() else null
        val initialToken = serviceToken?.takeIf { it.isNotBlank() } ?: cached

        val first = RobotSession(config, pin, appKey, transportFactory)
        val attempt = runCatching { first.connect(initialToken) }
        if (attempt.isSuccess) {
            first.sessionToken?.let { tokenStore.save(it) }
            return first
        }
        first.close()

        val error = attempt.exceptionOrNull() ?: TransportException("connection failed")
        if (initialToken.isNullOrBlank()) throw error
        // An expired cached token can be rejected either with an auth error or by the
        // server dropping the socket; both must fall back to challenge auth.
        val retryable = error is AuthException ||
            error is TransportException ||
            error is TimeoutCancellationException ||
            (error is RobopartyException && error.code == "AUTH_FAILED")
        if (!retryable) throw error
        if (cached != null) tokenStore.clear()

        val fallback = RobotSession(config, pin, appKey, transportFactory)
        try {
            fallback.connect(null)
        } catch (fallbackError: Throwable) {
            // The half-open socket from the failed attempt must not outlive the call.
            runCatching { fallback.close() }
            if (cached != null) tokenStore.clear()
            throw fallbackError
        }
        fallback.sessionToken?.let { tokenStore.save(it) }
        return fallback
    }

    override suspend fun clear() {
        tokenStore.clear()
        preferences.clear()
    }
}
