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
import androidx.compose.ui.unit.dp
import io.github.roboflare.roboparty.android.UiActions
import io.github.roboflare.roboparty.android.UiState
import io.github.roboflare.roboparty.android.ui.theme.FlareOrange
import roboparty.client.SessionPhase
import roboparty.protocol.Direction
import roboparty.protocol.GameButton

@Composable
fun ControlScreen(state: UiState, actions: UiActions) {
    var showStopConfirm by remember { mutableStateOf(false) }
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
                Text("状态：${state.phase.name}", style = MaterialTheme.typography.titleMedium)
                state.phaseDetail?.let { Text(it) }
                Text("协议版本：${state.protocolVersion ?: "未知"}")
                Text("能力：${state.features.joinToString().ifBlank { "无" }}")
                Text(
                    "租约：${state.leaseStatus ?: "无"}" +
                        (state.leaseTtlMs?.let { " · TTL ${it}ms" } ?: "")
                )
                state.lastError?.let { Text("错误：$it", color = MaterialTheme.colorScheme.error) }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = actions.onConnect, modifier = Modifier.weight(1f)) { Text("连接") }
            if (state.phase == SessionPhase.LEASED) {
                OutlinedButton(onClick = actions.onRelease, modifier = Modifier.weight(1f)) { Text("释放控制") }
            } else if (state.phase != SessionPhase.ERROR) {
                Button(onClick = actions.onAcquire, modifier = Modifier.weight(1f)) { Text("获取控制") }
            }
        }

        if (state.phase == SessionPhase.ERROR) {
            // ERROR is terminal for this session: acquiring again would only fail, so point
            // the operator at the reconnect button instead.
            Text("会话已断开，请点击「连接」重新建立会话。", color = MaterialTheme.colorScheme.error)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = actions.onEnable, modifier = Modifier.weight(1f)) { Text("使能 X-A-B") }
            OutlinedButton(
                onClick = actions.onClearStop,
                modifier = Modifier.weight(1f),
            ) { Text("清除急停") }
            Button(
                onClick = { showStopConfirm = true },
                colors = ButtonDefaults.buttonColors(containerColor = FlareOrange),
                modifier = Modifier.weight(1f),
            ) { Text("急停") }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Joystick { x, y -> actions.onJoystick(x, y) }
            Spacer(Modifier.padding(8.dp))
            Column(Modifier.weight(1f)) {
                Text("LT / yaw: ${"%.2f".format(ltSlider.value)}")
                Slider(
                    state = ltSlider,
                    onValueChange = { value ->
                        ltSlider.value = value
                        actions.onTrigger(ltSlider.value, rtSlider.value)
                    },
                )
                Text("RT / yaw: ${"%.2f".format(rtSlider.value)}")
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
        TelemetryPanel(state.telemetry)
        OutlinedButton(
            onClick = actions.onExportTelemetry,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("导出遥测（${state.telemetryFrames.size} 帧）") }

        state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }

    if (showStopConfirm) {
        AlertDialog(
            onDismissRequest = { showStopConfirm = false },
            title = { Text("确认急停？") },
            text = { Text("服务端只确认软件停止，不代表电机断电或物理急停。") },
            confirmButton = {
                TextButton(onClick = {
                    showStopConfirm = false
                    actions.onStop()
                }) { Text("确认") }
            },
            dismissButton = {
                TextButton(onClick = { showStopConfirm = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun DirectionPad(actions: UiActions) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("方向指令（保持，直到改变或点停）", style = MaterialTheme.typography.titleMedium)
        Button(onClick = { actions.onDirection(Direction.FORWARD) }) { Text("前进") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { actions.onDirection(Direction.LEFT) }) { Text("左") }
            OutlinedButton(onClick = { actions.onDirection(Direction.STOP) }) { Text("停") }
            Button(onClick = { actions.onDirection(Direction.RIGHT) }) { Text("右") }
        }
        Button(onClick = { actions.onDirection(Direction.BACK) }) { Text("后退") }
    }
}

@Composable
private fun DPad(state: UiState, actions: UiActions) {
    fun toggle(button: GameButton) {
        actions.onButton(button, button !in state.input.buttons)
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Button(onClick = { toggle(GameButton.DPAD_UP) }) { Text("↑") }
        Row {
            Button(onClick = { toggle(GameButton.DPAD_LEFT) }) { Text("←") }
            Spacer(Modifier.padding(4.dp))
            Button(onClick = { toggle(GameButton.DPAD_DOWN) }) { Text("↓") }
            Spacer(Modifier.padding(4.dp))
            Button(onClick = { toggle(GameButton.DPAD_RIGHT) }) { Text("→") }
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
        Text("按钮", style = MaterialTheme.typography.titleMedium)
        buttons.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { button ->
                    val pressed = button in state.input.buttons
                    OutlinedButton(
                        onClick = { actions.onButton(button, !pressed) },
                        modifier = Modifier.weight(1f),
                    ) { Text(button.name) }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
