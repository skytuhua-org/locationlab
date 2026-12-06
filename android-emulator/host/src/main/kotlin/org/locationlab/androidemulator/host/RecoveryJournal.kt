package org.locationlab.androidemulator.host

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.locationlab.androidemulator.bridge.CapturedPhysicalModel
import org.locationlab.androidemulator.bridge.EmulatorIdentity
import org.locationlab.androidemulator.domain.RestoreOutcome
import org.locationlab.androidemulator.domain.SessionIdentity
import org.locationlab.androidemulator.domain.StartingBaseline
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

class UnresolvedRestoreException(message: String) : IllegalStateException(message)

@Serializable
enum class JournalStatus {
    ACTIVE,
    RESTORING,
    RESTORED,
    RESTORE_UNCONFIRMED,
}

@Serializable
data class SerializablePhysicalModel(
    val position: List<Double>? = null,
    val rotation: List<Double>? = null,
    val magneticField: List<Double>? = null,
    val velocity: List<Double>? = null,
) {
    fun toCaptured(): CapturedPhysicalModel = CapturedPhysicalModel(
        position = position,
        rotation = rotation,
        magneticField = magneticField,
        velocity = velocity,
    )

    companion object {
        fun from(model: CapturedPhysicalModel?): SerializablePhysicalModel? = model?.let {
            SerializablePhysicalModel(
                position = it.position,
                rotation = it.rotation,
                magneticField = it.magneticField,
                velocity = it.velocity,
            )
        }
    }
}

@Serializable
data class RecoveryJournalRecord(
    val schemaVersion: Int = 1,
    val sessionIdentity: SessionIdentity,
    val emulatorIdentity: EmulatorIdentity,
    val startingBaseline: StartingBaseline,
    val physicalModel: SerializablePhysicalModel? = null,
    val sensorsWereActive: Boolean,
    val status: JournalStatus,
    val unresolved: Boolean,
    val restoreOutcome: RestoreOutcome? = null,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
)

/**
 * Durable crash-safe recovery journal stored as an atomically replaced JSON file
 * (write temp file -> fsync -> atomic rename).
 *
 * Guarantees:
 * - Immutable [StartingBaseline] is persisted before any emulator mutation.
 * - Blocks starting a new session while an unresolved restore exists.
 * - Never overwrites [StartingBaseline] on mode changes, Drive Back, or reconnects.
 * - Clears the unresolved marker ONLY when restore is fully established.
 */
class RecoveryJournal(
    private val journalFile: Path,
    private val wallClockMillis: () -> Long = System::currentTimeMillis,
) {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    init {
        Files.createDirectories(journalFile.parent)
        cleanupOrphanTempFiles()
    }

    @Synchronized
    fun load(): RecoveryJournalRecord? {
        if (!Files.exists(journalFile)) return null
        val content = Files.readString(journalFile, StandardCharsets.UTF_8)
        if (content.isBlank()) return null
        return json.decodeFromString(RecoveryJournalRecord.serializer(), content)
    }

    @Synchronized
    fun hasUnresolvedRestore(): Boolean = load()?.unresolved == true

    @Synchronized
    fun beginSession(
        sessionIdentity: SessionIdentity,
        emulatorIdentity: EmulatorIdentity,
        startingBaseline: StartingBaseline,
        physicalModel: CapturedPhysicalModel? = null,
        sensorsWereActive: Boolean,
    ): RecoveryJournalRecord {
        val existing = load()
        if (existing != null && existing.unresolved) {
            throw UnresolvedRestoreException(
                "Cannot start a new session while previous session '${existing.sessionIdentity.sessionId}' " +
                    "has an unresolved restore (status=${existing.status}).",
            )
        }
        val now = wallClockMillis()
        val record = RecoveryJournalRecord(
            sessionIdentity = sessionIdentity,
            emulatorIdentity = emulatorIdentity,
            startingBaseline = startingBaseline,
            physicalModel = SerializablePhysicalModel.from(physicalModel),
            sensorsWereActive = sensorsWereActive,
            status = JournalStatus.ACTIVE,
            unresolved = true,
            restoreOutcome = null,
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        )
        writeAtomically(record)
        return record
    }

    /**
     * Updates active session generation/revision or sensor-active flag without ever mutating [StartingBaseline].
     */
    @Synchronized
    fun updateActiveSession(
        sessionIdentity: SessionIdentity,
        sensorsWereActive: Boolean? = null,
    ): RecoveryJournalRecord {
        val existing = load()
            ?: throw IllegalStateException("No active recovery journal record exists to update.")
        val updated = existing.copy(
            sessionIdentity = sessionIdentity,
            sensorsWereActive = sensorsWereActive ?: existing.sensorsWereActive,
            updatedAtEpochMillis = wallClockMillis(),
        )
        writeAtomically(updated)
        return updated
    }

    @Synchronized
    fun markRestoring(sessionIdentity: SessionIdentity): RecoveryJournalRecord {
        val existing = load()
            ?: throw IllegalStateException("No recovery journal record exists to mark as restoring.")
        val updated = existing.copy(
            sessionIdentity = sessionIdentity,
            status = JournalStatus.RESTORING,
            unresolved = true,
            updatedAtEpochMillis = wallClockMillis(),
        )
        writeAtomically(updated)
        return updated
    }

    @Synchronized
    fun recordRestoreOutcome(outcome: RestoreOutcome): RecoveryJournalRecord {
        val existing = load()
            ?: throw IllegalStateException("No recovery journal record exists to record restore outcome.")
        val fullyRestored = outcome.isFullyRestored
        val updated = existing.copy(
            sessionIdentity = outcome.identity,
            status = if (fullyRestored) JournalStatus.RESTORED else JournalStatus.RESTORE_UNCONFIRMED,
            unresolved = !fullyRestored,
            restoreOutcome = outcome,
            updatedAtEpochMillis = wallClockMillis(),
        )
        writeAtomically(updated)
        return updated
    }

    private fun writeAtomically(record: RecoveryJournalRecord) {
        val dir = journalFile.parent
        Files.createDirectories(dir)
        val tmpFile = dir.resolve("${journalFile.fileName}.${UUID.randomUUID()}.tmp")
        val payload = json.encodeToString(RecoveryJournalRecord.serializer(), record)
            .toByteArray(StandardCharsets.UTF_8)

        try {
            FileChannel.open(
                tmpFile,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
            ).use { channel ->
                val buffer = ByteBuffer.wrap(payload)
                while (buffer.hasRemaining()) {
                    channel.write(buffer)
                }
                channel.force(true)
            }
            try {
                Files.move(
                    tmpFile,
                    journalFile,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(tmpFile, journalFile, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            runCatching { Files.deleteIfExists(tmpFile) }
            throw e
        }
    }

    private fun cleanupOrphanTempFiles() {
        val dir = journalFile.parent ?: return
        if (!Files.isDirectory(dir)) return
        val prefix = "${journalFile.fileName}."
        Files.list(dir).use { stream ->
            stream.filter { file ->
                val name = file.fileName.toString()
                name.startsWith(prefix) && name.endsWith(".tmp")
            }.forEach { orphan ->
                runCatching { Files.deleteIfExists(orphan) }
            }
        }
    }
}
