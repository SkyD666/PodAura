package com.skyd.podaura.ui.component.dialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.skyd.compone.component.ComponeIconButton
import com.skyd.compone.component.dialog.ComponeDialog
import com.skyd.fundation.ext.format
import com.skyd.podaura.ext.put
import com.skyd.podaura.model.preference.appearance.read.ReadLineHeightPreference
import com.skyd.podaura.model.preference.appearance.read.ReadTextSizePreference
import com.skyd.podaura.model.preference.dataStore
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.close
import podaura.shared.generated.resources.read_screen_line_spacing
import podaura.shared.generated.resources.read_screen_text_settings
import podaura.shared.generated.resources.read_screen_text_size
import podaura.shared.generated.resources.reset
import kotlin.math.roundToInt

@Composable
internal fun ReadTextSettingsDialog(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    onTextSizePreview: (Float) -> Unit = {},
) {
    // Pending preference writes must survive closing the dialog.
    val scope = rememberCoroutineScope()
    if (!visible) return

    var draftTextSize by remember { mutableStateOf<Float?>(null) }
    var draftLineHeight by remember { mutableStateOf<Float?>(null) }
    val textSize = draftTextSize ?: ReadTextSizePreference.size
    val lineHeight = draftLineHeight ?: ReadLineHeightPreference.multiplier

    fun previewTextSize(value: Float) {
        draftTextSize = value
        onTextSizePreview(value)
    }

    fun save(key: Preferences.Key<Float>, value: Float?) {
        if (value == null) return
        scope.launch { dataStore.put(key = key, value = value) }
    }

    ComponeDialog(
        onDismissRequest = onDismissRequest,
        icon = null,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(Res.string.read_screen_text_settings),
                    modifier = Modifier.weight(1f),
                )
                ComponeIconButton(
                    onClick = {
                        previewTextSize(ReadTextSizePreference.default)
                        draftLineHeight = ReadLineHeightPreference.default
                        scope.launch {
                            dataStore.edit { preferences ->
                                preferences.remove(ReadTextSizePreference.key)
                                preferences.remove(ReadLineHeightPreference.key)
                            }
                        }
                    },
                    imageVector = Icons.Outlined.Restore,
                    contentDescription = stringResource(Res.string.reset),
                )
            }
        },
        text = {
            Column {
                ReadTextSlider(
                    label = stringResource(Res.string.read_screen_text_size),
                    displayValue = "${textSize.format(1)} sp",
                    value = textSize,
                    trackRange = ReadTextSizePreference.range,
                    showTicks = false,
                    onValueChange = ::previewTextSize,
                    onValueChangeFinished = {
                        save(
                            key = ReadTextSizePreference.key,
                            value = draftTextSize
                        )
                    },
                )
                Spacer(Modifier.height(12.dp))
                ReadTextSlider(
                    label = stringResource(Res.string.read_screen_line_spacing),
                    displayValue = "${lineHeight.format(1)}×",
                    value = lineHeight,
                    trackRange = ReadLineHeightPreference.range,
                    onValueChange = { draftLineHeight = it },
                    onValueChangeFinished = {
                        save(
                            key = ReadLineHeightPreference.key,
                            value = draftLineHeight
                        )
                    },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(Res.string.close))
            }
        },
    )
}

@Composable
private fun ReadTextSlider(
    label: String,
    displayValue: String,
    value: Float,
    trackRange: ClosedFloatingPointRange<Float>,
    showTicks: Boolean = true,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium
        )
        Text(text = displayValue, style = MaterialTheme.typography.titleMedium)
    }
    val steps = ((trackRange.endInclusive - trackRange.start) * 10).roundToInt() - 1
    val sliderState = remember(steps, trackRange) {
        SliderState(
            value = value,
            steps = steps,
            trackRange = trackRange,
        )
    }
    sliderState.value = value
    Slider(
        state = sliderState,
        modifier = Modifier.semantics {
            contentDescription = label
            stateDescription = displayValue
        },
        onValueChange = { onValueChange((it * 10).roundToInt() / 10f) },
        onValueChangeFinished = onValueChangeFinished,
        track = { state ->
            if (showTicks) {
                SliderDefaults.Track(sliderState = state)
            } else {
                SliderDefaults.Track(sliderState = state, drawTick = { _, _ -> })
            }
        },
    )
}
