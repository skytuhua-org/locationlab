package org.locationlab.androidemulator.controller

import android.view.ViewGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import java.util.Locale

@Composable
fun MapScreen(
    uiState: ControllerUiState,
    bottomPadding: Dp,
    onMapTap: (GeoCoordinate) -> Unit,
    onUserPan: () -> Unit,
    onRecenter: () -> Unit,
    onCycleMapStyle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedPin = when (uiState.selectedMode) {
        org.locationlab.androidemulator.domain.SimulationMode.HOLD -> uiState.selectedHoldPin
        org.locationlab.androidemulator.domain.SimulationMode.DRIVE -> uiState.driveDestinationPin ?: uiState.driveOriginPin
        org.locationlab.androidemulator.domain.SimulationMode.GPX -> null
    }
    val plannedPos = uiState.snapshot?.plannedFrame?.position
    val observedPos = uiState.observedTelemetry.gps?.coordinate
    val polyline = uiState.routePreview?.geometry ?: emptyList()

    val focusTarget = plannedPos ?: selectedPin ?: observedPos ?: DEFAULT_MAP_CENTER

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("map_screen"),
    ) {
        val styleUrl = uiState.mapStyle.styleUrl
        if (styleUrl != null) {
            MapLibreNativeSurface(
                styleUrl = styleUrl,
                focusTarget = focusTarget,
                manualPanActive = uiState.manualPanActive,
                bottomPadding = bottomPadding,
                onMapTap = onMapTap,
                onUserPan = onUserPan,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            OfflineMapCanvas(
                focusTarget = focusTarget,
                manualPanActive = uiState.manualPanActive,
                bottomPadding = bottomPadding,
                selectedPin = selectedPin,
                plannedPosition = plannedPos,
                observedPosition = observedPos,
                polyline = polyline,
                mapStyle = uiState.mapStyle,
                onMapTap = onMapTap,
                onUserPan = onUserPan,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Compact legend when planned & observed markers are both visible
        if (plannedPos != null || observedPos != null) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    if (plannedPos != null) {
                        Text(
                            text = "Planned",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF1565C0),
                        )
                    }
                    if (observedPos != null) {
                        Text(
                            text = "Observed",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF2E7D32),
                        )
                    }
                }
            }
        }

        // Compact recenter and map-style floating controls above the bottom sheet
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.End,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 12.dp, bottom = bottomPadding + 12.dp),
        ) {
            FilledTonalButton(
                onClick = onCycleMapStyle,
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("map_style_button")
                    .semantics { contentDescription = "Switch map style (${uiState.mapStyle.label})" },
            ) {
                Text(uiState.mapStyle.label, style = MaterialTheme.typography.labelMedium)
            }
            FilledTonalButton(
                onClick = onRecenter,
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("map_recenter_button")
                    .semantics { contentDescription = "Recenter map" },
            ) {
                Text("Recenter", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun MapLibreNativeSurface(
    styleUrl: String,
    focusTarget: GeoCoordinate,
    manualPanActive: Boolean,
    bottomPadding: Dp,
    onMapTap: (GeoCoordinate) -> Unit,
    onUserPan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    val bottomPaddingPx = with(density) { bottomPadding.roundToPx() }

    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            onCreate(null)
        }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onDestroy()
        }
    }

    LaunchedEffect(focusTarget, manualPanActive, bottomPaddingPx) {
        if (!manualPanActive) {
            mapView.getMapAsync { map ->
                val target = LatLng(focusTarget.latitudeDegrees, focusTarget.longitudeDegrees)
                val position = CameraPosition.Builder()
                    .target(target)
                    .zoom(14.0)
                    .padding(0.0, 0.0, 0.0, bottomPaddingPx.toDouble())
                    .build()
                map.animateCamera(CameraUpdateFactory.newCameraPosition(position))
            }
        }
    }

    AndroidView(
        factory = {
            mapView.getMapAsync { map ->
                map.setStyle(Style.Builder().fromUri(styleUrl))
                map.addOnMoveListener(
                    object : org.maplibre.android.maps.MapLibreMap.OnMoveListener {
                        override fun onMoveBegin(detector: org.maplibre.android.gestures.MoveGestureDetector) {
                            onUserPan()
                        }

                        override fun onMove(detector: org.maplibre.android.gestures.MoveGestureDetector) = Unit
                        override fun onMoveEnd(detector: org.maplibre.android.gestures.MoveGestureDetector) = Unit
                    },
                )
                map.addOnMapClickListener { point ->
                    GeoCoordinate.orNull(
                        latitudeDegrees = point.latitude,
                        longitudeDegrees = point.longitude,
                        provenance = CoordinateProvenance.USER_SELECTED,
                    )?.let(onMapTap)
                    true
                }
            }
            mapView
        },
        modifier = modifier,
    )
}

@Composable
private fun OfflineMapCanvas(
    focusTarget: GeoCoordinate,
    manualPanActive: Boolean,
    bottomPadding: Dp,
    selectedPin: GeoCoordinate?,
    plannedPosition: GeoCoordinate?,
    observedPosition: GeoCoordinate?,
    polyline: List<GeoCoordinate>,
    mapStyle: MapStyleOption,
    onMapTap: (GeoCoordinate) -> Unit,
    onUserPan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var centerLat by remember { mutableDoubleStateOf(focusTarget.latitudeDegrees) }
    var centerLon by remember { mutableDoubleStateOf(focusTarget.longitudeDegrees) }
    val degreesPerPx = 0.000045

    LaunchedEffect(focusTarget, manualPanActive) {
        if (!manualPanActive) {
            centerLat = focusTarget.latitudeDegrees
            centerLon = focusTarget.longitudeDegrees
        }
    }

    val backgroundColor = when (mapStyle) {
        MapStyleOption.OFFLINE_GRID -> Color(0xFFEAF0F6)
        MapStyleOption.STREETS -> Color(0xFFF3EFE6)
        MapStyleOption.SATELLITE -> Color(0xFF1F2B24)
    }
    val gridColor = when (mapStyle) {
        MapStyleOption.SATELLITE -> Color(0xFF33473B)
        else -> Color(0xFFCBD5E1)
    }

    val density = LocalDensity.current
    val bottomPaddingPx = with(density) { bottomPadding.toPx() }

    Box(modifier = modifier.background(backgroundColor)) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .testTag("offline_map_canvas")
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onUserPan()
                        centerLon = (centerLon - dragAmount.x * degreesPerPx).coerceIn(-180.0, 180.0)
                        centerLat = (centerLat + dragAmount.y * degreesPerPx).coerceIn(-85.0, 85.0)
                    }
                }
                .pointerInput(bottomPaddingPx) {
                    detectTapGestures { offset ->
                        val usableCenterY = ((size.height - bottomPaddingPx) / 2f).coerceAtLeast(size.height * 0.25f)
                        val tappedLon = (centerLon + (offset.x - size.width / 2f) * degreesPerPx).coerceIn(-180.0, 180.0)
                        val tappedLat = (centerLat - (offset.y - usableCenterY) * degreesPerPx).coerceIn(-85.0, 85.0)
                        GeoCoordinate.orNull(
                            latitudeDegrees = tappedLat,
                            longitudeDegrees = tappedLon,
                            provenance = CoordinateProvenance.USER_SELECTED,
                        )?.let(onMapTap)
                    }
                },
        ) {
            val usableCenterY = ((size.height - bottomPaddingPx) / 2f).coerceAtLeast(size.height * 0.25f)
            val centerX = size.width / 2f

            fun toScreen(coord: GeoCoordinate): Offset {
                val x = centerX + ((coord.longitudeDegrees - centerLon) / degreesPerPx).toFloat()
                val y = usableCenterY - ((coord.latitudeDegrees - centerLat) / degreesPerPx).toFloat()
                return Offset(x, y)
            }

            // Coordinate grid
            val stepPx = 64f
            var x = (centerX % stepPx)
            while (x < size.width) {
                drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                x += stepPx
            }
            var y = (usableCenterY % stepPx)
            while (y < size.height) {
                drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                y += stepPx
            }

            // Source / preview polyline
            if (polyline.size >= 2) {
                val path = Path()
                polyline.forEachIndexed { idx, coord ->
                    val pt = toScreen(coord)
                    if (idx == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
                }
                drawPath(
                    path = path,
                    color = Color(0xFF0284C7),
                    style = Stroke(width = 7f, cap = StrokeCap.Round),
                )
            }

            // Selected pin (amber/coral ring)
            selectedPin?.let { pin ->
                val pt = toScreen(pin)
                drawCircle(color = Color(0xFFD97706), radius = 14f, center = pt)
                drawCircle(color = Color.White, radius = 6f, center = pt)
            }

            // Planned device marker (blue circle)
            plannedPosition?.let { pos ->
                val pt = toScreen(pos)
                drawCircle(color = Color(0xFF1565C0).copy(alpha = 0.25f), radius = 26f, center = pt)
                drawCircle(color = Color(0xFF1565C0), radius = 12f, center = pt)
                drawCircle(color = Color.White, radius = 4f, center = pt)
            }

            // Controller-observed device marker (green diamond — distinct from planned!)
            observedPosition?.let { pos ->
                val pt = toScreen(pos)
                val diamond = Path().apply {
                    moveTo(pt.x, pt.y - 14f)
                    lineTo(pt.x + 14f, pt.y)
                    lineTo(pt.x, pt.y + 14f)
                    lineTo(pt.x - 14f, pt.y)
                    close()
                }
                drawPath(diamond, color = Color(0xFF2E7D32))
                drawCircle(color = Color.White, radius = 3.5f, center = pt)
            }
        }

        // Subtle offline coordinate badge at top-end
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp),
        ) {
            Text(
                text = String.format(Locale.US, "%.4f, %.4f", centerLat, centerLon),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

private val DEFAULT_MAP_CENTER = GeoCoordinate(
    latitudeDegrees = 37.7749,
    longitudeDegrees = -122.4194,
    provenance = CoordinateProvenance.UNSPECIFIED,
)
