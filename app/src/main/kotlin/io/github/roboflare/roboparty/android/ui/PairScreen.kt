package io.github.roboflare.roboparty.android.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.roboflare.roboparty.android.UiActions
import io.github.roboflare.roboparty.android.UiState

@Composable
fun PairScreen(state: UiState, actions: UiActions) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text("连接 roboto origin", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            "仅支持 WiFi/WSS 控制。请在机器人上执行 rp-server-pair code，并将生成的 roboparty://pair URI 粘贴到下方。",
            style = MaterialTheme.typography.bodyMedium,
        )

        state.message?.let { message ->
            Spacer(Modifier.height(12.dp))
            Card {
                Text(message, modifier = Modifier.padding(12.dp))
            }
        }

        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = state.pairingUri,
            onValueChange = actions.onPairingUriChange,
            label = { Text("配对 URI") },
            minLines = 3,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(12.dp))
        Row {
            OutlinedTextField(
                value = state.host,
                onValueChange = actions.onHostChange,
                label = { Text("机器人地址") },
                modifier = Modifier.weight(2f),
            )
            Spacer(Modifier.padding(4.dp))
            OutlinedTextField(
                value = state.port,
                onValueChange = actions.onPortChange,
                label = { Text("端口") },
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(12.dp))
        val tokenState = rememberTextFieldState(state.serviceToken)
        LaunchedEffect(tokenState) {
            snapshotFlow { tokenState.text.toString() }
                .collect(actions.onServiceTokenChange)
        }
        OutlinedSecureTextField(
            state = tokenState,
            label = { Text("服务 Token（可选，仅开发调试）") },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(16.dp))
        Button(
            onClick = actions.onPair,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (state.busy) "处理中..." else "配对并保存")
        }

        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = actions.onClearCredentials,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("清除凭据并重新配对")
        }

        if (state.paired != null) {
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = actions.onConnect,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("连接 Control")
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "已配对：${state.paired.serial ?: state.paired.host} · TLS pin ${state.paired.tlsSpkiSha256.take(12)}...",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
