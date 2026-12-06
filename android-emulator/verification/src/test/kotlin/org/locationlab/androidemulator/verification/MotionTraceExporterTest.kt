package org.locationlab.androidemulator.verification

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.locationlab.androidemulator.domain.MotionProfile
import java.nio.file.Files
import java.nio.file.Path

class MotionTraceExporterTest {

    @Test
    fun `exportAll writes 20s 50Hz CSV traces for all five motion profiles`(@TempDir tempDir: Path) {
        val exported = MotionTraceExporter.exportAll(tempDir)
        assertEquals(MotionProfile.entries.toSet(), exported.keys)

        for ((profile, csvPath) in exported) {
            assertTrue(Files.isRegularFile(csvPath), "Missing CSV for $profile")
            val lines = Files.readAllLines(csvPath)
            assertEquals("time_s,ax,ay,az,gx,gy,gz,mx,my,mz,speed_mps", lines.first())
            assertEquals(1001, lines.size, "Expected header + 1000 samples (20s @ 50Hz) for $profile")
            val lastCols = lines.last().split(",")
            assertEquals(11, lastCols.size)
            assertEquals(19.98, lastCols[0].toDouble(), 1e-3)
        }
    }
}
