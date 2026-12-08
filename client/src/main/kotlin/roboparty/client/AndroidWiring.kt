package roboparty.client

import android.content.Context

/**
 * Production [RobotClient] wiring: DataStore pairing, Keystore-backed token storage, the
 * Android app key and the OkHttp WSS transport.
 *
 * Kept out of [RobotClient] so the orchestration itself stays constructible from plain JVM
 * tests; this factory needs an Android `Context` and is covered on device only.
 */
fun RobotClient(context: Context): RobotClient = RobotClient(
    preferences = RobotPreferences(context),
    tokenStore = SecureTokenStore(context),
    appKey = AndroidAppKeyProvider(),
    transportFactory = { config, pin -> OkHttpWssTransport(config, pin) },
)
