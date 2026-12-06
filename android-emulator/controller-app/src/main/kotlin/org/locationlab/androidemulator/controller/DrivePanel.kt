package org.locationlab.androidemulator.controller

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import org.locationlab.androidemulator.protocol.PlaceResult
import java.util.Locale

@Composable
fun DrivePanel(
    uiState: ControllerUiState,
    onOriginModeChange: (Boolean) -> Unit,
    onDestinationQueryChange: (String) -> Unit,
    onSearchDestination: () -> Unit,
    onSelectDestination: (PlaceResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    val locked = uiState.arePreparationInputsLocked

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("drive_panel"),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Origin", style = MaterialTheme.typography.labelMedium)
            FilterChip(
                selected = uiState.driveUseCurrentLocation,
                onClick = { onOriginModeChange(true) },
                enabled = !locked,
                label = { Text("Current Location") },
                modifier = Modifier
                    .sizeIn(minHeight = 48.dp)
                    .testTag("drive_origin_current"),
            )
            FilterChip(
                selected = !uiState.driveUseCurrentLocation,
                onClick = { onOriginModeChange(false) },
                enabled = !locked,
                label = { Text("Selected Pin") },
                modifier = Modifier
                    .sizeIn(minHeight = 48.dp)
                    .testTag("drive_origin_pin"),
            )
        }

        if (!uiState.driveUseCurrentLocation) {
            val originText = uiState.driveOriginPin?.let { pin ->
                String.format(Locale.US, "Origin pin: %.5f, %.5f", pin.latitudeDegrees, pin.longitudeDegrees)
            } ?: "Tap map to set origin pin"
            Text(originText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = uiState.driveDestinationQuery,
                onValueChange = onDestinationQueryChange,
                enabled = !locked,
                singleLine = true,
                label = { Text("Destination search or tap map") },
                modifier = Modifier
                    .weight(1f)
                    .testTag("drive_destination_input"),
            )
            Button(
                onClick = onSearchDestination,
                enabled = !locked && uiState.driveDestinationQuery.isNotBlank(),
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("drive_search_button"),
            ) {
                Text("Find")
            }
        }

        uiState.driveDestinationResults.take(4).forEach { result ->
            Surface(
                tonalElevation = 1.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .sizeIn(minHeight = 48.dp)
                    .clickable(enabled = !locked) { onSelectDestination(result) },
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(result.name, style = MaterialTheme.typography.bodyMedium)
                    result.address?.let { addr ->
                        Text(addr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        val destText = uiState.driveDestinationPin?.let { pin ->
            String.format(Locale.US, "Destination: %.5f, %.5f", pin.latitudeDegrees, pin.longitudeDegrees)
        } ?: "Tap map to choose destination"
        Text(destText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        uiState.routePreview?.let { preview ->
            val km = preview.distanceMeters / 1000.0
            Text(
                text = String.format(
                    Locale.US,
                    "Route: %.2f km · %s",
                    km,
                    SpeedFormatting.formatDurationSeconds(preview.durationSeconds),
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
