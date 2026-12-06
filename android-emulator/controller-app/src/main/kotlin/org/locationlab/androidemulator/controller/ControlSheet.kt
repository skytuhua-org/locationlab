package org.locationlab.androidemulator.controller

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.locationlab.androidemulator.domain.DeviceMount
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpxLibraryItem
import org.locationlab.androidemulator.domain.GpxTimingMode
import org.locationlab.androidemulator.domain.MotionProfile
import org.locationlab.androidemulator.domain.NoiseProfile
import org.locationlab.androidemulator.domain.ReturnTarget
import org.locationlab.androidemulator.domain.SessionState
import org.locationlab.androidemulator.domain.SimulationMode
import org.locationlab.androidemulator.protocol.PlaceResult

const val MAX_SHEET_VIEWPORT_FRACTION = 0.50f
val MIN_MAP_STRIP_ON_IME_DP: Dp = 120.dp
val COLLAPSED_SHEET_HEIGHT_DP: Dp = 52.dp

@Composable
fun ControllerScreen(
    uiState: ControllerUiState,
    onSelectMode: (SimulationMode) -> Unit,
    onToggleSheetExpanded: () -> Unit,
    onSetShowDiagnostics: (Boolean) -> Unit,
    onMapTap: (GeoCoordinate) -> Unit,
    onUserPan: () -> Unit,
    onRecenter: () -> Unit,
    onCycleMapStyle: () -> Unit,
    onHoldQueryChange: (String) -> Unit,
    onSearchHold: () -> Unit,
    onSelectHoldPlace: (PlaceResult) -> Unit,
    onDriveOriginModeChange: (Boolean) -> Unit,
    onDriveTargetOrigin: () -> Unit = { onDriveOriginModeChange(false) },
    onDriveTargetDestination: () -> Unit = {},
    onDriveDestinationQueryChange: (String) -> Unit,
    onSearchDriveDestination: () -> Unit,
    onSelectDriveDestination: (PlaceResult) -> Unit,
    onImportGpxClick: () -> Unit,
    onSelectGpx: (String) -> Unit,
    onRequestDeleteGpx: (GpxLibraryItem) -> Unit,
    onCancelDeleteGpx: () -> Unit,
    onConfirmDeleteGpx: () -> Unit,
    onGpxTimingModeChange: (GpxTimingMode) -> Unit,
    onDynamicMaxSpeedChange: (String) -> Unit,
    onGpxToStartChange: (Boolean) -> Unit,
    onGpxReturnEnabledChange: (Boolean) -> Unit,
    onGpxReturnTargetChange: (ReturnTarget) -> Unit,
    onSelectProfile: (MotionProfile) -> Unit,
    onSelectMount: (DeviceMount) -> Unit,
    onSensorsEnabledChange: (Boolean) -> Unit,
    onNoiseProfileChange: (NoiseProfile) -> Unit,
    onPlaybackRateStepChange: (Int) -> Unit,
    onStart: () -> Unit,
    onTogglePauseResume: () -> Unit,
    onDriveBack: () -> Unit,
    onRestoreLocation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("controller_root"),
    ) {
        val density = LocalDensity.current
        val imeBottomDp = with(density) { WindowInsets.ime.getBottom(density).toDp() }
        val maxViewportHeight = maxHeight

        val expandedCapDp = if (imeBottomDp > 0.dp) {
            minOf(
                maxViewportHeight * MAX_SHEET_VIEWPORT_FRACTION,
                (maxViewportHeight - MIN_MAP_STRIP_ON_IME_DP).coerceAtLeast(160.dp),
            )
        } else {
            maxViewportHeight * MAX_SHEET_VIEWPORT_FRACTION
        }
        val activeSheetCapDp = if (uiState.sheetExpanded) expandedCapDp else COLLAPSED_SHEET_HEIGHT_DP
        var zoomEvent by remember { mutableStateOf(0 to 0.0) }

        // 1. Full-bleed interactive MapLibre street map
        MapScreen(
            uiState = uiState,
            bottomPadding = activeSheetCapDp + 24.dp,
            onMapTap = onMapTap,
            onUserPan = onUserPan,
            onRecenter = onRecenter,
            onCycleMapStyle = onCycleMapStyle,
            zoomDeltaEvent = zoomEvent,
            modifier = Modifier.fillMaxSize(),
        )

        // 2. Portrait overlay mirroring iOS SetupView.swift (topChrome + Spacer + floating map buttons + LabFloatingCard)
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            TopChrome(
                uiState = uiState,
                onSelectMode = onSelectMode,
                onToggleDiagnostics = { onSetShowDiagnostics(!uiState.showDiagnostics) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )

            Spacer(modifier = Modifier.weight(1f))

            // Right-aligned circular floating map buttons cleanly ABOVE the bottom card
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    LabFloatingCircleButton(
                        glyph = "+",
                        description = "Zoom in",
                        onClick = { zoomEvent = (zoomEvent.first + 1) to 1.2 },
                        modifier = Modifier.testTag("map_zoom_in_button"),
                    )
                    LabFloatingCircleButton(
                        glyph = "−",
                        description = "Zoom out",
                        onClick = { zoomEvent = (zoomEvent.first + 1) to -1.2 },
                        modifier = Modifier.testTag("map_zoom_out_button"),
                    )
                    LabFloatingCircleButton(
                        glyph = "◎",
                        description = "Recenter map",
                        onClick = onRecenter,
                        modifier = Modifier.testTag("map_recenter_button"),
                    )
                    LabFloatingCircleButton(
                        glyph = when (uiState.mapStyle) {
                            MapStyleOption.STREETS -> "M"
                            MapStyleOption.SATELLITE -> "L"
                            MapStyleOption.OFFLINE_GRID -> "#"
                        },
                        description = "Switch map style (${uiState.mapStyle.label})",
                        onClick = onCycleMapStyle,
                        modifier = Modifier.testTag("map_style_button"),
                    )
                }
            }

            ControlSheet(
                uiState = uiState,
                maxSheetHeight = activeSheetCapDp,
                onSelectMode = onSelectMode,
                onToggleSheetExpanded = onToggleSheetExpanded,
                onSetShowDiagnostics = onSetShowDiagnostics,
                onHoldQueryChange = onHoldQueryChange,
                onSearchHold = onSearchHold,
                onSelectHoldPlace = onSelectHoldPlace,
                onDriveOriginModeChange = onDriveOriginModeChange,
                onDriveTargetOrigin = onDriveTargetOrigin,
                onDriveTargetDestination = onDriveTargetDestination,
                onDriveDestinationQueryChange = onDriveDestinationQueryChange,
                onSearchDriveDestination = onSearchDriveDestination,
                onSelectDriveDestination = onSelectDriveDestination,
                onImportGpxClick = onImportGpxClick,
                onSelectGpx = onSelectGpx,
                onRequestDeleteGpx = onRequestDeleteGpx,
                onCancelDeleteGpx = onCancelDeleteGpx,
                onConfirmDeleteGpx = onConfirmDeleteGpx,
                onGpxTimingModeChange = onGpxTimingModeChange,
                onDynamicMaxSpeedChange = onDynamicMaxSpeedChange,
                onGpxToStartChange = onGpxToStartChange,
                onGpxReturnEnabledChange = onGpxReturnEnabledChange,
                onGpxReturnTargetChange = onGpxReturnTargetChange,
                onSelectProfile = onSelectProfile,
                onSelectMount = onSelectMount,
                onSensorsEnabledChange = onSensorsEnabledChange,
                onNoiseProfileChange = onNoiseProfileChange,
                onPlaybackRateStepChange = onPlaybackRateStepChange,
                onStart = onStart,
                onTogglePauseResume = onTogglePauseResume,
                onDriveBack = onDriveBack,
                onRestoreLocation = onRestoreLocation,
                showInlineHeader = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 8.dp),
            )
        }
    }
}

@Composable
private fun TopChrome(
    uiState: ControllerUiState,
    onSelectMode: (SimulationMode) -> Unit,
    onToggleDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier,
    ) {
        // Row 1: Segmented capsule mode bar + circular info/diagnostics button (exact match to iOS SetupView.topChrome)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Surface(
                shape = CircleShape,
                color = LabColors.FrostedPill,
                border = BorderStroke(0.75.dp, LabColors.HairlineBorder),
                shadowElevation = 6.dp,
                modifier = Modifier.weight(1f),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(4.dp),
                ) {
                    listOf(
                        SimulationMode.HOLD to "Hold",
                        SimulationMode.DRIVE to "Drive",
                        SimulationMode.GPX to "GPX",
                    ).forEach { (mode, label) ->
                        val selected = uiState.selectedMode == mode
                        val activeFill = if (mode == SimulationMode.GPX) LabColors.Orange else LabColors.Blue
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(if (selected) activeFill else Color.Transparent)
                                .clickable(enabled = !uiState.arePreparationInputsLocked) { onSelectMode(mode) }
                                .padding(vertical = 9.dp)
                                .testTag("mode_tab_${mode.name.lowercase()}"),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) Color.White else LabColors.InkPrimary,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            LabFloatingCircleButton(
                glyph = if (uiState.showDiagnostics) "×" else "i",
                description = if (uiState.showDiagnostics) "Back to controls" else "Open diagnostics",
                onClick = onToggleDiagnostics,
                tint = if (uiState.showDiagnostics) LabColors.Blue else LabColors.InkPrimary,
                modifier = Modifier.testTag("diagnostics_toggle_button"),
            )
        }

        // Row 2: Status strip pills (exact match to iOS SetupView.statusStrip)
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            val statusDot = when (uiState.sessionState) {
                SessionState.RUNNING, SessionState.DRIVING_BACK -> LabColors.Green
                SessionState.HOLDING, SessionState.READY -> LabColors.Blue
                SessionState.PAUSED, SessionState.PREPARING, SessionState.RECONNECTING -> LabColors.Orange
                else -> LabColors.Red
            }
            LabStatusPill(
                text = uiState.statusBadgeText,
                dotColor = statusDot,
                modifier = Modifier.testTag("session_status_badge"),
            )
            LabStatusPill(
                text = "${SpeedFormatting.profileDisplayName(uiState.motionProfile)} · ${SpeedFormatting.formatSpeedKmh(uiState.currentSpeedMps)}",
                dotColor = if (uiState.syntheticSensorsEnabled) LabColors.Blue else LabColors.InkTertiary,
            )
        }

        // Optional error banner pill directly below status strip (exact match to iOS alertPill)
        uiState.errorMessage?.let { error ->
            Surface(
                shape = RoundedCornerShape(LabRadii.Control),
                color = LabColors.FrostedPill,
                border = BorderStroke(1.dp, LabColors.Red.copy(alpha = 0.35f)),
                shadowElevation = 4.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.Medium,
                        color = LabColors.Red,
                    ),
                    modifier = Modifier
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("sheet_error_message"),
                )
            }
        }
    }
}

@Composable
fun ControlSheet(
    uiState: ControllerUiState,
    maxSheetHeight: Dp,
    onSelectMode: (SimulationMode) -> Unit,
    onToggleSheetExpanded: () -> Unit,
    onSetShowDiagnostics: (Boolean) -> Unit,
    onHoldQueryChange: (String) -> Unit,
    onSearchHold: () -> Unit,
    onSelectHoldPlace: (PlaceResult) -> Unit,
    onDriveOriginModeChange: (Boolean) -> Unit,
    onDriveTargetOrigin: () -> Unit = { onDriveOriginModeChange(false) },
    onDriveTargetDestination: () -> Unit = {},
    onDriveDestinationQueryChange: (String) -> Unit,
    onSearchDriveDestination: () -> Unit,
    onSelectDriveDestination: (PlaceResult) -> Unit,
    onImportGpxClick: () -> Unit,
    onSelectGpx: (String) -> Unit,
    onRequestDeleteGpx: (GpxLibraryItem) -> Unit,
    onCancelDeleteGpx: () -> Unit,
    onConfirmDeleteGpx: () -> Unit,
    onGpxTimingModeChange: (GpxTimingMode) -> Unit,
    onDynamicMaxSpeedChange: (String) -> Unit,
    onGpxToStartChange: (Boolean) -> Unit,
    onGpxReturnEnabledChange: (Boolean) -> Unit,
    onGpxReturnTargetChange: (ReturnTarget) -> Unit,
    onSelectProfile: (MotionProfile) -> Unit,
    onSelectMount: (DeviceMount) -> Unit,
    onSensorsEnabledChange: (Boolean) -> Unit,
    onNoiseProfileChange: (NoiseProfile) -> Unit,
    onPlaybackRateStepChange: (Int) -> Unit,
    onStart: () -> Unit,
    onTogglePauseResume: () -> Unit,
    onDriveBack: () -> Unit,
    onRestoreLocation: () -> Unit,
    modifier: Modifier = Modifier,
    showInlineHeader: Boolean = true,
) {
    LabFloatingCard(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = maxSheetHeight)
            .testTag("control_sheet"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
        ) {
            // Centered iOS drag handle bar (tapping collapses/expands the floating card)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleSheetExpanded)
                    .padding(top = 8.dp, bottom = if (uiState.sheetExpanded) 4.dp else 10.dp)
                    .testTag("sheet_expand_toggle")
                    .semantics {
                        contentDescription = if (uiState.sheetExpanded) "Collapse controls" else "Expand controls"
                    },
            ) {
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(LabColors.InkSecondary.copy(alpha = 0.32f)),
                )
                if (!uiState.sheetExpanded) {
                    val collapsedLabel = when {
                        uiState.isSessionActive -> "Session Controls"
                        uiState.selectedMode == SimulationMode.HOLD -> "Hold Controls"
                        uiState.selectedMode == SimulationMode.DRIVE -> "Route Controls"
                        else -> "GPX Replay Controls"
                    }
                    Text(
                        text = collapsedLabel,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            color = LabColors.InkSecondary,
                        ),
                    )
                }
            }

            // When ControlSheet is rendered standalone in unit tests, expose mode/diagnostics header inline
            if (showInlineHeader) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            SimulationMode.HOLD to "Hold",
                            SimulationMode.DRIVE to "Drive",
                            SimulationMode.GPX to "GPX",
                        ).forEach { (mode, label) ->
                            val selected = uiState.selectedMode == mode
                            Surface(
                                onClick = { onSelectMode(mode) },
                                enabled = !uiState.arePreparationInputsLocked,
                                shape = CircleShape,
                                color = if (selected) LabColors.Blue else LabColors.ControlFill,
                                modifier = Modifier.testTag("mode_tab_${mode.name.lowercase()}"),
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        color = if (selected) Color.White else LabColors.InkPrimary,
                                    ),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = uiState.statusBadgeText,
                            style = MaterialTheme.typography.labelSmall.copy(color = LabColors.InkSecondary),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("session_status_badge"),
                        )
                        Text(
                            text = if (uiState.showDiagnostics) "Controls" else "Diagnostics",
                            style = MaterialTheme.typography.labelMedium.copy(color = LabColors.Blue),
                            modifier = Modifier
                                .clickable { onSetShowDiagnostics(!uiState.showDiagnostics) }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                .testTag("diagnostics_toggle_button"),
                        )
                    }
                }
            }

            if (uiState.sheetExpanded) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp)
                        .padding(top = 4.dp, bottom = if (uiState.showDiagnostics) 14.dp else 10.dp)
                        .testTag("control_sheet_body"),
                ) {
                    if (showInlineHeader) {
                        uiState.errorMessage?.let { error ->
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodySmall,
                                color = LabColors.Red,
                                modifier = Modifier.testTag("sheet_error_message"),
                            )
                        }
                    }

                    if (uiState.showDiagnostics) {
                        DiagnosticsPanel(
                            uiState = uiState,
                            onSelectMount = onSelectMount,
                        )
                    } else {
                        when (uiState.selectedMode) {
                            SimulationMode.HOLD -> HoldPanel(
                                uiState = uiState,
                                onQueryChange = onHoldQueryChange,
                                onSearch = onSearchHold,
                                onSelectPlace = onSelectHoldPlace,
                            )
                            SimulationMode.DRIVE -> DrivePanel(
                                uiState = uiState,
                                onOriginModeChange = onDriveOriginModeChange,
                                onTargetOrigin = onDriveTargetOrigin,
                                onTargetDestination = onDriveTargetDestination,
                                onDestinationQueryChange = onDriveDestinationQueryChange,
                                onSearchDestination = onSearchDriveDestination,
                                onSelectDestination = onSelectDriveDestination,
                            )
                            SimulationMode.GPX -> GpxPanel(
                                uiState = uiState,
                                onImportClick = onImportGpxClick,
                                onSelectGpx = onSelectGpx,
                                onRequestDeleteGpx = onRequestDeleteGpx,
                                onCancelDeleteGpx = onCancelDeleteGpx,
                                onConfirmDeleteGpx = onConfirmDeleteGpx,
                                onTimingModeChange = onGpxTimingModeChange,
                                onDynamicMaxSpeedChange = onDynamicMaxSpeedChange,
                                onToStartChange = onGpxToStartChange,
                                onReturnEnabledChange = onGpxReturnEnabledChange,
                                onReturnTargetChange = onGpxReturnTargetChange,
                            )
                        }
                        HorizontalDivider(color = LabColors.HairlineBorder)

                        PlaybackSettingsControls(
                            uiState = uiState,
                            onSelectProfile = onSelectProfile,
                            onSensorsEnabledChange = onSensorsEnabledChange,
                            onNoiseProfileChange = onNoiseProfileChange,
                            onPlaybackRateStepChange = onPlaybackRateStepChange,
                        )
                    }
                }

                if (!uiState.showDiagnostics) {
                    HorizontalDivider(color = LabColors.HairlineBorder)
                    PlaybackActionBar(
                        uiState = uiState,
                        onStart = onStart,
                        onTogglePauseResume = onTogglePauseResume,
                        onDriveBack = onDriveBack,
                        onRestoreLocation = onRestoreLocation,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}
