// SPDX-License-Identifier: Apache-2.0

package com.matrixx.diagnostics.ui

import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.android.axion.compose.preferences.LocalPreferencePosition
import com.android.axion.compose.preferences.PreferenceIcon
import com.android.axion.compose.preferences.preferenceShape
import com.matrixx.diagnostics.R
import com.matrixx.diagnostics.data.VibrationControls
import com.matrixx.diagnostics.data.VibrationStrength
import java.text.NumberFormat
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VibrationSlider(strength: VibrationStrength, enabled: Boolean, onChange: (Int) -> Unit) {
    val context = LocalContext.current
    val vibrator = remember(context) { context.getSystemService(Vibrator::class.java) }
    val hasAmplitudeControl = remember(vibrator) { vibrator?.hasAmplitudeControl() == true }
    val touchAttributes = remember { VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH) }
    var value by remember(strength) { mutableIntStateOf(strength.quarters) }
    LaunchedEffect(strength, enabled) { if (enabled) value = strength.quarters }
    var lastPreview by remember { mutableLongStateOf(0L) }
    val title = stringResource(R.string.device_vibration_strength)
    val locale = LocalConfiguration.current.locales[0]
    val label = remember(locale) { NumberFormat.getNumberInstance(locale) }.format(value / 4.0)
    val colors = MaterialTheme.colorScheme

    Surface(shape = preferenceShape(LocalPreferencePosition.current), color = colors.surfaceBright) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PreferenceIcon(
                    icon = Icons.Default.Vibration,
                    tint = colors.onSecondaryContainer,
                    backgroundColor = colors.secondaryContainer,
                    contentAlpha = if (enabled) 1f else 0.38f
                )
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium
                )
                Surface(shape = CircleShape, color = colors.secondaryContainer) {
                    Text(
                        text = stringResource(R.string.device_vibration_level, label),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSecondaryContainer
                    )
                }
            }
            Slider(
                value = value.toFloat(),
                valueRange = VibrationControls.MIN.toFloat()..VibrationControls.MAX.toFloat(),
                steps = (VibrationControls.MAX - VibrationControls.MIN) / strength.step - 1,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp)
                    .semantics { contentDescription = title },
                onValueChange = { candidate ->
                    val next = ((candidate - VibrationControls.MIN) / strength.step).roundToInt() *
                        strength.step + VibrationControls.MIN
                    if (next != value) {
                        value = next
                        val time = SystemClock.elapsedRealtime()
                        if (time - lastPreview >= 45) {
                            lastPreview = time
                            val fraction = (next - VibrationControls.MIN) /
                                (VibrationControls.MAX - VibrationControls.MIN).toFloat()
                            val duration = if (hasAmplitudeControl) 18L else 10L + (20 * fraction).roundToInt()
                            val amplitude = if (hasAmplitudeControl) {
                                (85 + 170 * fraction).roundToInt()
                            } else {
                                VibrationEffect.DEFAULT_AMPLITUDE
                            }
                            vibrator?.vibrate(VibrationEffect.createOneShot(duration, amplitude), touchAttributes)
                        }
                    }
                },
                onValueChangeFinished = { if (value != strength.quarters) onChange(value) },
                thumb = {
                    Surface(
                        modifier = Modifier.size(22.dp),
                        shape = CircleShape,
                        color = if (enabled) colors.primary else colors.outline,
                        border = BorderStroke(2.dp, colors.surfaceBright),
                        shadowElevation = 2.dp
                    ) {}
                }
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), Arrangement.SpaceBetween) {
                Text("1", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                Text("3", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
        }
    }
}
