package com.ikykalok.notype.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ikykalok.notype.audio.WaveformMath
import com.ikykalok.notype.ui.theme.NotypeAmber
import com.ikykalok.notype.ui.theme.NotypeColors
import kotlinx.coroutines.delay
import kotlin.math.sin

object NotypeWaveformBars {
    enum class State { READY, RECORDING, PROCESSING }
}

@Composable
fun NotypeWaveformBars(
    state: NotypeWaveformBars.State,
    level: Float,
    modifier: Modifier = Modifier,
    barColor: Color? = null,
    barWidth: Dp = 4.dp,
    barSpacing: Dp = 4.dp,
    maxBarHeight: Dp = 28.dp
) {
    var tickMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(state) {
        if (state == NotypeWaveformBars.State.RECORDING || state == NotypeWaveformBars.State.PROCESSING) {
            while (true) {
                tickMillis = System.currentTimeMillis()
                delay(45L)
            }
        }
    }

    val resolvedColor = barColor ?: when (state) {
        NotypeWaveformBars.State.RECORDING -> NotypeColors.Red
        NotypeWaveformBars.State.PROCESSING -> NotypeAmber
        NotypeWaveformBars.State.READY -> MaterialTheme.colorScheme.primary
    }

    val momentSec = tickMillis / 1000.0
    Row(
        modifier = modifier.height(maxBarHeight),
        horizontalArrangement = Arrangement.spacedBy(barSpacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 0 until 5) {
            val fraction = when (state) {
                NotypeWaveformBars.State.RECORDING -> WaveformMath.barAmplitude(
                    rawLevel = level,
                    multiplier = WaveformMath.BAR_MULTIPLIERS[i],
                    index = i,
                    pulseTimeSeconds = momentSec
                )
                NotypeWaveformBars.State.PROCESSING -> {
                    (0.25 + 0.60 * (0.5 + 0.5 * sin(momentSec * 7.0 - i * 0.9))).toFloat()
                }
                NotypeWaveformBars.State.READY -> WaveformMath.REST_HEIGHTS[i]
            }.coerceIn(0.12f, 1.0f)

            Box(
                modifier = Modifier
                    .width(barWidth)
                    .height(maxBarHeight * fraction)
                    .clip(RoundedCornerShape(50))
                    .background(resolvedColor)
            )
        }
    }
}
