package roboparty.client

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

internal val Context.robotDataStore by preferencesDataStore(name = "roboparty")

class RobotPreferences(
    context: Context,
) : PairingStore {
    private val dataStore = context.applicationContext.robotDataStore

    override suspend fun save(paired: PairedRobot) {
        dataStore.edit { prefs ->
            prefs[HOST] = paired.host
            prefs[PORT] = paired.port
            prefs[TLS_PIN] = paired.tlsSpkiSha256
            prefs[DEVICE_PIN] = paired.deviceSpkiSha256.orEmpty()
            prefs[APP_KEY_ID] = paired.appKeyId
            prefs[SERIAL] = paired.serial.orEmpty()
            prefs[SOFTWARE_SN] = paired.softwareSn.orEmpty()
        }
    }

    suspend fun config(): RobotConnectionConfig? = dataStore.data.first().let { prefs ->
        val host = prefs[HOST] ?: return null
        RobotConnectionConfig(host = host, port = prefs[PORT] ?: 9000)
    }

    suspend fun tlsPin(): String? = dataStore.data.first()[TLS_PIN]

    /** Removes the saved pairing so the next connect requires a fresh pairing URI. */
    override suspend fun clear() {
        dataStore.edit { prefs -> prefs.clear() }
    }

    override suspend fun pairedRobot(): PairedRobot? = dataStore.data.first().let { prefs ->
        val host = prefs[HOST] ?: return null
        val pin = prefs[TLS_PIN] ?: return null
        val appKeyId = prefs[APP_KEY_ID] ?: return null
        PairedRobot(
            host = host,
            port = prefs[PORT] ?: 9000,
            serial = prefs[SERIAL]?.takeIf { it.isNotBlank() },
            softwareSn = prefs[SOFTWARE_SN]?.takeIf { it.isNotBlank() },
            tlsSpkiSha256 = pin,
            deviceSpkiSha256 = prefs[DEVICE_PIN]?.takeIf { it.isNotBlank() },
            appKeyId = appKeyId,
            replaced = emptyList(),
        )
    }

    private companion object Keys {
        val HOST = stringPreferencesKey("host")
        val PORT = intPreferencesKey("port")
        val TLS_PIN = stringPreferencesKey("tls_pin")
        val DEVICE_PIN = stringPreferencesKey("device_pin")
        val APP_KEY_ID = stringPreferencesKey("app_key_id")
        val SERIAL = stringPreferencesKey("serial")
        val SOFTWARE_SN = stringPreferencesKey("software_sn")
    }
}
