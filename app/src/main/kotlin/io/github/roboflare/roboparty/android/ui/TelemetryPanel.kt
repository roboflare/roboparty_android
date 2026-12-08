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
import androidx.compose.ui.unit.dp
import roboparty.client.TelemetrySnapshot

@Composable
fun TelemetryPanel(telemetry: TelemetrySnapshot, modifier: Modifier = Modifier) {
    Card(modifier = modifier) {
        Column(Modifier.padding(12.dp)) {
            Text("遥测", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text("摘要：${TelemetryFormatting.summary(telemetry)}")
            TelemetryFormatting.voltage(telemetry)?.let { Text("电压：$it") }
            TelemetryFormatting.quaternion(telemetry)?.let { Text("IMU quat：$it") }
        }
    }
}
