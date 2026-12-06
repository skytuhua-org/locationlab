package org.locationlab.androidemulator.host

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.locationlab.androidemulator.domain.GpxTimingMode
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

class GpxLibraryRepositoryTest {

    private val validGpx = """
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" creator="LocationLab">
          <trk><trkseg>
            <trkpt lat="37.422" lon="-122.084"><time>2026-12-05T10:00:00Z</time></trkpt>
            <trkpt lat="37.423" lon="-122.083"><time>2026-12-05T10:00:15Z</time></trkpt>
          </trkseg></trk>
        </gpx>
    """.trimIndent().toByteArray(StandardCharsets.UTF_8)

    @Test
    fun `imports, deduplicates by SHA-256, persists timing choice, and protects active items from deletion`(@TempDir tempDir: Path) {
        val repo = GpxLibraryRepository(tempDir)
        val first = repo.importGpx("morning-commute.gpx", validGpx)
        assertFalse(first.duplicate)
        assertEquals(GpxTimingMode.RECORDED, first.timingChoice)
        assertEquals(2, first.item.pointCount)
        assertEquals(15.0, first.item.recordedDurationSeconds)

        // Duplicate bytes return existing entry without creating a second record
        val second = repo.importGpx("duplicate-name.gpx", validGpx)
        assertTrue(second.duplicate)
        assertEquals(first.item.libraryId, second.item.libraryId)
        assertEquals(1, repo.listItems().size)

        // Persist user timing choice across restart
        assertTrue(repo.setTimingChoice(first.item.libraryId, GpxTimingMode.DYNAMIC))
        repo.close()

        val reopened = GpxLibraryRepository(tempDir)
        assertEquals(GpxTimingMode.DYNAMIC, reopened.getTimingChoice(first.item.libraryId))
        assertNotNull(reopened.readContentBytes(first.item.libraryId))

        // Active-session delete protection
        assertThrows(GpxItemInUseException::class.java) {
            reopened.deleteItem(first.item.libraryId, activeLibraryIds = setOf(first.item.libraryId))
        }
        assertNotNull(reopened.getItem(first.item.libraryId))

        // Delete once no longer active removes DB row and backing blob
        assertTrue(reopened.deleteItem(first.item.libraryId, activeLibraryIds = emptySet()))
        assertNull(reopened.getItem(first.item.libraryId))
        assertFalse(Files.exists(tempDir.resolve("blobs").resolve("${first.item.contentSha256}.gpx")))
        reopened.close()
    }

    @Test
    fun `reconciles crash artifacts and rejects XXE DOCTYPE payloads`(@TempDir tempDir: Path) {
        val repo = GpxLibraryRepository(tempDir)
        val imported = repo.importGpx("route.gpx", validGpx)
        repo.close()

        // Simulate crash artifacts: orphan staging temp file, orphan blob, and missing blob for DB row
        val orphanStaging = tempDir.resolve(".staging").resolve("crash.tmp")
        val orphanBlob = tempDir.resolve("blobs").resolve("0000000000000000000000000000000000000000000000000000000000000000.gpx")
        Files.writeString(orphanStaging, "partial")
        Files.writeString(orphanBlob, "orphan")
        Files.delete(tempDir.resolve("blobs").resolve("${imported.item.contentSha256}.gpx"))

        val recovered = GpxLibraryRepository(tempDir)
        assertFalse(Files.exists(orphanStaging))
        assertFalse(Files.exists(orphanBlob))
        assertNull(recovered.getItem(imported.item.libraryId))

        // XXE / DOCTYPE must be rejected before committing
        val xxePayload = """
            <?xml version="1.0"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <gpx><trk><trkseg><trkpt lat="37.0" lon="-122.0"/></trkseg></trk></gpx>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        assertThrows(GpxValidationException::class.java) {
            recovered.importGpx("xxe.gpx", xxePayload)
        }
        assertTrue(recovered.listItems().isEmpty())
        recovered.close()
    }
}
