package io.github.roboflare.roboparty.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.roboflare.roboparty.android.R
import io.github.roboflare.roboparty.android.UiActions
import io.github.roboflare.roboparty.android.UiState
import io.github.roboflare.roboparty.android.ui.theme.FlareOrange
import roboparty.client.SessionPhase
import roboparty.protocol.Direction
import roboparty.protocol.GameButton
import roboparty.protocol.ProtoButton
import roboparty.protocol.TransportKind

private fun Modifier.description(text: String): Modifier = semantics { contentDescription = text }

@Composable
fun ControlScreen(state: UiState, actions: UiActions) {
    var showStopConfirm by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    // Positional: (value, steps, valueRange) — the named parameters are not public in 1.5.
    val ltSlider = rememberSliderState(0f, 0, -1f..0f)
    val rtSlider = rememberSliderState(0f, 0, -1f..0f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card {
            Column(Modifier.padding(12.dp)) {
                Text(stringResource(R.string.status, state.phase.name), style = MaterialTheme.typography.titleMedium)
                state.phaseDetail?.let { Text(it) }
                Text(stringResource(R.string.protocol_version, state.protocolVersion?.toString() ?: stringResource(R.string.unknown)))
                Text(stringResource(R.string.capabilities, state.features.joinToString().ifBlank { stringResource(R.string.none_short) }))
                val leaseTtl = state.leaseTtlMs?.let { stringResource(R.string.lease_ttl, it) }.orEmpty()
                Text(stringResource(R.string.lease, state.leaseStatus ?: stringResource(R.string.none_short), leaseTtl))
                state.lastError?.let { Text(stringResource(R.string.error, it), color = MaterialTheme.colorScheme.error) }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = actions.onConnect,
                modifier = Modifier.weight(1f).description(stringResource(R.string.connect)),
            ) { Text(stringResource(R.string.connect)) }
            if (state.phase == SessionPhase.LEASED) {
                OutlinedButton(
                    onClick = actions.onRelease,
                    modifier = Modifier.weight(1f).description(stringResource(R.string.release_control)),
                ) { Text(stringResource(R.string.release_control)) }
            } else if (state.phase != SessionPhase.ERROR) {
                Button(
                    onClick = actions.onAcquire,
                    modifier = Modifier.weight(1f).description(stringResource(R.string.acquire_control)),
                ) { Text(stringResource(R.string.acquire_control)) }
            }
        }

        if (state.phase == SessionPhase.ERROR) {
            Text(stringResource(R.string.session_error_hint), color = MaterialTheme.colorScheme.error)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = actions.onEnable,
                modifier = Modifier.weight(1f).description(stringResource(R.string.enable_sequence)),
            ) { Text(stringResource(R.string.enable_sequence)) }
            OutlinedButton(
                onClick = actions.onClearStop,
                modifier = Modifier.weight(1f).description(stringResource(R.string.clear_estop)),
            ) { Text(stringResource(R.string.clear_estop)) }
            Button(
                onClick = { showStopConfirm = true },
                colors = ButtonDefaults.buttonColors(containerColor = FlareOrange),
                modifier = Modifier.weight(1f).description(stringResource(R.string.estop)),
            ) { Text(stringResource(R.string.estop)) }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Joystick { x, y -> actions.onJoystick(x, y) }
            Spacer(Modifier.padding(8.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.trigger_lt, "%.2f".format(ltSlider.value)))
                Slider(
                    state = ltSlider,
                    onValueChange = { value ->
                        ltSlider.value = value
                        actions.onTrigger(ltSlider.value, rtSlider.value)
                    },
                )
                Text(stringResource(R.string.trigger_rt, "%.2f".format(rtSlider.value)))
                Slider(
                    state = rtSlider,
                    onValueChange = { value ->
                        rtSlider.value = value
                        actions.onTrigger(ltSlider.value, rtSlider.value)
                    },
                )
            }
        }

        DPad(state, actions)
        DirectionPad(actions)
        ButtonGrid(state, actions)

        if (state.transport == TransportKind.PROTO) {
            ProtoActions(state, actions) { showResetConfirm = true }
        }

        state.skillSentRequestId?.let {
            Text(stringResource(R.string.skill_sent, it), color = MaterialTheme.colorScheme.primary)
        }

        TelemetryPanel(state.telemetry)
        OutlinedButton(
            onClick = actions.onExportTelemetry,
            modifier = Modifier.fillMaxWidth().description(stringResource(R.string.telemetry_export, state.telemetryFrames.size)),
        ) { Text(stringResource(R.string.telemetry_export, state.telemetryFrames.size)) }

        state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }

    if (showStopConfirm) {
        AlertDialog(
            onDismissRequest = { showStopConfirm = false },
            title = { Text(stringResource(R.string.stop_confirm_title)) },
            text = { Text(stringResource(R.string.stop_confirm_text)) },
            confirmButton = {
                TextButton(onClick = {
                    showStopConfirm = false
                    actions.onStop()
                }) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showStopConfirm = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text(stringResource(R.string.reset_confirm_title)) },
            text = { Text(stringResource(R.string.reset_confirm_text)) },
            confirmButton = {
                TextButton(onClick = {
                    showResetConfirm = false
                    actions.onReset()
                }) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun ProtoActions(state: UiState, actions: UiActions, onRequestReset: () -> Unit) {
    Text(stringResource(R.string.policy_label), style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(
        value = state.policyName,
        onValueChange = actions.onPolicyNameChange,
        label = { Text(stringResource(R.string.policy_label)) },
        modifier = Modifier.fillMaxWidth(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = actions.onPolicyStart,
            modifier = Modifier.weight(1f).description(stringResource(R.string.policy_start)),
        ) { Text(stringResource(R.string.policy_start)) }
        OutlinedButton(
            onClick = actions.onPolicyStop,
            modifier = Modifier.weight(1f).description(stringResource(R.string.policy_stop)),
        ) { Text(stringResource(R.string.policy_stop)) }
    }
    OutlinedButton(
        onClick = onRequestReset,
        modifier = Modifier.fillMaxWidth().description(stringResource(R.string.reset)),
    ) { Text(stringResource(R.string.reset)) }

    OutlinedTextField(
        value = state.skillActionId,
        onValueChange = actions.onSkillActionIdChange,
        label = { Text(stringResource(R.string.skill_action_label)) },
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedButton(
        onClick = actions.onSkillAction,
        modifier = Modifier.fillMaxWidth().description(stringResource(R.string.skill_action_send)),
    ) { Text(stringResource(R.string.skill_action_send)) }

    Text(stringResource(R.string.extra_buttons), style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ProtoButton.entries.forEach { button ->
            val pressed = button in state.input.protoButtons
            OutlinedButton(
                onClick = { actions.onProtoButton(button, !pressed) },
                modifier = Modifier
                    .weight(1f)
                    .description(stringResource(R.string.proto_button, button.name)),
            ) { Text(button.name) }
        }
    }
}

@Composable
private fun DirectionPad(actions: UiActions) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.direction_title), style = MaterialTheme.typography.titleMedium)
        Button(
            onClick = { actions.onDirection(Direction.FORWARD) },
            modifier = Modifier.description(stringResource(R.string.direction_forward)),
        ) { Text(stringResource(R.string.direction_forward)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { actions.onDirection(Direction.LEFT) },
                modifier = Modifier.description(stringResource(R.string.direction_left)),
            ) { Text(stringResource(R.string.direction_left)) }
            OutlinedButton(
                onClick = { actions.onDirection(Direction.STOP) },
                modifier = Modifier.description(stringResource(R.string.direction_stop)),
            ) { Text(stringResource(R.string.direction_stop)) }
            Button(
                onClick = { actions.onDirection(Direction.RIGHT) },
                modifier = Modifier.description(stringResource(R.string.direction_right)),
            ) { Text(stringResource(R.string.direction_right)) }
        }
        Button(
            onClick = { actions.onDirection(Direction.BACK) },
            modifier = Modifier.description(stringResource(R.string.direction_back)),
        ) { Text(stringResource(R.string.direction_back)) }
    }
}

@Composable
private fun DPad(state: UiState, actions: UiActions) {
    fun toggle(button: GameButton) {
        actions.onButton(button, button !in state.input.buttons)
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Button(
            onClick = { toggle(GameButton.DPAD_UP) },
            modifier = Modifier.description(stringResource(R.string.dpad_up)),
        ) { Text("↑") }
        Row {
            Button(
                onClick = { toggle(GameButton.DPAD_LEFT) },
                modifier = Modifier.description(stringResource(R.string.dpad_left)),
            ) { Text("←") }
            Spacer(Modifier.padding(4.dp))
            Button(
                onClick = { toggle(GameButton.DPAD_DOWN) },
                modifier = Modifier.description(stringResource(R.string.dpad_down)),
            ) { Text("↓") }
            Spacer(Modifier.padding(4.dp))
            Button(
                onClick = { toggle(GameButton.DPAD_RIGHT) },
                modifier = Modifier.description(stringResource(R.string.dpad_right)),
            ) { Text("→") }
        }
    }
}

@Composable
private fun ButtonGrid(state: UiState, actions: UiActions) {
    val buttons = listOf(
        GameButton.A, GameButton.B, GameButton.X, GameButton.Y,
        GameButton.LB, GameButton.RB, GameButton.LT, GameButton.RT,
    )
    Column {
        Text(stringResource(R.string.buttons_title), style = MaterialTheme.typography.titleMedium)
        buttons.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { button ->
                    val pressed = button in state.input.buttons
                    OutlinedButton(
                        onClick = { actions.onButton(button, !pressed) },
                        modifier = Modifier
                            .weight(1f)
                            .description(stringResource(R.string.game_button, button.name)),
                    ) { Text(button.name) }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
