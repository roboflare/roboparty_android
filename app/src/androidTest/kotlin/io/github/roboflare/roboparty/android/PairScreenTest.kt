package io.github.roboflare.roboparty.android

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.roboflare.roboparty.android.ui.PairScreen
import io.github.roboflare.roboparty.android.ui.theme.RoboPartyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import roboparty.client.PairedRobot
import roboparty.protocol.TransportKind

/** Compose smoke test for the pairing screen and the "clear credentials" affordance. */
@RunWith(AndroidJUnit4::class)
class PairScreenTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun rendersPairingFormAndClearsCredentials() {
        var cleared = 0
        compose.setContent {
            RoboPartyTheme {
                PairScreen(
                    state = UiState(),
                    actions = noopActions(onClearCredentials = { cleared++ }),
                )
            }
        }

        compose.onNodeWithText(label(R.string.pairing_uri)).assertExists()
        compose.onNodeWithText(label(R.string.pair_save)).assertExists()
        compose.onNodeWithText(label(R.string.clear_credentials)).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, cleared)
    }

    @Test
    fun exposesTransportSelection() {
        var selected: TransportKind? = null
        compose.setContent {
            RoboPartyTheme {
                PairScreen(
                    state = UiState(),
                    actions = noopActions(onTransportChange = { selected = it }),
                )
            }
        }

        compose.onNodeWithText(label(R.string.transport_label)).assertExists()
        compose.onNodeWithText(label(R.string.transport_proto)).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(TransportKind.PROTO, selected)
    }

    @Test
    fun showsThePairedRobotSummary() {
        compose.setContent {
            RoboPartyTheme {
                PairScreen(
                    state = UiState(paired = pairedRobot()),
                    actions = noopActions(),
                )
            }
        }

        compose.onNodeWithText(label(R.string.connect_control)).assertExists()
    }

    private fun label(id: Int, vararg args: Any): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    private fun pairedRobot() = PairedRobot(
        host = "10.0.0.5",
        port = 9100,
        serial = "SN-SMOKE",
        softwareSn = "SW-SMOKE",
        tlsSpkiSha256 = "a".repeat(64),
        deviceSpkiSha256 = "b".repeat(64),
        appKeyId = "key-smoke",
        replaced = emptyList(),
    )

    private fun noopActions(
        onClearCredentials: () -> Unit = {},
        onTransportChange: (TransportKind) -> Unit = {},
    ): UiActions = UiActions(
        onPairingUriChange = {},
        onHostChange = {},
        onPortChange = {},
        onServiceTokenChange = {},
        onTransportChange = onTransportChange,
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
        onButton = { _, _ -> },
        onProtoButton = { _, _ -> },
        onPolicyStart = {},
        onPolicyStop = {},
        onReset = {},
        onSkillAction = {},
        onDirection = {},
        onShowPair = {},
        onClearCredentials = onClearCredentials,
        onExportTelemetry = {},
        onExportHandled = {},
    )
}
