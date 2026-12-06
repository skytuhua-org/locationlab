package org.locationlab.androidemulator.controller

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.locationlab.androidemulator.protocol.PlaceResult
import java.util.Locale

@Composable
fun HoldPanel(
    uiState: ControllerUiState,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onSelectPlace: (PlaceResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    val locked = uiState.arePreparationInputsLocked

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("hold_panel"),
    ) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Hold Location",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    color = LabColors.InkPrimary,
                ),
            )
            Text(
                text = "Tap map or search",
                style = MaterialTheme.typography.labelSmall.copy(color = LabColors.InkSecondary),
            )
        }

        LabSearchBar(
            query = uiState.holdQuery,
            placeholder = "Search for a place",
            enabled = !locked,
            inputTag = "hold_search_input",
            buttonTag = "hold_search_button",
            onQueryChange = onQueryChange,
            onSearch = onSearch,
        )

        if (uiState.holdSearchResults.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                uiState.holdSearchResults.take(4).forEach { result ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(LabRadii.Tile))
                            .background(LabColors.ControlFill)
                            .clickable(enabled = !locked) { onSelectPlace(result) }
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

        val pinText = uiState.selectedHoldPin?.let { pin ->
            String.format(Locale.US, "Selected: %.5f, %.5f", pin.latitudeDegrees, pin.longitudeDegrees)
        } ?: "Tap the map or search to set a pin"

        Text(
            text = pinText,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                color = LabColors.InkSecondary,
            ),
            modifier = Modifier.testTag("hold_pin_coords"),
        )
    }
}
