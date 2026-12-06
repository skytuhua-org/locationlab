package org.locationlab.androidemulator.controller

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.NoiseProfile
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.SessionState
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaybackControls(
    uiState: ControllerUiState,
    onSelectProfile: (MotionProfile) -> Unit,
    onSensorsEnabledChange: (Boolean) -> Unit,
    onNoiseProfileChange: (NoiseProfile) -> Unit,
    onPlaybackRateStepChange: (Int) -> Unit,
    onStart: () -> Unit,
    onTogglePauseResume: () -> Unit,
    onDriveBack: () -> Unit,
    onRestoreLocation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("playback_controls"),
    ) {
        // Multi-modal Motion Profile selector (Car, Bike, Walking, Running) + automatic Stationary indicator
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("motion_profile_row"),
        ) {
            ControllerUiState.SELECTABLE_MOVING_PROFILES.forEach { profile ->
                val label = SpeedFormatting.profileDisplayName(profile)
                FilterChip(
                    selected = uiState.motionProfile == profile,
                    onClick = { onSelectProfile(profile) },
                    label = { Text(label) },
                    modifier = Modifier
                        .sizeIn(minHeight = 48.dp)
                        .testTag("profile_chip_${profile.name.lowercase()}"),
                )
            }
            if (uiState.isStationaryIndicatorVisible) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier
                        .align(Alignment.CenterVertically)
                        .testTag("stationary_indicator"),
                ) {
                    Text(
                        text = "Stationary",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // Synthetic Sensors switch + Realistic Noise toggle
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Synthetic Sensors", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = uiState.syntheticSensorsEnabled,
                    onCheckedChange = onSensorsEnabledChange,
                    modifier = Modifier.testTag("synthetic_sensors_switch"),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Realistic Noise", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = uiState.noiseProfile == NoiseProfile.REALISTIC_NOISE,
                    onCheckedChange = { realistic ->
                        onNoiseProfileChange(
                            if (realistic) NoiseProfile.REALISTIC_NOISE else NoiseProfile.DETERMINISTIC,
                        )
                    },
                    enabled = uiState.syntheticSensorsEnabled,
                    modifier = Modifier.testTag("realistic_noise_switch"),
                )
            }
        }

        // Current speed in km/h + live remaining ETA
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Speed: ${SpeedFormatting.formatSpeedKmh(uiState.currentSpeedMps)}",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.testTag("current_speed_text"),
            )
            Text(
                text = "ETA: ${SpeedFormatting.formatEta(uiState.snapshot?.eta)}",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.testTag("live_eta_text"),
            )
        }

        // Single playback-rate slider for Drive / GPX: 0.25x..4.0x in 0.25 increments (16 values, steps = 14)
        if (uiState.isMovingMode) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Playback Rate", style = MaterialTheme.typography.labelMedium)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (uiState.snapshot?.rateLimited == true) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                modifier = Modifier.testTag("rate_limited_badge"),
                            ) {
                                Text(
                                    text = "Rate limited",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Text(
                            text = SpeedFormatting.formatPlaybackRate(uiState.playbackRate),
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.testTag("playback_rate_label"),
                        )
                    }
                }
                Slider(
                    value = uiState.playbackRate.step.toFloat(),
                    onValueChange = { raw ->
                        val step = raw.roundToInt().coerceIn(PlaybackRate.MIN_STEP, PlaybackRate.MAX_STEP)
                        onPlaybackRateStepChange(step)
                    },
                    valueRange = PlaybackRate.MIN_STEP.toFloat()..PlaybackRate.MAX_STEP.toFloat(),
                    steps = PlaybackRate.MAX_STEP - PlaybackRate.MIN_STEP - 1, // 14 interior stops = 16 discrete values
                    modifier = Modifier
                        .fillMaxWidth()
                        .sizeIn(minHeight = 48.dp)
                        .testTag("playback_rate_slider")
                        .semantics {
                            contentDescription = "Playback rate ${SpeedFormatting.formatPlaybackRate(uiState.playbackRate)}"
                        },
                )
            }
        }

        // Primary execution actions
        if (!uiState.isSessionActive) {
            Button(
                onClick = onStart,
                enabled = uiState.canStart,
                modifier = Modifier
                    .fillMaxWidth()
                    .sizeIn(minHeight = 48.dp)
                    .testTag("start_button"),
            ) {
                Text("Start")
            }
            if (uiState.canRestoreLocation) {
                OutlinedButton(
                    onClick = onRestoreLocation,
                    modifier = Modifier
                        .fillMaxWidth()
                        .sizeIn(minHeight = 48.dp)
                        .testTag("restore_location_button"),
                ) {
                    Text("Restore Location")
                }
            }
        } else {
            // Pause / Resume for moving modes during execution
            if (uiState.isMovingMode &&
                uiState.sessionState in setOf(SessionState.RUNNING, SessionState.PAUSED, SessionState.DRIVING_BACK)
            ) {
                val isPaused = uiState.sessionState == SessionState.PAUSED
                Button(
                    onClick = onTogglePauseResume,
                    enabled = !uiState.isRestoreOrReconnectBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .sizeIn(minHeight = 48.dp)
                        .testTag("pause_resume_button"),
                ) {
                    Text(if (isPaused) "Resume" else "Pause")
                }
            }

            // Drive Back beside Restore Location for all active modes
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                FilledTonalButton(
                    onClick = onDriveBack,
                    enabled = uiState.canDriveBack,
                    modifier = Modifier
                        .weight(1f)
                        .sizeIn(minHeight = 48.dp)
                        .testTag("drive_back_button"),
                ) {
                    Text("Drive Back")
                }
                OutlinedButton(
                    onClick = onRestoreLocation,
                    enabled = uiState.canRestoreLocation,
                    modifier = Modifier
                        .weight(1f)
                        .sizeIn(minHeight = 48.dp)
                        .testTag("restore_location_button"),
                ) {
                    Text("Restore Location")
                }
            }
        }

        uiState.disabledActionExplanation?.let { explanation ->
            Text(
                text = explanation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("disabled_action_explanation"),
            )
        }
    }
}
