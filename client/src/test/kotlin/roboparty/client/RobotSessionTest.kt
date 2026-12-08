package roboparty.client

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import roboparty.protocol.Challenge
import roboparty.protocol.AuthResult
import roboparty.protocol.LeaseState
import roboparty.protocol.ServerEvent
import java.security.KeyPairGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RobotSessionTest {

    @Test
    fun `challenge auth then lease acquire sends expected frames`() = runTest {
        val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val appKey = FakeAppKeyProvider(keyPair)
        val transport = FakeTransport()
        val session = RobotSession(
            config = RobotConnectionConfig("127.0.0.1"),
            tlsPin = "a".repeat(64),
            appKey = appKey,
            transportFactory = { _, _ -> transport },
        )

        val connectJob = launch { session.connect() }
        testScheduler.runCurrent()
        assertEquals("auth_request", transport.sent.last().jsonObject.getValue("type").jsonPrimitive.content)

        transport.emit(ServerEvent.ChallengeEvent(Challenge("challenge-code")))
        testScheduler.runCurrent()
        val response = transport.sent.last().jsonObject
        assertEquals("challenge_response", response.getValue("type").jsonPrimitive.content)
        assertEquals(appKey.appKeyId, response.getValue("device_id").jsonPrimitive.content)

        transport.emit(
            ServerEvent.AuthResultEvent(
                AuthResult(
                    ok = true,
                    token = "token",
                    protocol_version = JsonPrimitive(2),
                    features = listOf("stop-receipt-v2"),
                )
            )
        )
        testScheduler.runCurrent()
        connectJob.join()
        assertEquals(SessionPhase.IDLE, session.state.value.phase)

        val acquireJob = launch { session.acquire() }
        testScheduler.runCurrent()
        assertEquals("lease.acquire", transport.sent.last().jsonObject.getValue("type").jsonPrimitive.content)
        transport.emit(ServerEvent.LeaseEvent(LeaseState("acquired", 3000, 500)))
        testScheduler.runCurrent()
        acquireJob.join()
        assertEquals(SessionPhase.LEASED, session.state.value.phase)
        assertTrue(transport.sent.any { it.jsonObject.getValue("type").jsonPrimitive.content == "control" })

        session.close()
    }

    private class FakeTransport : RobotTransport {
        override val incoming = Channel<ServerEvent>(Channel.UNLIMITED)
        val sent = mutableListOf<String>()

        override suspend fun connect(bearerToken: String?) = Unit

        override suspend fun send(text: String) {
            sent.add(text)
        }

        override suspend fun close(code: Int, reason: String) {
            incoming.close()
        }

        fun emit(event: ServerEvent) {
            incoming.trySend(event)
        }
    }
}
