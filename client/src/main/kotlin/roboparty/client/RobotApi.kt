package roboparty.client

import kotlinx.coroutines.flow.StateFlow
import roboparty.protocol.ControlInput
import roboparty.protocol.GameButton
import roboparty.protocol.StopAck

/** Control-facing surface of a live robot session. */
interface RobotSessionApi {
    val state: StateFlow<SessionState>
    val telemetry: StateFlow<TelemetrySnapshot>
    val lastError: StateFlow<String?>
    val sessionToken: String?

    suspend fun connect(bearerToken: String? = null)

    suspend fun acquire()

    suspend fun release()

    suspend fun stopInput(sendNeutral: Boolean = true)

    suspend fun pressButton(button: GameButton, holdMs: Long = 100)

    suspend fun enableSequence()

    suspend fun requestStop(): StopAck

    suspend fun clearStop()

    suspend fun close()

    fun updateInput(input: ControlInput)
}

/** Pairing and connection entry point used by the UI layer. */
interface RobotGateway {
    suspend fun pairedRobot(): PairedRobot?

    suspend fun pair(uri: String, host: String, port: Int = 9000): PairedRobot

    suspend fun connect(
        host: String? = null,
        port: Int? = null,
        serviceToken: String? = null,
    ): RobotSessionApi

    suspend fun clear()
}
