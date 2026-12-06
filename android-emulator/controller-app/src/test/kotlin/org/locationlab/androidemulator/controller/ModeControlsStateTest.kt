package org.locationlab.androidemulator.controller

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.GpxLibraryItem
import org.locationlab.androidemulator.domain.GpxTimingMode
import org.locationlab.androidemulator.domain.KinematicFrame
import org.locationlab.androidemulator.domain.Quaternion
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.SessionSnapshot
import org.locationlab.androidemulator.domain.SessionState
import org.locationlab.androidemulator.domain.SimulationMode
import org.locationlab.androidemulator.domain.Speed
import org.locationlab.androidemulator.domain.Vec3
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModeControlsStateTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun gpxModeShowsRecordedDefaultNoSampleActionDeleteConfirmationAndActiveGuard() {
        val activeItem = GpxLibraryItem(
            libraryId = "gpx-active",
            displayName = "MorningRun.gpx",
            contentSha256 = "c".repeat(64),
            sizeBytes = 512L,
            importedAtEpochMillis = 1_700_000_000_000L,
            schemaVersion = 1,
            trackCount = 1,
            segmentCount = 1,
            pointCount = 123,
            hasCompleteTimestamps = true,
            recordedDurationSeconds = 90.0,
        )
        val idleItem = activeItem.copy(libraryId = "gpx-idle", displayName = "EveningWalk.gpx")

        var state by mutableStateOf(
            ControllerUiState(
                selectedMode = SimulationMode.GPX,
                gpxLibrary = listOf(activeItem, idleItem),
                selectedGpxId = activeItem.libraryId,
                gpxTimingMode = GpxTimingMode.RECORDED,
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                ControlSheet(
                    uiState = state,
                    maxSheetHeight = 400.dp,
                    onSelectMode = { state = state.copy(selectedMode = it) },
                    onToggleSheetExpanded = { state = state.copy(sheetExpanded = !state.sheetExpanded) },
                    onSetShowDiagnostics = { state = state.copy(showDiagnostics = it) },
                    onHoldQueryChange = {},
                    onSearchHold = {},
                    onSelectHoldPlace = {},
                    onDriveOriginModeChange = {},
                    onDriveDestinationQueryChange = {},
                    onSearchDriveDestination = {},
                    onSelectDriveDestination = {},
                    onImportGpxClick = {},
                    onSelectGpx = { state = state.copy(selectedGpxId = it) },
                    onRequestDeleteGpx = { state = state.copy(pendingDeleteGpx = it) },
                    onCancelDeleteGpx = { state = state.copy(pendingDeleteGpx = null) },
                    onConfirmDeleteGpx = {
                        val id = state.pendingDeleteGpx?.libraryId
                        state = state.copy(
                            pendingDeleteGpx = null,
                            gpxLibrary = state.gpxLibrary.filterNot { it.libraryId == id },
                        )
                    },
                    onGpxTimingModeChange = { state = state.copy(gpxTimingMode = it) },
                    onDynamicMaxSpeedChange = { state = state.copy(dynamicMaxSpeedInput = it) },
                    onGpxToStartChange = { state = state.copy(gpxToStart = it) },
                    onGpxReturnEnabledChange = { state = state.copy(gpxReturnEnabled = it) },
                    onGpxReturnTargetChange = { state = state.copy(gpxReturnTarget = it) },
                    onSelectProfile = { state = state.copy(motionProfile = it) },
                    onSelectMount = { state = state.copy(deviceMount = it) },
                    onSensorsEnabledChange = { state = state.copy(syntheticSensorsEnabled = it) },
                    onNoiseProfileChange = { state = state.copy(noiseProfile = it) },
                    onPlaybackRateStepChange = {},
                    onStart = {},
                    onTogglePauseResume = {},
                    onDriveBack = {},
                    onRestoreLocation = {},
                )
            }
        }

        // Only GPX panel is shown; Hold and Drive panels are hidden
        composeRule.onNodeWithTag("gpx_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("hold_panel").assertDoesNotExist()
        composeRule.onNodeWithTag("drive_panel").assertDoesNotExist()

        // No Sample button and no raw point count row ("123 points")
        composeRule.onNodeWithText("Sample").assertDoesNotExist()
        composeRule.onNodeWithText("123 points").assertDoesNotExist()

        // Recorded default hides Dynamic max speed field; switching to Dynamic shows 58 km/h
        composeRule.onNodeWithTag("dynamic_max_speed_input").assertDoesNotExist()
        composeRule.onNodeWithTag("gpx_timing_dynamic").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("dynamic_max_speed_input").performScrollTo().assertIsDisplayed()

        // Return toggle reveals Starting Location | GPX Start
        composeRule.onNodeWithTag("gpx_return_target_row").assertDoesNotExist()
        composeRule.onNodeWithTag("gpx_return_switch").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("gpx_return_target_row").performScrollTo().assertIsDisplayed()

        // Delete confirmation dialog flow
        composeRule.onNodeWithTag("gpx_delete_gpx-idle").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("gpx_delete_confirm").assertIsDisplayed()
        composeRule.onNodeWithTag("gpx_delete_cancel").performSemanticsAction(SemanticsActions.OnClick)

        // Active item delete button is disabled during running session
        composeRule.runOnIdle {
            state = state.copy(
                activeGpxId = activeItem.libraryId,
                snapshot = SessionSnapshot(
                    state = SessionState.RUNNING,
                    capturedAtHostNanos = 100L,
                    identity = SessionIdentity("s1", "e1", 1L, 1L),
                    mode = SimulationMode.GPX,
                    plannedFrame = KinematicFrame(
                        executionTimeSeconds = 5.0,
                        phaseIndex = 0,
                        position = GeoCoordinate(37.7750, -122.4190, provenance = CoordinateProvenance.SIMULATED),
                        velocityEnuMps = Vec3(0.0, 5.0, 0.0),
                        accelerationEnuMps2 = Vec3.ZERO,
                        speed = Speed(5.0),
                        courseRadians = 0.0,
                        courseRateRadPerSec = 0.0,
                        curvaturePerMeter = 0.0,
                        attitudeWorldFromBody = Quaternion.IDENTITY,
                        angularVelocityBodyRadPerSec = Vec3.ZERO,
                    ),
                ),
            )
        }
        composeRule.onNodeWithTag("gpx_delete_gpx-active").assertIsNotEnabled()

        // Switch to Diagnostics inside same capped sheet: planned values are NEVER copied into observed GPS
        composeRule.onNodeWithTag("diagnostics_toggle_button").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("diagnostics_panel").assertIsDisplayed()
        composeRule.onNodeWithTag("diag_planned_value").performScrollTo().assertTextContains("37.77500", substring = true)
        composeRule.onNodeWithTag("diag_observed_gps").performScrollTo().assertTextContains("awaiting Android LocationManager callback", substring = true)
    }
}
