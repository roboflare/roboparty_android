package roboparty.client

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import roboparty.protocol.ServerEvent
import roboparty.protocol.ServerEvents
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

        val request = Request.Builder()
            .url(config.wsUrl)
            .apply {
                if (!bearerToken.isNullOrBlank()) {
                    header("Authorization", "Bearer $bearerToken")
                }
            }
            .build()

        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                opened.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { ServerEvents.parse(text) }
                    .onSuccess { incoming.trySend(it) }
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
