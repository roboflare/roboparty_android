package io.github.roboflare.roboparty.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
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
                val actions = viewModel.actions()
                LaunchedEffect(state.exportPayload) {
                    val payload = state.exportPayload ?: return@LaunchedEffect
                    shareTelemetry(payload)
                    viewModel.actions().onExportHandled()
                }
                RoboPartyScreen(state = state, actions = actions)
            }
        }
    }

    private fun shareTelemetry(payload: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "roboparty telemetry")
            putExtra(Intent.EXTRA_TEXT, payload)
        }
        startActivity(Intent.createChooser(intent, "导出遥测"))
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
