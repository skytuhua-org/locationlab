package org.locationlab.androidemulator.controller

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import org.locationlab.androidemulator.domain.SimulationMode
import org.locationlab.androidemulator.protocol.PlaceResult

const val MAX_SHEET_VIEWPORT_FRACTION = 0.45f
val MIN_MAP_STRIP_ON_IME_DP: Dp = 120.dp
val COLLAPSED_SHEET_HEIGHT_DP: Dp = 112.dp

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

        // Cap expanded sheet strictly at 45% of app viewport; on keyboard display keep >=120dp map strip.
        val expandedCapDp = if (imeBottomDp > 0.dp) {
            minOf(maxViewportHeight * MAX_SHEET_VIEWPORT_FRACTION, (maxViewportHeight - MIN_MAP_STRIP_ON_IME_DP).coerceAtLeast(120.dp))
        } else {
            maxViewportHeight * MAX_SHEET_VIEWPORT_FRACTION
        }
        val activeSheetCapDp = if (uiState.sheetExpanded) expandedCapDp else minOf(COLLAPSED_SHEET_HEIGHT_DP, expandedCapDp)

        MapScreen(
            uiState = uiState,
            bottomPadding = activeSheetCapDp,
            onMapTap = onMapTap,
            onUserPan = onUserPan,
            onRecenter = onRecenter,
            onCycleMapStyle = onCycleMapStyle,
            modifier = Modifier.fillMaxSize(),
        )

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
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding(),
        )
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
    Surface(
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = maxSheetHeight)
            .testTag("control_sheet"),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            // Top row: Mode selector (Hold | Drive | GPX) + one conservative status badge
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf(
                        SimulationMode.HOLD to "Hold",
                        SimulationMode.DRIVE to "Drive",
                        SimulationMode.GPX to "GPX",
                    ).forEach { (mode, label) ->
                        FilterChip(
                            selected = uiState.selectedMode == mode,
                            onClick = { onSelectMode(mode) },
                            enabled = !uiState.arePreparationInputsLocked,
                            label = { Text(label, maxLines = 1) },
                            modifier = Modifier
                                .sizeIn(minHeight = 48.dp)
                                .testTag("mode_tab_${mode.name.lowercase()}"),
                        )
                    }
                }

                // Single conservative session status badge
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.testTag("session_status_badge"),
                ) {
                    Text(
                        text = uiState.statusBadgeText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            // Compact sheet utility bar: Diagnostics toggle + Expand/Collapse toggle
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                TextButton(
                    onClick = { onSetShowDiagnostics(!uiState.showDiagnostics) },
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("diagnostics_toggle_button")
                        .semantics {
                            contentDescription = if (uiState.showDiagnostics) "Back to controls" else "Open diagnostics"
                        },
                ) {
                    Text(if (uiState.showDiagnostics) "Controls" else "Diagnostics")
                }

                TextButton(
                    onClick = onToggleSheetExpanded,
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("sheet_expand_toggle"),
                ) {
                    Text(if (uiState.sheetExpanded) "Collapse" else "Expand")
                }
            }

            if (uiState.sheetExpanded) {
                HorizontalDivider()

                // Scrollable sheet body inside the 45% cap
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .testTag("control_sheet_body"),
                ) {
                    uiState.errorMessage?.let { error ->
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("sheet_error_message"),
                        )
                    }

                    if (uiState.showDiagnostics) {
                        DiagnosticsPanel(
                            uiState = uiState,
                            onSelectMount = onSelectMount,
                        )
                    } else {
                        // Show ONLY the active mode panel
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

                        HorizontalDivider()

                        PlaybackControls(
                            uiState = uiState,
                            onSelectProfile = onSelectProfile,
                            onSensorsEnabledChange = onSensorsEnabledChange,
                            onNoiseProfileChange = onNoiseProfileChange,
                            onPlaybackRateStepChange = onPlaybackRateStepChange,
                            onStart = onStart,
                            onTogglePauseResume = onTogglePauseResume,
                            onDriveBack = onDriveBack,
                            onRestoreLocation = onRestoreLocation,
                        )
                    }
                }
            }
        }
    }
}
