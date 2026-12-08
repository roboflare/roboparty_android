package roboparty.client

import kotlinx.coroutines.channels.Channel
import roboparty.protocol.ServerEvent

interface RobotTransport {
    val incoming: Channel<ServerEvent>

    suspend fun connect(bearerToken: String?)

    suspend fun send(text: String)

    suspend fun close(code: Int = 1000, reason: String = "client closed")
}
