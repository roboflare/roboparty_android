package io.github.roboflare.roboparty.android.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.roboflare.roboparty.android.R
import roboparty.client.TelemetrySnapshot

@Composable
fun TelemetryPanel(telemetry: TelemetrySnapshot, modifier: Modifier = Modifier) {
    val summary = TelemetryFormatting.summary(telemetry)
    Card(modifier = modifier) {
        Column(Modifier.padding(12.dp)) {
            Text(stringResource(R.string.telemetry_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            if (summary == "none") {
                Text(stringResource(R.string.telemetry_none))
            } else {
                Text(stringResource(R.string.telemetry_summary, summary))
            }
            TelemetryFormatting.voltage(telemetry)?.let {
                Text(stringResource(R.string.telemetry_voltage, it))
            }
            TelemetryFormatting.quaternion(telemetry)?.let {
                Text(stringResource(R.string.telemetry_quat, it))
            }
        }
    }
}
