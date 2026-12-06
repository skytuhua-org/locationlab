package org.locationlab.androidemulator.controller

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "GPX Replay",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    color = LabColors.InkPrimary,
                ),
            )
            Text(
                text = "Local only",
                style = MaterialTheme.typography.labelSmall.copy(color = LabColors.InkSecondary),
            )
        }

        // Import + persistent horizontal library pills (no Sample action, no raw point-count row)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Button(
                onClick = onImportClick,
                shape = RoundedCornerShape(LabRadii.Control),
                colors = ButtonDefaults.buttonColors(
                    containerColor = LabColors.Orange,
                    contentColor = Color.White,
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 44.dp)
                    .testTag("gpx_import_button"),
            ) {
                Text("Import", fontWeight = FontWeight.SemiBold)
            }

            if (uiState.gpxLibrary.isEmpty()) {
                Text(
                    text = "No GPX files imported",
                    style = MaterialTheme.typography.bodySmall.copy(color = LabColors.InkSecondary),
                )
            } else {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("gpx_library_pills"),
                ) {
                    items(uiState.gpxLibrary, key = { it.libraryId }) { item ->
                        val selected = uiState.selectedGpxId == item.libraryId
                        val isActiveItem = uiState.isSessionActive && uiState.activeGpxId == item.libraryId
                        Surface(
                            shape = RoundedCornerShape(LabRadii.Tile),
                            color = if (selected) LabColors.Orange.copy(alpha = 0.14f) else LabColors.ControlFill,
                            border = if (selected) BorderStroke(1.dp, LabColors.Orange.copy(alpha = 0.5f)) else null,
                            modifier = Modifier
                                .heightIn(min = 42.dp)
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
                                modifier = Modifier.padding(start = 10.dp, end = 2.dp),
                            ) {
                                Text(
                                    text = item.displayName,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.Medium,
                                        color = if (selected) LabColors.Orange else LabColors.InkPrimary,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                TextButton(
                                    onClick = { onRequestDeleteGpx(item) },
                                    enabled = !isActiveItem,
                                    contentPadding = PaddingValues(0.dp),
                                    modifier = Modifier
                                        .sizeIn(minWidth = 36.dp, minHeight = 36.dp)
                                        .testTag("gpx_delete_${item.libraryId}")
                                        .semantics { contentDescription = "Delete ${item.displayName}" },
                                ) {
                                    Text("×", color = LabColors.InkSecondary)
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
            Text(
                text = "Timing",
                style = MaterialTheme.typography.labelMedium.copy(color = LabColors.InkSecondary),
            )
            GpxOptionChip(
                label = "Recorded",
                selected = uiState.gpxTimingMode == GpxTimingMode.RECORDED,
                enabled = !locked,
                tag = "gpx_timing_recorded",
                onClick = { onTimingModeChange(GpxTimingMode.RECORDED) },
            )
            GpxOptionChip(
                label = "Dynamic",
                selected = uiState.gpxTimingMode == GpxTimingMode.DYNAMIC,
                enabled = !locked,
                tag = "gpx_timing_dynamic",
                onClick = { onTimingModeChange(GpxTimingMode.DYNAMIC) },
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
                Text("To Start", style = MaterialTheme.typography.bodySmall, color = LabColors.InkPrimary)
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
                Text("Return", style = MaterialTheme.typography.bodySmall, color = LabColors.InkPrimary)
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
                Text("Return to", style = MaterialTheme.typography.labelSmall, color = LabColors.InkSecondary)
                GpxOptionChip(
                    label = "Starting Location",
                    selected = uiState.gpxReturnTarget == ReturnTarget.STARTING_LOCATION,
                    enabled = !locked,
                    tag = "gpx_return_starting_location",
                    onClick = { onReturnTargetChange(ReturnTarget.STARTING_LOCATION) },
                )
                GpxOptionChip(
                    label = "GPX Start",
                    selected = uiState.gpxReturnTarget == ReturnTarget.GPX_START,
                    enabled = !locked,
                    tag = "gpx_return_gpx_start",
                    onClick = { onReturnTargetChange(ReturnTarget.GPX_START) },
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
                    colors = ButtonDefaults.buttonColors(containerColor = LabColors.Red),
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

@Composable
private fun GpxOptionChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (selected) LabColors.Orange.copy(alpha = 0.14f) else LabColors.ControlFill,
        border = if (selected) BorderStroke(1.dp, LabColors.Orange.copy(alpha = 0.5f)) else null,
        modifier = Modifier.testTag(tag),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
                color = if (selected) LabColors.Orange else LabColors.InkSecondary,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}
