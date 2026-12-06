package org.locationlab.androidemulator.controller

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.locationlab.androidemulator.domain.GpxLibraryItem
import org.locationlab.androidemulator.domain.GpxTimingMode
import org.locationlab.androidemulator.domain.ReturnTarget

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GpxPanel(
    uiState: ControllerUiState,
    onImportClick: () -> Unit,
    onSelectGpx: (String) -> Unit,
    onRequestDeleteGpx: (GpxLibraryItem) -> Unit,
    onCancelDeleteGpx: () -> Unit,
    onConfirmDeleteGpx: () -> Unit,
    onTimingModeChange: (GpxTimingMode) -> Unit,
    onDynamicMaxSpeedChange: (String) -> Unit,
    onToStartChange: (Boolean) -> Unit,
    onReturnEnabledChange: (Boolean) -> Unit,
    onReturnTargetChange: (ReturnTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    val locked = uiState.arePreparationInputsLocked

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("gpx_panel"),
    ) {
        // Import + persistent horizontal library pills (no Sample action, no raw point-count row)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = onImportClick,
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("gpx_import_button"),
            ) {
                Text("Import")
            }

            if (uiState.gpxLibrary.isEmpty()) {
                Text(
                    text = "No GPX files imported",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("gpx_library_pills"),
                ) {
                    items(uiState.gpxLibrary, key = { it.libraryId }) { item ->
                        val selected = uiState.selectedGpxId == item.libraryId
                        val isActiveItem = uiState.isSessionActive && uiState.activeGpxId == item.libraryId
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            modifier = Modifier
                                .sizeIn(minHeight = 48.dp)
                                .testTag("gpx_pill_${item.libraryId}")
                                .combinedClickable(
                                    enabled = !locked,
                                    onClick = { onSelectGpx(item.libraryId) },
                                    onLongClick = { onRequestDeleteGpx(item) },
                                ),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(start = 12.dp, end = 4.dp),
                            ) {
                                Text(
                                    text = item.displayName,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                                TextButton(
                                    onClick = { onRequestDeleteGpx(item) },
                                    enabled = !isActiveItem,
                                    modifier = Modifier
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("gpx_delete_${item.libraryId}")
                                        .semantics { contentDescription = "Delete ${item.displayName}" },
                                ) {
                                    Text("×")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Recorded / Dynamic toggle (default Recorded)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Timing", style = MaterialTheme.typography.labelMedium)
            FilterChip(
                selected = uiState.gpxTimingMode == GpxTimingMode.RECORDED,
                onClick = { onTimingModeChange(GpxTimingMode.RECORDED) },
                enabled = !locked,
                label = { Text("Recorded") },
                modifier = Modifier
                    .sizeIn(minHeight = 48.dp)
                    .testTag("gpx_timing_recorded"),
            )
            FilterChip(
                selected = uiState.gpxTimingMode == GpxTimingMode.DYNAMIC,
                onClick = { onTimingModeChange(GpxTimingMode.DYNAMIC) },
                enabled = !locked,
                label = { Text("Dynamic") },
                modifier = Modifier
                    .sizeIn(minHeight = 48.dp)
                    .testTag("gpx_timing_dynamic"),
            )
        }

        // Dynamic max speed input in km/h (default 58 km/h)
        if (uiState.gpxTimingMode == GpxTimingMode.DYNAMIC) {
            OutlinedTextField(
                value = uiState.dynamicMaxSpeedInput,
                onValueChange = onDynamicMaxSpeedChange,
                enabled = !locked,
                singleLine = true,
                isError = uiState.dynamicMaxSpeedError != null,
                label = { Text("Max speed (km/h)") },
                supportingText = uiState.dynamicMaxSpeedError?.let { err -> { Text(err) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("dynamic_max_speed_input"),
            )
        }

        // To Start & Return connector toggles
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("To Start", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = uiState.gpxToStart,
                    onCheckedChange = onToStartChange,
                    enabled = !locked,
                    modifier = Modifier.testTag("gpx_to_start_switch"),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Return", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = uiState.gpxReturnEnabled,
                    onCheckedChange = onReturnEnabledChange,
                    enabled = !locked,
                    modifier = Modifier.testTag("gpx_return_switch"),
                )
            }
        }

        if (uiState.gpxReturnEnabled) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("gpx_return_target_row"),
            ) {
                Text("Return to", style = MaterialTheme.typography.labelMedium)
                FilterChip(
                    selected = uiState.gpxReturnTarget == ReturnTarget.STARTING_LOCATION,
                    onClick = { onReturnTargetChange(ReturnTarget.STARTING_LOCATION) },
                    enabled = !locked,
                    label = { Text("Starting Location") },
                    modifier = Modifier
                        .sizeIn(minHeight = 48.dp)
                        .testTag("gpx_return_starting_location"),
                )
                FilterChip(
                    selected = uiState.gpxReturnTarget == ReturnTarget.GPX_START,
                    onClick = { onReturnTargetChange(ReturnTarget.GPX_START) },
                    enabled = !locked,
                    label = { Text("GPX Start") },
                    modifier = Modifier
                        .sizeIn(minHeight = 48.dp)
                        .testTag("gpx_return_gpx_start"),
                )
            }
        }
    }

    // Delete confirmation dialog
    uiState.pendingDeleteGpx?.let { item ->
        AlertDialog(
            onDismissRequest = onCancelDeleteGpx,
            title = { Text("Delete GPX file?") },
            text = { Text("Remove '${item.displayName}' from the persistent library?") },
            confirmButton = {
                Button(
                    onClick = onConfirmDeleteGpx,
                    modifier = Modifier.testTag("gpx_delete_confirm"),
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onCancelDeleteGpx,
                    modifier = Modifier.testTag("gpx_delete_cancel"),
                ) {
                    Text("Cancel")
                }
            },
        )
    }
}
