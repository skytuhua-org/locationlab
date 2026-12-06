package org.locationlab.androidemulator.controller

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.protocol.PlaceResult
import java.util.Locale

@Composable
fun DrivePanel(
    uiState: ControllerUiState,
    onOriginModeChange: (Boolean) -> Unit,
    onTargetOrigin: () -> Unit = { onOriginModeChange(false) },
    onTargetDestination: () -> Unit = {},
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
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Drive Route",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    color = LabColors.InkPrimary,
                ),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CompactOriginChip(
                    label = "Current",
                    selected = uiState.driveUseCurrentLocation,
                    enabled = !locked,
                    tag = "drive_origin_current",
                    onClick = { onOriginModeChange(true) },
                )
                CompactOriginChip(
                    label = "Pin A",
                    selected = !uiState.driveUseCurrentLocation,
                    enabled = !locked,
                    tag = "drive_origin_pin",
                    onClick = { onOriginModeChange(false) },
                )
            }
        }

        LabSearchBar(
            query = uiState.driveDestinationQuery,
            placeholder = "Search destination",
            enabled = !locked,
            inputTag = "drive_destination_input",
            buttonTag = "drive_search_button",
            onQueryChange = onDestinationQueryChange,
            onSearch = onSearchDestination,
        )

        if (uiState.driveDestinationResults.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                uiState.driveDestinationResults.take(4).forEach { result ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(LabRadii.Tile))
                            .background(LabColors.ControlFill)
                            .clickable(enabled = !locked) { onSelectDestination(result) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = result.name,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Medium,
                                    color = LabColors.InkPrimary,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = result.address ?: String.format(
                                    Locale.US,
                                    "%.5f, %.5f",
                                    result.coordinate.latitudeDegrees,
                                    result.coordinate.longitudeDegrees,
                                ),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    color = LabColors.InkSecondary,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        // Side-by-side Origin A & Destination B cards matching iOS DrivingView.endpointSlot
        val originTargeted = !uiState.driveUseCurrentLocation &&
            (uiState.driveTapTarget == DriveTapTarget.ORIGIN || uiState.driveOriginPin == null)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            EndpointSlotCard(
                badge = "A",
                title = "Origin",
                badgeColor = LabColors.Green,
                isTargeted = originTargeted,
                enabled = !locked,
                subtitle = if (uiState.driveUseCurrentLocation) {
                    uiState.observedTelemetry.gps?.coordinate?.let { formatCoord(it) } ?: "Current GPS"
                } else {
                    uiState.driveOriginPin?.let { formatCoord(it) } ?: "Tap map"
                },
                onClick = onTargetOrigin,
                modifier = Modifier
                    .weight(1f)
                    .testTag("drive_origin_card"),
            )
            EndpointSlotCard(
                badge = "B",
                title = "Destination",
                badgeColor = LabColors.Red,
                isTargeted = !originTargeted,
                enabled = !locked,
                subtitle = uiState.driveDestinationPin?.let { formatCoord(it) } ?: "Tap map",
                onClick = onTargetDestination,
                modifier = Modifier
                    .weight(1f)
                    .testTag("drive_destination_card"),
            )
        }

        uiState.routePreview?.let { preview ->
            val km = preview.distanceMeters / 1000.0
            Surface(
                shape = RoundedCornerShape(LabRadii.Tile),
                color = LabColors.Blue.copy(alpha = 0.09f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = "Route ready",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            color = LabColors.Blue,
                        ),
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "%.2f km · %s",
                            km,
                            SpeedFormatting.formatDurationSeconds(preview.durationSeconds),
                        ),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            color = LabColors.InkSecondary,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactOriginChip(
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
        color = if (selected) LabColors.Blue.copy(alpha = 0.14f) else LabColors.ControlFill,
        border = if (selected) BorderStroke(1.dp, LabColors.Blue.copy(alpha = 0.45f)) else null,
        modifier = Modifier.testTag(tag),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
                color = if (selected) LabColors.Blue else LabColors.InkSecondary,
            ),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun EndpointSlotCard(
    badge: String,
    title: String,
    badgeColor: Color,
    isTargeted: Boolean,
    enabled: Boolean,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(LabRadii.Tile),
        color = LabColors.ControlFill,
        border = if (isTargeted) BorderStroke(1.dp, badgeColor.copy(alpha = 0.65f)) else null,
        modifier = modifier,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(badgeColor),
                ) {
                    Text(
                        text = badge,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        color = LabColors.InkPrimary,
                    ),
                    maxLines = 1,
                )
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    color = LabColors.InkSecondary,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun formatCoord(coord: GeoCoordinate): String =
    String.format(Locale.US, "%.4f, %.4f", coord.latitudeDegrees, coord.longitudeDegrees)
