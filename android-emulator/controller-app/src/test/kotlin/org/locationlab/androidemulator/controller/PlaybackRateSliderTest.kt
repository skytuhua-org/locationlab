package org.locationlab.androidemulator.controller

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.locationlab.androidemulator.domain.PlaybackRate
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.SessionSnapshot
import org.locationlab.androidemulator.domain.SessionState
import org.locationlab.androidemulator.domain.SimulationMode
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackRateSliderTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sliderCoversAll16DiscretePositionsAndHasNoPresetSpeedButtons() {
        var state by mutableStateOf(
            ControllerUiState(
                selectedMode = SimulationMode.DRIVE,
                playbackRate = PlaybackRate.ONE_X,
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                PlaybackControls(
                    uiState = state,
                    onSelectProfile = {},
                    onSensorsEnabledChange = {},
                    onNoiseProfileChange = {},
                    onPlaybackRateStepChange = { step ->
                        state = state.copy(playbackRate = PlaybackRate.fromStep(step))
                    },
                    onStart = {},
                    onTogglePauseResume = {},
                    onDriveBack = {},
                    onRestoreLocation = {},
                )
            }
        }

        // Verify all 16 discrete steps from 0.25x to 4.0x in 0.25 increments
        for (step in PlaybackRate.MIN_STEP..PlaybackRate.MAX_STEP) {
            val expectedRate = PlaybackRate.fromStep(step)
            assertEquals(step * 0.25, expectedRate.multiplier, 1e-9)
            composeRule.runOnIdle {
                state = state.copy(playbackRate = expectedRate)
            }
            composeRule.onNodeWithTag("playback_rate_label")
                .assertIsDisplayed()
                .assertTextEquals(SpeedFormatting.formatPlaybackRate(expectedRate))
        }

        // Verify no preset speed buttons exist
        composeRule.onNodeWithText("0.5x").assertDoesNotExist()
        composeRule.onNodeWithText("2x").assertDoesNotExist()
        composeRule.onNodeWithText("30 km/h").assertDoesNotExist()
        composeRule.onNodeWithText("60 km/h").assertDoesNotExist()

        // Rate limited badge hidden when not capped
        composeRule.onNodeWithTag("rate_limited_badge").assertDoesNotExist()

        // Rate limited badge shown only when snapshot reports rateLimited = true
        composeRule.runOnIdle {
            state = state.copy(
                snapshot = SessionSnapshot(
                    state = SessionState.RUNNING,
                    capturedAtHostNanos = 100L,
                    identity = SessionIdentity("s", "e", 1L, 1L),
                    mode = SimulationMode.DRIVE,
                    rateLimited = true,
                ),
            )
        }
        composeRule.onNodeWithTag("rate_limited_badge").assertIsDisplayed()
    }
}
