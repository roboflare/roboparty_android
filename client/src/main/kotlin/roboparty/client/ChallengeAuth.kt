package roboparty.client

import roboparty.protocol.AuthRequestMessage
import roboparty.protocol.Challenge
import roboparty.protocol.ChallengeResponseMessage
import roboparty.protocol.JsonMessages

object ChallengeAuth {
    fun authRequest(appKeyId: String): String =
        JsonMessages.encode(AuthRequestMessage(device_id = appKeyId))

    fun challengeResponse(appKeyId: String, challenge: Challenge, appKey: AppKeyProvider): String {
        val signature = appKey.sign("$appKeyId:${challenge.challenge_code}")
        return JsonMessages.encode(
            ChallengeResponseMessage(
                device_id = appKeyId,
                signature = signature,
            )
        )
    }
}
