package org.locationlab.androidemulator.host

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.locationlab.androidemulator.bridge.EmulatorIdentity
import org.locationlab.androidemulator.bridge.PhysicalModelRestoreStrategy
import org.locationlab.androidemulator.domain.BaselineSource
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.RestoreOutcome
import org.locationlab.androidemulator.domain.RestoreStageStatus
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.StartingBaseline
import java.nio.file.Files
import java.nio.file.Path

class RecoveryJournalTest {

    private val emulator = EmulatorIdentity("Pixel_9", "emulator-5554", 999L, 1_000L)
    private val baseline = StartingBaseline(
        coordinate = GeoCoordinate(37.422, -122.084, 15.0),
        source = BaselineSource.EMULATOR_READBACK,
        capturedAtHostNanos = 500L,
        restoreStrategyId = PhysicalModelRestoreStrategy.STRATEGY_ID,
    )

    @Test
    fun `atomically persists baseline, blocks new sessions while unresolved, and cleans orphan tmp files`(@TempDir tempDir: Path) {
        val journalPath = tempDir.resolve("recovery-journal.json")
        val orphanTmp = tempDir.resolve("recovery-journal.json.deadbeef.tmp")
        Files.writeString(orphanTmp, "{partial crash write")

        val journal = RecoveryJournal(journalPath)
        assertFalse(Files.exists(orphanTmp))
        assertFalse(journal.hasUnresolvedRestore())

        val session1 = SessionIdentity("s1", emulator.emulatorEpoch, 1L, 1L)
        journal.beginSession(session1, emulator, baseline, null, sensorsWereActive = true)
        assertTrue(journal.hasUnresolvedRestore())

        // Reloading from disk preserves immutable StartingBaseline
        val reloaded = RecoveryJournal(journalPath).load()
        assertNotNull(reloaded)
        assertEquals(baseline, reloaded!!.startingBaseline)
        assertEquals(JournalStatus.ACTIVE, reloaded.status)
        assertTrue(reloaded.unresolved)

        // Starting another session while unresolved must throw UnresolvedRestoreException
        assertThrows(UnresolvedRestoreException::class.java) {
            journal.beginSession(SessionIdentity("s2", emulator.emulatorEpoch, 1L, 1L), emulator, baseline, null, false)
        }

        // Unconfirmed restore retains unresolved marker
        val unconfirmed = RestoreOutcome(
            identity = session1.nextGeneration(),
            locationRestored = true,
            sensorValuesRestored = false,
            overrideReleaseVerified = false,
            guestObservation = RestoreStageStatus.UNCONFIRMED,
            residualUncertainty = listOf("Override release not verified"),
            completedAtHostNanos = 1_000L,
        )
        journal.recordRestoreOutcome(unconfirmed)
        assertTrue(journal.hasUnresolvedRestore())
        assertEquals(JournalStatus.RESTORE_UNCONFIRMED, journal.load()?.status)

        // Fully restored clears unresolved marker and allows starting a new session
        val fullyRestored = RestoreOutcome(
            identity = session1.nextGeneration().nextGeneration(),
            locationRestored = true,
            sensorValuesRestored = true,
            overrideReleaseVerified = true,
            guestObservation = RestoreStageStatus.NOT_APPLICABLE,
            residualUncertainty = emptyList(),
            completedAtHostNanos = 2_000L,
        )
        journal.recordRestoreOutcome(fullyRestored)
        assertFalse(journal.hasUnresolvedRestore())
        assertEquals(JournalStatus.RESTORED, journal.load()?.status)

        // New session now succeeds
        val session2 = SessionIdentity("s2", emulator.emulatorEpoch, 1L, 1L)
        val nextRecord = journal.beginSession(session2, emulator, baseline, null, sensorsWereActive = false)
        assertEquals("s2", nextRecord.sessionIdentity.sessionId)
        assertTrue(journal.hasUnresolvedRestore())
    }
}
