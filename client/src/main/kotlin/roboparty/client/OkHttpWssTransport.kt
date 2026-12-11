package roboparty.client

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import roboparty.protocol.ProtoServerEvents
import roboparty.protocol.ServerEvent
import roboparty.protocol.ServerEvents
import roboparty.protocol.TransportKind
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class OkHttpWssTransport(
    private val config: RobotConnectionConfig,
    private val tlsPin: String,
) : RobotTransport {

    override val incoming = Channel<ServerEvent>(Channel.UNLIMITED)

    private var client: OkHttpClient? = null
    private var webSocket: WebSocket? = null
    private val opened = CompletableDeferred<Unit>()

    override suspend fun connect(bearerToken: String?) {
        val httpClient = TlsPinTrust.buildClient(config.host, tlsPin)
        client = httpClient

        val isProto = config.transport == TransportKind.PROTO
        val request = Request.Builder()
            .url(if (isProto) config.wsProtoUrl else config.wsUrl)
            .apply {
                if (!bearerToken.isNullOrBlank()) {
                    header("Authorization", "Bearer $bearerToken")
                }
                if (isProto) {
                    header("Sec-WebSocket-Protocol", RobotConnectionConfig.PROTO_SUBPROTOCOL)
                }
            }
            .build()

        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                if (isProto && !RobotConnectionConfig.PROTO_SUBPROTOCOL.equals(
                        response.header("Sec-WebSocket-Protocol"),
                        ignoreCase = true,
                    )
                ) {
                    val error = IOException("server did not negotiate ${RobotConnectionConfig.PROTO_SUBPROTOCOL}")
                    opened.completeExceptionally(error)
                    incoming.close(error)
                    return
                }
                opened.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { ServerEvents.parse(text) }
                    .onSuccess { incoming.trySend(it) }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                runCatching { ProtoServerEvents.parse(bytes.toByteArray()) }
                    .onSuccess { incoming.trySend(it) }
                    .onFailure { error ->
                        incoming.close(IOException("Invalid protobuf frame: ${error.message}", error))
                    }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) {
                val error = IOException("WebSocket failed: ${t.message ?: t.javaClass.simpleName}", t)
                opened.completeExceptionally(error)
                incoming.close(error)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                incoming.close()
            }
        })

        withTimeout(CONNECT_TIMEOUT_MS) { opened.await() }
        check(webSocket != null) { "WebSocket was not created" }
    }

    override suspend fun send(text: String) {
        val socket = webSocket ?: throw IOException("WebSocket is not connected")
        if (!socket.send(text)) throw IOException("WebSocket send failed")
    }

    override suspend fun sendBinary(bytes: ByteArray) {
        val socket = webSocket ?: throw IOException("WebSocket is not connected")
        if (!socket.send(ByteString.of(*bytes))) throw IOException("WebSocket send failed")
    }

    override suspend fun close(code: Int, reason: String) {
        webSocket?.close(code, reason)
        webSocket = null
        incoming.close()
        client?.dispatcher?.executorService?.shutdown()
        client = null
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 5_000L
    }
}
