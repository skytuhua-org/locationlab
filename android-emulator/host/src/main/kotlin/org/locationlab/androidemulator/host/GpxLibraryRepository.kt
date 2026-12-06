package org.locationlab.androidemulator.host

import org.locationlab.androidemulator.domain.GpxLibraryItem
import org.locationlab.androidemulator.domain.GpxTimingMode
import org.locationlab.androidemulator.gpx.BoundedGpxParser
import org.locationlab.androidemulator.gpx.GpxParseException
import org.locationlab.androidemulator.gpx.RecordedTimingResult
import org.locationlab.androidemulator.gpx.RecordedTimingValidator
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID

class GpxValidationException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

class GpxItemInUseException(message: String) : IllegalStateException(message)

data class ParsedGpxSummary(
    val trackCount: Int,
    val segmentCount: Int,
    val pointCount: Int,
    val hasCompleteTimestamps: Boolean,
    val recordedDurationSeconds: Double?,
)

/**
 * Plug-in interface for GPX metadata extraction and validation backed by `:gpx-core`'s [BoundedGpxParser].
 */
fun interface GpxMetadataExtractor {
    fun inspect(bytes: ByteArray): ParsedGpxSummary

    companion object {
        private val parser = BoundedGpxParser()

        /**
         * Bounded streaming XML inspector backed by `:gpx-core` [BoundedGpxParser] and
         * [RecordedTimingValidator], rejecting XXE/DOCTYPE, oversized counts, and malformed input.
         */
        val DEFAULT = GpxMetadataExtractor { bytes ->
            val doc = try {
                parser.parse(bytes)
            } catch (e: GpxParseException) {
                throw GpxValidationException("Invalid or unsafe GPX XML (${e.code}): ${e.message}", e)
            }
            val primarySegment = doc.selectSegment(0, 0)
            val timingResult = primarySegment?.let { RecordedTimingValidator.validate(it) }
            val validTiming = timingResult as? RecordedTimingResult.Valid
            val hasCompleteTimestamps = validTiming != null
            val durationSec = validTiming?.durationSeconds
            ParsedGpxSummary(
                trackCount = doc.tracks.size.coerceAtLeast(if (doc.routes.isNotEmpty()) 1 else 0),
                segmentCount = doc.totalSegmentCount,
                pointCount = doc.totalPointCount,
                hasCompleteTimestamps = hasCompleteTimestamps,
                recordedDurationSeconds = durationSec,
            )
        }
    }
}

data class GpxImportResult(
    val item: GpxLibraryItem,
    val duplicate: Boolean,
    val timingChoice: GpxTimingMode,
)

/**
 * SQLite-backed durable per-user GPX library with:
 * - SHA-256 content deduplication
 * - Atomic file staging (temp file + fsync + atomic rename)
 * - Crash reconciliation on startup (cleans orphan staging files, orphan blobs, and dangling DB rows)
 * - Persisted per-item timing choice (defaulting to [GpxTimingMode.RECORDED])
 * - Active-session delete protection
 */
class GpxLibraryRepository(
    private val storageDir: Path,
    private val dbPath: Path = storageDir.resolve("gpx_library.sqlite"),
    private val metadataExtractor: GpxMetadataExtractor = GpxMetadataExtractor.DEFAULT,
    private val activeLibraryIdsProvider: () -> Set<String> = { emptySet() },
    private val wallClockMillis: () -> Long = System::currentTimeMillis,
) : Closeable {

    private val stagingDir: Path = storageDir.resolve(".staging")
    private val blobsDir: Path = storageDir.resolve("blobs")
    private val connection: Connection

    init {
        Files.createDirectories(storageDir)
        Files.createDirectories(stagingDir)
        Files.createDirectories(blobsDir)
        connection = DriverManager.getConnection("jdbc:sqlite:${dbPath.toAbsolutePath()}")
        configureDatabase()
        reconcile()
    }

    private fun configureDatabase() {
        connection.createStatement().use { stmt ->
            stmt.execute("PRAGMA journal_mode=WAL;")
            stmt.execute("PRAGMA synchronous=FULL;")
            stmt.execute("PRAGMA foreign_keys=ON;")
            stmt.execute(
                """
                CREATE TABLE IF NOT EXISTS gpx_library (
                    library_id TEXT PRIMARY KEY,
                    display_name TEXT NOT NULL,
                    content_sha256 TEXT NOT NULL UNIQUE,
                    size_bytes INTEGER NOT NULL,
                    imported_at_epoch_millis INTEGER NOT NULL,
                    schema_version INTEGER NOT NULL,
                    track_count INTEGER NOT NULL,
                    segment_count INTEGER NOT NULL,
                    point_count INTEGER NOT NULL,
                    has_complete_timestamps INTEGER NOT NULL,
                    recorded_duration_seconds REAL,
                    timing_choice TEXT NOT NULL DEFAULT 'RECORDED'
                );
                """.trimIndent(),
            )
        }
    }

    /**
     * Reconciles filesystem and SQLite state after an unclean shutdown:
     * 1. Deletes all stale temp files in `.staging/`.
     * 2. Removes DB rows whose backing blob file is missing on disk.
     * 3. Removes orphan blob files on disk not referenced by any DB row.
     */
    @Synchronized
    fun reconcile() {
        if (Files.isDirectory(stagingDir)) {
            Files.list(stagingDir).use { stream ->
                stream.forEach { file -> runCatching { Files.deleteIfExists(file) } }
            }
        }

        val dbHashes = mutableMapOf<String, String>()
        connection.prepareStatement("SELECT library_id, content_sha256 FROM gpx_library").use { ps ->
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    dbHashes[rs.getString(1)] = rs.getString(2)
                }
            }
        }

        val missingIds = dbHashes.filterValues { sha -> !Files.isRegularFile(blobPath(sha)) }.keys
        if (missingIds.isNotEmpty()) {
            connection.prepareStatement("DELETE FROM gpx_library WHERE library_id = ?").use { ps ->
                for (id in missingIds) {
                    ps.setString(1, id)
                    ps.executeUpdate()
                }
            }
        }

        val validHashes = dbHashes.values.filter { Files.isRegularFile(blobPath(it)) }.toSet()
        if (Files.isDirectory(blobsDir)) {
            Files.list(blobsDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { file ->
                    val name = file.fileName.toString()
                    val sha = name.removeSuffix(".gpx")
                    if (!name.endsWith(".gpx") || sha !in validHashes) {
                        runCatching { Files.deleteIfExists(file) }
                    }
                }
            }
        }
    }

    @Synchronized
    fun importGpx(displayName: String, rawBytes: ByteArray): GpxImportResult {
        require(displayName.isNotBlank() && displayName.length <= 256) { "Invalid displayName." }
        if (rawBytes.isEmpty() || rawBytes.size.toLong() > GpxLibraryItem.MAX_FILE_BYTES) {
            throw GpxValidationException("GPX file size ${rawBytes.size} exceeds allowed bounds (1..${GpxLibraryItem.MAX_FILE_BYTES}).")
        }

        val sha256 = sha256Hex(rawBytes)
        findBySha256(sha256)?.let { existing ->
            val timing = getTimingChoice(existing.libraryId) ?: GpxTimingMode.RECORDED
            return GpxImportResult(item = existing, duplicate = true, timingChoice = timing)
        }

        val summary = metadataExtractor.inspect(rawBytes)
        val libraryId = "gpx-${UUID.randomUUID()}"
        val now = wallClockMillis()
        val item = GpxLibraryItem(
            libraryId = libraryId,
            displayName = displayName.trim(),
            contentSha256 = sha256,
            sizeBytes = rawBytes.size.toLong(),
            importedAtEpochMillis = now,
            schemaVersion = CURRENT_SCHEMA_VERSION,
            trackCount = summary.trackCount,
            segmentCount = summary.segmentCount,
            pointCount = summary.pointCount,
            hasCompleteTimestamps = summary.hasCompleteTimestamps,
            recordedDurationSeconds = summary.recordedDurationSeconds,
        )

        val targetBlob = blobPath(sha256)
        stageAndMoveAtomically(rawBytes, targetBlob)

        try {
            connection.autoCommit = false
            connection.prepareStatement(
                """
                INSERT INTO gpx_library (
                    library_id, display_name, content_sha256, size_bytes,
                    imported_at_epoch_millis, schema_version, track_count,
                    segment_count, point_count, has_complete_timestamps,
                    recorded_duration_seconds, timing_choice
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, item.libraryId)
                ps.setString(2, item.displayName)
                ps.setString(3, item.contentSha256)
                ps.setLong(4, item.sizeBytes)
                ps.setLong(5, item.importedAtEpochMillis)
                ps.setInt(6, item.schemaVersion)
                ps.setInt(7, item.trackCount)
                ps.setInt(8, item.segmentCount)
                ps.setInt(9, item.pointCount)
                ps.setInt(10, if (item.hasCompleteTimestamps) 1 else 0)
                if (item.recordedDurationSeconds != null) {
                    ps.setDouble(11, item.recordedDurationSeconds!!)
                } else {
                    ps.setNull(11, java.sql.Types.REAL)
                }
                ps.setString(12, GpxTimingMode.RECORDED.name)
                ps.executeUpdate()
            }
            connection.commit()
        } catch (e: Exception) {
            runCatching { connection.rollback() }
            runCatching { Files.deleteIfExists(targetBlob) }
            throw e
        } finally {
            connection.autoCommit = true
        }

        return GpxImportResult(item = item, duplicate = false, timingChoice = GpxTimingMode.RECORDED)
    }

    @Synchronized
    fun listItems(): List<GpxLibraryItem> {
        val items = mutableListOf<GpxLibraryItem>()
        connection.prepareStatement(
            "SELECT * FROM gpx_library ORDER BY imported_at_epoch_millis DESC, library_id ASC",
        ).use { ps ->
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    items += readRow(rs)
                }
            }
        }
        return items
    }

    @Synchronized
    fun getItem(libraryId: String): GpxLibraryItem? {
        connection.prepareStatement("SELECT * FROM gpx_library WHERE library_id = ?").use { ps ->
            ps.setString(1, libraryId)
            ps.executeQuery().use { rs ->
                return if (rs.next()) readRow(rs) else null
            }
        }
    }

    @Synchronized
    fun readContentBytes(libraryId: String): ByteArray? {
        val item = getItem(libraryId) ?: return null
        val path = blobPath(item.contentSha256)
        return if (Files.isRegularFile(path)) Files.readAllBytes(path) else null
    }

    @Synchronized
    fun getTimingChoice(libraryId: String): GpxTimingMode? {
        connection.prepareStatement("SELECT timing_choice FROM gpx_library WHERE library_id = ?").use { ps ->
            ps.setString(1, libraryId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return null
                return runCatching { GpxTimingMode.valueOf(rs.getString(1)) }.getOrDefault(GpxTimingMode.RECORDED)
            }
        }
    }

    @Synchronized
    fun setTimingChoice(libraryId: String, timing: GpxTimingMode): Boolean {
        connection.prepareStatement("UPDATE gpx_library SET timing_choice = ? WHERE library_id = ?").use { ps ->
            ps.setString(1, timing.name)
            ps.setString(2, libraryId)
            return ps.executeUpdate() > 0
        }
    }

    @Synchronized
    fun deleteItem(libraryId: String, activeLibraryIds: Set<String> = activeLibraryIdsProvider()): Boolean {
        if (libraryId in activeLibraryIds) {
            throw GpxItemInUseException("Cannot delete GPX item '$libraryId' while it is used by an active session.")
        }
        val item = getItem(libraryId) ?: return false

        connection.prepareStatement("DELETE FROM gpx_library WHERE library_id = ?").use { ps ->
            ps.setString(1, libraryId)
            ps.executeUpdate()
        }

        // Delete backing blob if no remaining references exist
        val remainingRefs = connection.prepareStatement(
            "SELECT COUNT(*) FROM gpx_library WHERE content_sha256 = ?",
        ).use { ps ->
            ps.setString(1, item.contentSha256)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }
        if (remainingRefs == 0) {
            runCatching { Files.deleteIfExists(blobPath(item.contentSha256)) }
        }
        return true
    }

    override fun close() {
        runCatching { connection.close() }
    }

    private fun findBySha256(sha256: String): GpxLibraryItem? {
        connection.prepareStatement("SELECT * FROM gpx_library WHERE content_sha256 = ?").use { ps ->
            ps.setString(1, sha256)
            ps.executeQuery().use { rs ->
                return if (rs.next()) readRow(rs) else null
            }
        }
    }

    private fun readRow(rs: java.sql.ResultSet): GpxLibraryItem {
        val rawDur = rs.getObject("recorded_duration_seconds")
        val duration = when (rawDur) {
            is Number -> rawDur.toDouble()
            else -> null
        }
        return GpxLibraryItem(
            libraryId = rs.getString("library_id"),
            displayName = rs.getString("display_name"),
            contentSha256 = rs.getString("content_sha256"),
            sizeBytes = rs.getLong("size_bytes"),
            importedAtEpochMillis = rs.getLong("imported_at_epoch_millis"),
            schemaVersion = rs.getInt("schema_version"),
            trackCount = rs.getInt("track_count"),
            segmentCount = rs.getInt("segment_count"),
            pointCount = rs.getInt("point_count"),
            hasCompleteTimestamps = rs.getInt("has_complete_timestamps") != 0,
            recordedDurationSeconds = duration,
        )
    }

    private fun blobPath(sha256: String): Path = blobsDir.resolve("$sha256.gpx")

    private fun stageAndMoveAtomically(bytes: ByteArray, destination: Path) {
        val tmp = stagingDir.resolve("${UUID.randomUUID()}.tmp")
        try {
            FileChannel.open(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { ch ->
                val buf = ByteBuffer.wrap(bytes)
                while (buf.hasRemaining()) {
                    ch.write(buf)
                }
                ch.force(true)
            }
            try {
                Files.move(tmp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(tmp, destination, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            runCatching { Files.deleteIfExists(tmp) }
            throw e
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}
