package io.github.roboflare.roboparty.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.roboflare.roboparty.android.R
import io.github.roboflare.roboparty.android.ui.theme.FlareOrange

private fun Modifier.description(text: String): Modifier = semantics { contentDescription = text }

@Composable
fun Joystick(
    modifier: Modifier = Modifier,
    onChange: (x: Float, y: Float) -> Unit,
) {
    var offset by remember { mutableStateOf(Offset.Zero) }
    val trackColor = MaterialTheme.colorScheme.surface
    val thumbColor = FlareOrange

    BoxWithConstraints(
        modifier = modifier
            .size(200.dp)
            .clip(CircleShape)
            .background(trackColor)
            .description(stringResource(R.string.joystick)),
        contentAlignment = Alignment.Center,
    ) {
        val radius = with(LocalDensity.current) {
            maxWidth.coerceAtMost(maxHeight).toPx() / 2f - 28.dp.toPx()
        }

        Canvas(modifier = Modifier.size(200.dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            drawCircle(color = trackColor, radius = size.minDimension / 2f)
            drawLine(
                color = thumbColor.copy(alpha = 0.25f),
                start = center,
                end = center + offset,
                strokeWidth = 6f,
            )
            drawCircle(color = thumbColor, radius = 28f, center = center + offset)
        }

        Box(
            modifier = Modifier
                .size(200.dp)
                .pointerInput(radius) {
                    detectDragGestures(
                        onDragEnd = {
                            offset = Offset.Zero
                            onChange(0f, 0f)
                        },
                        onDragCancel = {
                            // A cancelled gesture must not leave the last non-zero input latched.
                            offset = Offset.Zero
                            onChange(0f, 0f)
                        },
                    ) { _, drag ->
                        val next = offset + drag
                        val distance = next.getDistance()
                        val limited = if (distance > radius) next / distance * radius else next
                        offset = limited
                        onChange(limited.x / radius, -limited.y / radius)
                    }
                },
        )
    }
}
