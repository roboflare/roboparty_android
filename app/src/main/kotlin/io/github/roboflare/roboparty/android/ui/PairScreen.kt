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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.roboflare.roboparty.android.R
import io.github.roboflare.roboparty.android.UiActions
import io.github.roboflare.roboparty.android.UiState
import roboparty.protocol.TransportKind

@Composable
fun PairScreen(state: UiState, actions: UiActions) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text(stringResource(R.string.pair_title), style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.pair_intro), style = MaterialTheme.typography.bodyMedium)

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
            label = { Text(stringResource(R.string.pairing_uri)) },
            minLines = 3,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(12.dp))
        Row {
            OutlinedTextField(
                value = state.host,
                onValueChange = actions.onHostChange,
                label = { Text(stringResource(R.string.robot_host)) },
                modifier = Modifier.weight(2f),
            )
            Spacer(Modifier.padding(4.dp))
            OutlinedTextField(
                value = state.port,
                onValueChange = actions.onPortChange,
                label = { Text(stringResource(R.string.port)) },
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.transport_label), style = MaterialTheme.typography.labelLarge)
        Row {
            OutlinedButton(
                onClick = { actions.onTransportChange(TransportKind.JSON) },
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.transport_json)) }
            Spacer(Modifier.padding(4.dp))
            OutlinedButton(
                onClick = { actions.onTransportChange(TransportKind.PROTO) },
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.transport_proto)) }
        }

        Spacer(Modifier.height(12.dp))
        val tokenState = rememberTextFieldState(state.serviceToken)
        LaunchedEffect(tokenState) {
            snapshotFlow { tokenState.text.toString() }
                .collect(actions.onServiceTokenChange)
        }
        OutlinedSecureTextField(
            state = tokenState,
            label = { Text(stringResource(R.string.service_token)) },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(16.dp))
        Button(
            onClick = actions.onPair,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(if (state.busy) R.string.pair_busy else R.string.pair_save))
        }

        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = actions.onClearCredentials,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.clear_credentials))
        }

        if (state.paired != null) {
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = actions.onConnect,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.connect_control))
            }
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(
                    R.string.paired_summary,
                    state.paired.serial ?: state.paired.host,
                    state.paired.tlsSpkiSha256.take(12),
                ),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
