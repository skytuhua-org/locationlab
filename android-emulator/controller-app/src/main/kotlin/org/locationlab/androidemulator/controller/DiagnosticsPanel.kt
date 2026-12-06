package org.locationlab.androidemulator.controller

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import org.locationlab.androidemulator.domain.DeviceMount
import org.locationlab.androidemulator.domain.SensorChannel
import java.util.Locale

/**
 * Replaces the scrollable sheet body inside the capped bottom sheet.
 * Strictly separates Planned, Submitted, Emulator Readback, and Controller-Observed values.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsPanel(
    uiState: ControllerUiState,
    onSelectMount: (DeviceMount) -> Unit,
    modifier: Modifier = Modifier,
) {
    val snapshot = uiState.snapshot
    val observed = uiState.observedTelemetry

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("diagnostics_panel"),
    ) {
        // 1. Device Mount selector
        Text("Device Mount", style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            DeviceMount.entries.forEach { mount ->
                val supported = uiState.motionProfile.supports(mount)
                FilterChip(
                    selected = uiState.deviceMount == mount,
                    onClick = { onSelectMount(mount) },
                    enabled = supported,
                    label = { Text(mount.name.lowercase().replaceFirstChar(Char::titlecase)) },
                    modifier = Modifier
                        .sizeIn(minHeight = 48.dp)
                        .testTag("mount_chip_${mount.name.lowercase()}"),
                )
            }
        }

        HorizontalDivider()

        // 2. Planned (from host timeline — NEVER copied into observed)
        Text("Planned (Host Timeline)", style = MaterialTheme.typography.labelLarge)
        val planned = snapshot?.plannedFrame
        Text(
            text = if (planned != null) {
                String.format(
                    Locale.US,
                    "Pos: %.5f, %.5f · %s · t=%.1fs",
                    planned.position.latitudeDegrees,
                    planned.position.longitudeDegrees,
                    SpeedFormatting.formatSpeedKmh(planned.speed),
                    planned.executionTimeSeconds,
                )
            } else {
                "No planned frame"
            },
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("diag_planned_value"),
        )

        HorizontalDivider()

        // 3. Submitted receipts
        Text("Submitted (Transport Receipts)", style = MaterialTheme.typography.labelLarge)
        val receipts = snapshot?.latestReceipts.orEmpty()
        if (receipts.isEmpty()) {
            Text(
                text = "No submitted receipts",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("diag_submitted_value"),
            )
        } else {
            Column(modifier = Modifier.testTag("diag_submitted_value")) {
                receipts.forEach { r ->
                    Text(
                        text = "${r.channel.name}: ${r.outcome.name}${r.errorCode?.let { " ($it)" } ?: ""}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        HorizontalDivider()

        // 4. Emulator Readback
        Text("Emulator Readback", style = MaterialTheme.typography.labelLarge)
        val readbacks = snapshot?.readbacks.orEmpty()
        if (readbacks.isEmpty()) {
            Text(
                text = "No emulator readback",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("diag_readback_value"),
            )
        } else {
            Column(modifier = Modifier.testTag("diag_readback_value")) {
                readbacks.forEach { rb ->
                    val vals = rb.values.joinToString(", ") { String.format(Locale.US, "%.3f", it) }
                    Text(
                        text = "${rb.channel.name} [${rb.availability.name}]: $vals",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        HorizontalDivider()

        // 5. Controller-Observed (strictly from Android LocationManager & SensorManager)
        Text("Controller-Observed (${observed.sourceLabel})", style = MaterialTheme.typography.labelLarge)
        val observedGpsText = observed.gps?.let { gps ->
            val speedStr = gps.speedMps?.let { SpeedFormatting.formatSpeedKmh(it) } ?: "absent"
            String.format(
                Locale.US,
                "GPS: %.5f, %.5f · speed=%s · t=%dns",
                gps.coordinate.latitudeDegrees,
                gps.coordinate.longitudeDegrees,
                speedStr,
                gps.guestElapsedRealtimeNanos,
            )
        } ?: if (observed.locationPermissionMissing) {
            "GPS: location permission not granted"
        } else {
            "GPS: awaiting Android LocationManager callback"
        }
        Text(
            text = observedGpsText,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("diag_observed_gps"),
        )

        // Live IMU magnitude tiles (guest-observed via Android SensorManager)
        val accelSample = observed.sensors[SensorChannel.ACCELEROMETER]
        val gyroSample = observed.sensors[SensorChannel.GYROSCOPE]
        val magSample = observed.sensors[SensorChannel.MAGNETOMETER]
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("diag_observed_imu_tiles"),
        ) {
            LabMetricTile(
                label = "Accel",
                value = accelSample?.let { String.format(Locale.US, "%.2f m/s²", it.magnitude()) } ?: "—",
                valueTag = "diag_observed_accel_mag",
                modifier = Modifier.weight(1f),
            )
            LabMetricTile(
                label = "Gyro",
                value = gyroSample?.let { String.format(Locale.US, "%.2f rad/s", it.magnitude()) } ?: "—",
                valueTag = "diag_observed_gyro_mag",
                modifier = Modifier.weight(1f),
            )
            LabMetricTile(
                label = "Mag",
                value = magSample?.let { String.format(Locale.US, "%.1f µT", it.magnitude()) } ?: "—",
                valueTag = "diag_observed_mag_mag",
                modifier = Modifier.weight(1f),
            )
        }

        listOf(
            SensorChannel.ACCELEROMETER,
            SensorChannel.GYROSCOPE,
            SensorChannel.MAGNETOMETER,
        ).forEach { channel ->
            val sample = observed.sensors[channel]
            val unit = when (channel) {
                SensorChannel.ACCELEROMETER -> "m/s²"
                SensorChannel.GYROSCOPE -> "rad/s"
                SensorChannel.MAGNETOMETER -> "µT"
                else -> ""
            }
            val text = if (sample != null) {
                val vals = sample.values.joinToString(", ") { String.format(Locale.US, "%.2f", it) }
                val magStr = if (channel == SensorChannel.MAGNETOMETER) {
                    String.format(Locale.US, "%.1f", sample.magnitude())
                } else {
                    String.format(Locale.US, "%.2f", sample.magnitude())
                }
                "${channel.name}: |v|=$magStr $unit · [$vals]"
            } else {
                "${channel.name}: awaiting SensorManager callback"
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("diag_observed_${channel.name.lowercase()}"),
            )
        }

        HorizontalDivider()

        // 6. Channel Ages
        val ages = snapshot?.channelAges.orEmpty()
        if (ages.isNotEmpty()) {
            Text("Channel Ages (ms)", style = MaterialTheme.typography.labelLarge)
            ages.forEach { age ->
                val subMs = age.submittedAgeNanos?.div(1_000_000L)?.toString() ?: "—"
                val rbMs = age.readbackAgeNanos?.div(1_000_000L)?.toString() ?: "—"
                val obsMs = age.observedAgeNanos?.div(1_000_000L)?.toString() ?: "—"
                Text(
                    text = "${age.channel.name}: sub=${subMs}ms · rb=${rbMs}ms · obs=${obsMs}ms",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            HorizontalDivider()
        }

        // 7. Capabilities & Restore Outcome
        val caps = uiState.diagnosticsReport?.capabilities
        Text("Capabilities", style = MaterialTheme.typography.labelLarge)
        Text(
            text = if (caps != null) {
                "Transport=${caps.primaryTransport.name} · FullSensors=${caps.supportsFullSyntheticSensors} · ReleaseQualified=${caps.sensorOverrideReleaseQualified}"
            } else {
                "No capability probe reported yet"
            },
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("diag_capabilities"),
        )

        snapshot?.restoreOutcome?.let { outcome ->
            HorizontalDivider()
            Text("Restore Outcome", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Loc=${outcome.locationRestored} · Sensors=${outcome.sensorValuesRestored} · Release=${outcome.overrideReleaseVerified} · Guest=${outcome.guestObservation.name}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("diag_restore_outcome"),
                )
            }
            if (outcome.residualUncertainty.isNotEmpty()) {
                Text(
                    text = "Uncertainty: ${outcome.residualUncertainty.joinToString("; ")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
