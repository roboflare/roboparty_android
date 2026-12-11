package roboparty.client

import kotlinx.coroutines.channels.Channel
import roboparty.protocol.ServerEvent

interface RobotTransport {
    val incoming: Channel<ServerEvent>

    suspend fun connect(bearerToken: String?)

    suspend fun send(text: String)

    /** Sends one protobuf Envelope as a binary frame; only used by the PROTO transport. */
    suspend fun sendBinary(bytes: ByteArray)

    suspend fun close(code: Int = 1000, reason: String = "client closed")
}
