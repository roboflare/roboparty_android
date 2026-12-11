package roboparty.client

import kotlinx.coroutines.flow.StateFlow
import roboparty.protocol.ControlInput
import roboparty.protocol.Direction
import roboparty.protocol.GameButton
import roboparty.protocol.StopAck
import roboparty.protocol.TransportKind

/** Control-facing surface of a live robot session. */
interface RobotSessionApi {
    val state: StateFlow<SessionState>
    val telemetry: StateFlow<TelemetrySnapshot>

    /** Bounded history of received telemetry frames, oldest first. */
    val telemetryHistory: StateFlow<List<TelemetryFrame>>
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

    /** PROTO-only commands; JSON sessions reject them with a clear error. */
    suspend fun policyStart(name: String): Unit =
        throw UnsupportedOperationException("policy start requires the protobuf transport")

    suspend fun policyStop(name: String): Unit =
        throw UnsupportedOperationException("policy stop requires the protobuf transport")

    suspend fun reset(token: String?): Unit =
        throw UnsupportedOperationException("reset requires the protobuf transport")

    suspend fun skillAction(actionId: String, requestId: String): Unit =
        throw UnsupportedOperationException("skill_action requires the protobuf transport")

    suspend fun close()

    fun updateInput(input: ControlInput)

    /** CLI `move` equivalent: writes the right stick and clears the joystick axes. */
    fun move(direction: Direction, speed: Float = 1f)
}

/** Pairing and connection entry point used by the UI layer. */
interface RobotGateway {
    suspend fun pairedRobot(): PairedRobot?

    suspend fun pair(uri: String, host: String, port: Int = 9000): PairedRobot

    suspend fun connect(
        host: String? = null,
        port: Int? = null,
        serviceToken: String? = null,
        transport: TransportKind = TransportKind.JSON,
    ): RobotSessionApi

    /** Clears the cached session token and the saved pairing. */
    suspend fun clear()
}

/** Persistence of the paired robot record; implemented by DataStore on device. */
interface PairingStore {
    suspend fun pairedRobot(): PairedRobot?

    suspend fun save(paired: PairedRobot)

    suspend fun clear()
}

/** Persistence of the short-lived session token; encrypted at rest on device. */
interface TokenStore {
    suspend fun save(token: String)

    suspend fun load(): String?

    suspend fun clear()
}
