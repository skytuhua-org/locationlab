package org.locationlab.androidemulator.controller

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.NoiseProfile
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.SessionState
import org.locationlab.androidemulator.domain.SimulationMode
import kotlin.math.roundToInt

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
        PlaybackSettingsControls(
            uiState = uiState,
            onSelectProfile = onSelectProfile,
            onSensorsEnabledChange = onSensorsEnabledChange,
            onNoiseProfileChange = onNoiseProfileChange,
            onPlaybackRateStepChange = onPlaybackRateStepChange,
        )
        PlaybackActionBar(
            uiState = uiState,
            onStart = onStart,
            onTogglePauseResume = onTogglePauseResume,
            onDriveBack = onDriveBack,
            onRestoreLocation = onRestoreLocation,
        )
    }
}

@Composable
fun PlaybackSettingsControls(
    uiState: ControllerUiState,
    onSelectProfile: (MotionProfile) -> Unit,
    onSensorsEnabledChange: (Boolean) -> Unit,
    onNoiseProfileChange: (NoiseProfile) -> Unit,
    onPlaybackRateStepChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = if (uiState.selectedMode == SimulationMode.GPX) LabColors.Orange else LabColors.Blue

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("playback_settings_controls"),
    ) {
        // Clean 4-up segmented control for Car | Bike | Walking | Running (single neat row)
        Row(
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(LabRadii.Control))
                .background(LabColors.ControlFill)
                .padding(3.dp)
                .testTag("motion_profile_row"),
        ) {
            ControllerUiState.SELECTABLE_MOVING_PROFILES.forEach { profile ->
                val selected = uiState.motionProfile == profile
                val label = SpeedFormatting.profileDisplayName(profile)
                Surface(
                    shape = RoundedCornerShape(9.dp),
                    color = if (selected) Color.White else Color.Transparent,
                    shadowElevation = if (selected) 1.dp else 0.dp,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .clickable { onSelectProfile(profile) }
                        .testTag("profile_chip_${profile.name.lowercase()}"),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) LabColors.InkPrimary else LabColors.InkSecondary,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // Compact Synthetic Sensors & Realistic Noise switches
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Sensors",
                    style = MaterialTheme.typography.labelMedium.copy(color = LabColors.InkPrimary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Switch(
                    checked = uiState.syntheticSensorsEnabled,
                    onCheckedChange = onSensorsEnabledChange,
                    colors = SwitchDefaults.colors(checkedTrackColor = LabColors.Green),
                    modifier = Modifier.testTag("synthetic_sensors_switch"),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Realistic Noise",
                    style = MaterialTheme.typography.labelMedium.copy(color = LabColors.InkPrimary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Switch(
                    checked = uiState.noiseProfile == NoiseProfile.REALISTIC_NOISE,
                    onCheckedChange = { realistic ->
                        onNoiseProfileChange(
                            if (realistic) NoiseProfile.REALISTIC_NOISE else NoiseProfile.DETERMINISTIC,
                        )
                    },
                    enabled = uiState.syntheticSensorsEnabled,
                    colors = SwitchDefaults.colors(checkedTrackColor = LabColors.Green),
                    modifier = Modifier.testTag("realistic_noise_switch"),
                )
            }
        }

        // iOS-style LabMetricTile row: Speed (km/h) + ETA + Stationary indicator
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            LabMetricTile(
                label = "Speed",
                value = SpeedFormatting.formatSpeedKmh(uiState.currentSpeedMps),
                valueTag = "current_speed_text",
                modifier = Modifier.weight(1f),
            )
            LabMetricTile(
                label = "ETA",
                value = SpeedFormatting.formatEta(uiState.snapshot?.eta),
                valueTag = "live_eta_text",
                modifier = Modifier.weight(1f),
            )
            if (uiState.isStationaryIndicatorVisible) {
                LabMetricTile(
                    label = "Motion",
                    value = "Stationary",
                    valueTag = "stationary_indicator",
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Single playback-rate slider for Drive / GPX: 0.25x..4.0x in 0.25 increments (16 values, steps = 14)
        if (uiState.isMovingMode) {
            Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Playback Rate",
                        style = MaterialTheme.typography.labelMedium.copy(color = LabColors.InkSecondary),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (uiState.snapshot?.rateLimited == true) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = LabColors.Orange.copy(alpha = 0.14f),
                                modifier = Modifier.testTag("rate_limited_badge"),
                            ) {
                                Text(
                                    text = "Rate limited",
                                    style = MaterialTheme.typography.labelSmall.copy(color = LabColors.Orange),
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Text(
                            text = SpeedFormatting.formatPlaybackRate(uiState.playbackRate),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                                color = accent,
                            ),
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
                    steps = PlaybackRate.MAX_STEP - PlaybackRate.MIN_STEP - 1,
                    colors = SliderDefaults.colors(
                        thumbColor = accent,
                        activeTrackColor = accent,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .sizeIn(minHeight = 40.dp)
                        .testTag("playback_rate_slider")
                        .semantics {
                            contentDescription = "Playback rate ${SpeedFormatting.formatPlaybackRate(uiState.playbackRate)}"
                        },
                )
            }
        }
    }
}

@Composable
fun PlaybackActionBar(
    uiState: ControllerUiState,
    onStart: () -> Unit,
    onTogglePauseResume: () -> Unit,
    onDriveBack: () -> Unit,
    onRestoreLocation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = if (uiState.selectedMode == SimulationMode.GPX) LabColors.Orange else LabColors.Blue

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("playback_action_bar"),
    ) {
        // Primary execution actions matching iOS LabPrimaryActionButton
        if (!uiState.isSessionActive) {
            val startLabel = when (uiState.selectedMode) {
                SimulationMode.HOLD -> "Start Hold"
                SimulationMode.DRIVE -> "Start Driving"
                SimulationMode.GPX -> "Start Replay"
            }
            LabPrimaryActionButton(
                title = startLabel,
                tint = accent,
                enabled = uiState.canStart,
                onClick = onStart,
                modifier = Modifier.testTag("start_button"),
            )
            if (uiState.canRestoreLocation) {
                OutlinedButton(
                    onClick = onRestoreLocation,
                    shape = RoundedCornerShape(LabRadii.Card),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 46.dp)
                        .testTag("restore_location_button"),
                ) {
                    Text(
                        text = "Restore Location",
                        fontWeight = FontWeight.SemiBold,
                        color = LabColors.Red,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else {
            if (uiState.isMovingMode &&
                uiState.sessionState in setOf(SessionState.RUNNING, SessionState.PAUSED, SessionState.DRIVING_BACK)
            ) {
                val isPaused = uiState.sessionState == SessionState.PAUSED
                LabPrimaryActionButton(
                    title = if (isPaused) "Resume" else "Pause",
                    tint = accent,
                    enabled = !uiState.isRestoreOrReconnectBusy,
                    onClick = onTogglePauseResume,
                    modifier = Modifier.testTag("pause_resume_button"),
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedButton(
                    onClick = onDriveBack,
                    enabled = uiState.canDriveBack,
                    shape = RoundedCornerShape(LabRadii.Card),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("drive_back_button"),
                ) {
                    Text(
                        text = "Drive Back",
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Button(
                    onClick = onRestoreLocation,
                    enabled = uiState.canRestoreLocation,
                    shape = RoundedCornerShape(LabRadii.Card),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LabColors.Red,
                        contentColor = Color.White,
                    ),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("restore_location_button"),
                ) {
                    Text(
                        text = "Restore Location",
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        uiState.disabledActionExplanation?.let { explanation ->
            Text(
                text = explanation,
                style = MaterialTheme.typography.bodySmall,
                color = LabColors.Red,
                modifier = Modifier.testTag("disabled_action_explanation"),
            )
        }
    }
}
