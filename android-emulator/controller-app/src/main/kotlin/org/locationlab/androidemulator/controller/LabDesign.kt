package org.locationlab.androidemulator.controller

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object LabColors {
    val Blue = Color(0xFF007AFF)
    val Orange = Color(0xFFFF9500)
    val Red = Color(0xFFFF3B30)
    val Green = Color(0xFF34C759)
    val FrostedCard = Color(0xF5FFFFFF)
    val FrostedPill = Color(0xEBFFFFFF)
    val HairlineBorder = Color(0x18000000)
    val ControlFill = Color(0xFFF2F2F7)
    val SecondaryCardFill = Color(0xB8F2F2F7)
    val InkPrimary = Color(0xFF1C1C1E)
    val InkSecondary = Color(0xFF6E6E73)
    val InkTertiary = Color(0xFFAEAEB2)
}

object LabRadii {
    val Sheet: Dp = 24.dp
    val Card: Dp = 14.dp
    val Control: Dp = 12.dp
    val Tile: Dp = 10.dp
}

private val LabLightColorScheme = lightColorScheme(
    primary = LabColors.Blue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE5F1FF),
    onPrimaryContainer = LabColors.Blue,
    secondary = LabColors.Orange,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFF3E0),
    onSecondaryContainer = Color(0xFFB25E00),
    tertiary = LabColors.Green,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE8F8ED),
    onTertiaryContainer = Color(0xFF1B7A34),
    error = LabColors.Red,
    onError = Color.White,
    background = Color(0xFFF2F2F7),
    onBackground = LabColors.InkPrimary,
    surface = Color.White,
    onSurface = LabColors.InkPrimary,
    surfaceVariant = LabColors.ControlFill,
    onSurfaceVariant = LabColors.InkSecondary,
    outline = Color(0x33000000),
    outlineVariant = Color(0x1A000000),
)

@Composable
fun LabTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LabLightColorScheme,
        content = content,
    )
}

@Composable
fun LabFloatingCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = LabRadii.Sheet,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(cornerRadius),
        color = LabColors.FrostedCard,
        border = BorderStroke(0.75.dp, LabColors.HairlineBorder),
        shadowElevation = 10.dp,
        modifier = modifier,
        content = content,
    )
}

@Composable
fun LabStatusPill(
    text: String,
    dotColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = CircleShape,
        color = LabColors.FrostedPill,
        border = BorderStroke(0.75.dp, LabColors.HairlineBorder),
        shadowElevation = 4.dp,
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Medium,
                    color = LabColors.InkPrimary,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun LabFloatingCircleButton(
    glyph: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LabColors.InkPrimary,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = LabColors.FrostedPill,
        border = BorderStroke(0.75.dp, LabColors.HairlineBorder),
        shadowElevation = 6.dp,
        modifier = modifier
            .size(44.dp)
            .semantics { contentDescription = description },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = glyph,
                style = TextStyle(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tint,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
fun LabMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueTag: String? = null,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier
            .clip(RoundedCornerShape(LabRadii.Tile))
            .background(LabColors.ControlFill)
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Medium,
                color = LabColors.InkSecondary,
            ),
            maxLines = 1,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall.copy(
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                color = LabColors.InkPrimary,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (valueTag != null) Modifier.testTag(valueTag) else Modifier,
        )
    }
}

@Composable
fun LabPrimaryActionButton(
    title: String,
    tint: Color = LabColors.Blue,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(LabRadii.Card),
        colors = ButtonDefaults.buttonColors(
            containerColor = tint,
            contentColor = Color.White,
            disabledContainerColor = LabColors.ControlFill,
            disabledContentColor = LabColors.InkTertiary,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            maxLines = 1,
        )
    }
}

@Composable
fun LabSearchBar(
    query: String,
    placeholder: String,
    enabled: Boolean,
    inputTag: String,
    buttonTag: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val canSearch = enabled && query.isNotBlank()
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 42.dp)
                .clip(RoundedCornerShape(LabRadii.Control))
                .background(LabColors.ControlFill)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Box(modifier = Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium.copy(color = LabColors.InkSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    enabled = enabled,
                    singleLine = true,
                    textStyle = TextStyle(
                        fontSize = 14.sp,
                        color = LabColors.InkPrimary,
                    ),
                    cursorBrush = SolidColor(LabColors.Blue),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { if (canSearch) onSearch() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(inputTag),
                )
            }
            if (query.isNotEmpty() && enabled) {
                Text(
                    text = "×",
                    style = TextStyle(
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = LabColors.InkSecondary,
                    ),
                    modifier = Modifier
                        .clickable { onQueryChange("") }
                        .padding(horizontal = 4.dp),
                )
            }
        }

        Surface(
            onClick = { if (canSearch) onSearch() },
            enabled = canSearch,
            shape = RoundedCornerShape(LabRadii.Control),
            color = if (canSearch) LabColors.Blue else LabColors.ControlFill,
            modifier = Modifier
                .sizeIn(minWidth = 68.dp, minHeight = 42.dp)
                .testTag(buttonTag),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "Search",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        color = if (canSearch) Color.White else LabColors.InkSecondary,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}
