package io.github.roboflare.roboparty.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import dagger.hilt.android.AndroidEntryPoint
import io.github.roboflare.roboparty.android.ui.RoboPartyScreen
import io.github.roboflare.roboparty.android.ui.theme.RoboPartyTheme

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.data?.toString()?.let(viewModel::onPairingUri)
        setContent {
            RoboPartyTheme {
                val state by viewModel.uiState.collectAsState()
                RoboPartyScreen(state = state, actions = viewModel.actions())
            }
        }
    }

    override fun onStop() {
        viewModel.onBackground()
        super.onStop()
    }

    override fun onDestroy() {
        viewModel.close()
        super.onDestroy()
    }
}
