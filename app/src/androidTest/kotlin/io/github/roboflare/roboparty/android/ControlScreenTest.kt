package io.github.roboflare.roboparty.android

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.roboflare.roboparty.android.ui.ControlScreen
import io.github.roboflare.roboparty.android.ui.theme.RoboPartyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import roboparty.protocol.Direction
import roboparty.protocol.GameButton
import roboparty.protocol.ProtoButton
import roboparty.protocol.TransportKind

@RunWith(AndroidJUnit4::class)
class ControlScreenTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun jsonModeHidesProtoOnlyControls() {
        compose.setContent {
            RoboPartyTheme {
                ControlScreen(state = UiState(), actions = noopActions())
            }
        }

        compose.onNodeWithText("启动策略").assertDoesNotExist()
        compose.onNodeWithText("扩展按钮（仅 Protobuf）").assertDoesNotExist()
        compose.onNodeWithText("急停").assertExists()
    }

    @Test
    fun protoModeExposesPolicySkillAndExtraButtons() {
        var protoButton: Pair<ProtoButton, Boolean>? = null
        compose.setContent {
            RoboPartyTheme {
                ControlScreen(
                    state = UiState(
                        transport = TransportKind.PROTO,
                        skillSentRequestId = "req-42",
                    ),
                    actions = noopActions(onProtoButton = { button, pressed ->
                        protoButton = button to pressed
                    }),
                )
            }
        }

        compose.onNodeWithText("启动策略").performScrollTo().assertExists()
        compose.onNodeWithText("发送动作（仅记录）").performScrollTo().assertExists()
        compose.onNodeWithText("动作已发送：req-42").assertExists()
        compose.onNodeWithText("LS").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(ProtoButton.LS to true, protoButton)
    }

    private fun noopActions(
        onProtoButton: (ProtoButton, Boolean) -> Unit = { _, _ -> },
    ): UiActions = UiActions(
        onPairingUriChange = {},
        onHostChange = {},
        onPortChange = {},
        onServiceTokenChange = {},
        onTransportChange = {},
        onPolicyNameChange = {},
        onSkillActionIdChange = {},
        onPair = {},
        onConnect = {},
        onAcquire = {},
        onRelease = {},
        onEnable = {},
        onStop = {},
        onClearStop = {},
        onJoystick = { _, _ -> },
        onTrigger = { _, _ -> },
        onButton = { _: GameButton, _: Boolean -> },
        onProtoButton = onProtoButton,
        onPolicyStart = {},
        onPolicyStop = {},
        onReset = {},
        onSkillAction = {},
        onDirection = { _: Direction -> },
        onShowPair = {},
        onClearCredentials = {},
        onExportTelemetry = {},
        onExportHandled = {},
    )
}
