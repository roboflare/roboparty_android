package io.github.roboflare.roboparty.android.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.roboflare.roboparty.android.AppScreen
import io.github.roboflare.roboparty.android.R
import io.github.roboflare.roboparty.android.UiActions
import io.github.roboflare.roboparty.android.UiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoboPartyScreen(state: UiState, actions: UiActions) {
    val context = LocalContext.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_title)) },
                actions = {
                    TextButton(onClick = actions.onShowPair) { Text(stringResource(R.string.action_pair)) }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding)) {
            if (state.updateAvailable) {
                val url = state.updateUrl
                if (url != null) {
                    Card(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                        Row(modifier = Modifier.padding(12.dp)) {
                            Text(
                                stringResource(
                                    R.string.update_available,
                                    state.updateVersion.orEmpty(),
                                ),
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                },
                            ) { Text(stringResource(R.string.update_open)) }
                        }
                    }
                }
            }

            if (state.screen == AppScreen.PAIR || state.paired == null) {
                PairScreen(state, actions)
            } else {
                ControlScreen(state, actions)
            }
        }
    }
}
