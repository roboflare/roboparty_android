package io.github.roboflare.roboparty.android.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.roboflare.roboparty.android.AppScreen
import io.github.roboflare.roboparty.android.UiActions
import io.github.roboflare.roboparty.android.UiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoboPartyScreen(state: UiState, actions: UiActions) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("RoboParty · roboto origin") },
                actions = {
                    TextButton(onClick = actions.onShowPair) { Text("配对") }
                },
            )
        },
    ) { padding ->
        if (state.screen == AppScreen.PAIR || state.paired == null) {
            Column(modifier = Modifier.padding(padding)) {
                PairScreen(state, actions)
            }
        } else {
            Column(modifier = Modifier.padding(padding)) {
                ControlScreen(state, actions)
            }
        }
    }
}
