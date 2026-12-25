package com.skyd.podaura.ui.player.port

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skyd.podaura.ui.player.PlayerProgress
import com.skyd.podaura.ui.player.land.controller.bar.toDurationString
import kotlinx.coroutines.flow.Flow


@Composable
internal fun PlayerProgressBar(
    progress: Flow<PlayerProgress>,
    initialProgress: PlayerProgress,
    isSeeking: Boolean,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val currentProgress by progress.collectAsStateWithLifecycle(initialProgress)
    ProgressBar(
        progress = currentProgress,
        isSeeking = isSeeking,
        onSeekTo = onSeekTo,
        modifier = modifier,
        enabled = enabled,
    )
}

@Composable
private fun ProgressBar(
    progress: PlayerProgress,
    isSeeking: Boolean,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val trackRange = 0f..progress.duration.toFloat().coerceAtLeast(1f)
    val sliderState = rememberSaveable(
        trackRange.start,
        trackRange.endInclusive,
        saver = SliderState.Saver(steps = 0, trackRange = trackRange),
    ) {
        SliderState(
            value = progress.position.toFloat(),
            trackRange = trackRange,
        )
    }

    var valueIsChanging by rememberSaveable { mutableStateOf(false) }
    if (!valueIsChanging && !isSeeking && sliderState.value != progress.position.toFloat()) {
        sliderState.value = progress.position.toFloat()
    }
    Column(modifier = modifier) {
        Slider(
            state = sliderState,
            modifier = Modifier.fillMaxWidth(1f),
            onValueChange = {
                valueIsChanging = true
                sliderState.value = it
            },
            onValueChangeFinished = {
                onSeekTo(sliderState.value.toLong())
                valueIsChanging = false
            },
            colors = SliderDefaults.colors(),
            enabled = enabled,
        )
        Spacer(modifier = Modifier.height(3.dp))
        Row(modifier = Modifier.padding(horizontal = 3.dp)) {
            Text(
                text = progress.position.toDurationString(),
                style = MaterialTheme.typography.labelLarge,
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = progress.duration.toDurationString(),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}
