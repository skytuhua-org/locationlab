package org.locationlab.androidemulator.controller

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Button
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
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = uiState.holdQuery,
                onValueChange = onQueryChange,
                enabled = !locked,
                singleLine = true,
                label = { Text("Search place or tap map") },
                modifier = Modifier
                    .weight(1f)
                    .testTag("hold_search_input"),
            )
            Button(
                onClick = onSearch,
                enabled = !locked && uiState.holdQuery.isNotBlank(),
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("hold_search_button"),
            ) {
                Text("Find")
            }
        }

        uiState.holdSearchResults.take(4).forEach { result ->
            Surface(
                tonalElevation = 1.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .sizeIn(minHeight = 48.dp)
                    .clickable(enabled = !locked) { onSelectPlace(result) },
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(result.name, style = MaterialTheme.typography.bodyMedium)
                    result.address?.let { addr ->
                        Text(addr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        val pinText = uiState.selectedHoldPin?.let { pin ->
            String.format(Locale.US, "Pin: %.5f, %.5f", pin.latitudeDegrees, pin.longitudeDegrees)
        } ?: "Tap map to select a Hold coordinate"

        Text(
            text = pinText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("hold_pin_coords"),
        )
    }
}
