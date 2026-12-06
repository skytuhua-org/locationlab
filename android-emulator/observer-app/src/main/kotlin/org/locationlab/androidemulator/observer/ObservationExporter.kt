package org.locationlab.androidemulator.observer

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.util.Locale

/**
 * Exports collected guest observations as JSONL into app-private storage for host verification.
 * Uses zero external dependencies to keep :observer-app completely independent.
 */
class ObservationExporter(
    private val exportDirectory: File,
) {
    fun exportJsonl(
        clockSample: GuestClockSample,
        sensorMetadata: List<SensorMetadata>,
        locations: List<LocationObservation>,
        sensors: List<SensorObservation>,
        clockAlignments: List<ClockAlignmentRecord> = emptyList(),
        fileName: String = "observer_${clockSample.wallEpochMillis}.jsonl",
    ): File {
        if (!exportDirectory.exists()) {
            exportDirectory.mkdirs()
        }
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val targetFile = File(exportDirectory, safeName)

        BufferedWriter(OutputStreamWriter(FileOutputStream(targetFile), Charsets.UTF_8)).use { writer ->
            writer.write(encodeClockSample(clockSample))
            writer.newLine()

            clockAlignments.forEach { alignment ->
                writer.write(encodeClockAlignment(alignment))
                writer.newLine()
            }

            sensorMetadata.forEach { meta ->
                writer.write(encodeSensorMetadata(meta))
                writer.newLine()
            }

            locations.forEach { loc ->
                writer.write(encodeLocation(loc))
                writer.newLine()
            }

            sensors.forEach { sensor ->
                writer.write(encodeSensorObservation(sensor))
                writer.newLine()
            }
        }
        return targetFile
    }

    companion object {
        fun encodeClockSample(sample: GuestClockSample): String =
            """{"record_type":"clock_sample","elapsed_realtime_nanos":${sample.elapsedRealtimeNanos},"uptime_millis":${sample.uptimeMillis},"wall_epoch_millis":${sample.wallEpochMillis}}"""

        fun encodeClockAlignment(record: ClockAlignmentRecord): String =
            """{"record_type":"clock_alignment","host_sent_nanos":${record.hostSentNanos},"guest_elapsed_realtime_nanos":${record.guestElapsedRealtimeNanos},"host_received_nanos":${record.hostReceivedNanos},"offset_nanos":${record.estimatedOffsetNanos},"uncertainty_nanos":${record.uncertaintyNanos}}"""

        fun encodeSensorMetadata(meta: SensorMetadata): String {
            val fields = mutableListOf(
                """"record_type":"sensor_metadata"""",
                """"sensor_type":${meta.sensorType}""",
                """"type_name":${jsonString(meta.typeName)}""",
                """"required_raw":${meta.isRequiredRaw}""",
                """"available":${meta.available}""",
                """"requested_period_us":${meta.requestedPeriodUs}""",
                """"requested_batch_latency_us":${meta.requestedBatchLatencyUs}""",
            )
            meta.name?.let { fields.add(""""name":${jsonString(it)}""") }
            meta.vendor?.let { fields.add(""""vendor":${jsonString(it)}""") }
            meta.version?.let { fields.add(""""version":$it""") }
            meta.maximumRange?.let { fields.add(""""maximum_range":${formatFloat(it)}""") }
            meta.resolution?.let { fields.add(""""resolution":${formatFloat(it)}""") }
            meta.minDelayUs?.let { fields.add(""""min_delay_us":$it""") }
            return "{${fields.joinToString(",")}}"
        }

        fun encodeLocation(loc: LocationObservation): String {
            val fields = mutableListOf(
                """"record_type":"location"""",
                """"received_elapsed_realtime_nanos":${loc.receivedElapsedRealtimeNanos}""",
                """"location_elapsed_realtime_nanos":${loc.locationElapsedRealtimeNanos}""",
                """"provider":${jsonString(loc.provider)}""",
                """"latitude":${formatDouble(loc.latitudeDegrees)}""",
                """"longitude":${formatDouble(loc.longitudeDegrees)}""",
                """"altitude_meters":${loc.altitudeMeters?.let(::formatDouble) ?: "null"}""",
                """"speed_mps":${loc.speedMps?.let(::formatFloat) ?: "null"}""",
                """"bearing_degrees":${loc.bearingDegrees?.let(::formatFloat) ?: "null"}""",
                """"accuracy_meters":${loc.accuracyMeters?.let(::formatFloat) ?: "null"}""",
            )
            return "{${fields.joinToString(",")}}"
        }

        fun encodeSensorObservation(obs: SensorObservation): String {
            val valuesArray = obs.values.joinToString(",", prefix = "[", postfix = "]") { formatFloat(it) }
            return """{"record_type":"sensor","sensor_type":${obs.sensorType},"type_name":${jsonString(obs.typeName)},"event_timestamp_nanos":${obs.eventTimestampNanos},"received_elapsed_realtime_nanos":${obs.receivedElapsedRealtimeNanos},"values":$valuesArray,"accuracy":${obs.accuracy}}"""
        }

        private fun formatDouble(value: Double): String =
            if (value.isFinite()) String.format(Locale.US, "%.8f", value) else "null"

        private fun formatFloat(value: Float): String =
            if (value.isFinite()) String.format(Locale.US, "%.6f", value) else "null"

        private fun jsonString(raw: String): String {
            val sb = StringBuilder(raw.length + 2)
            sb.append('"')
            for (ch in raw) {
                when (ch) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (ch.code < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
            sb.append('"')
            return sb.toString()
        }
    }
}
