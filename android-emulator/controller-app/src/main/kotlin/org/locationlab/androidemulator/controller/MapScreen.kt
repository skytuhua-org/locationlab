package org.locationlab.androidemulator.controller

import android.view.MotionEvent
import android.view.ViewGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.locationlab.androidemulator.domain.CoordinateProvenance
import org.locationlab.androidemulator.domain.GeoCoordinate
import org.locationlab.androidemulator.domain.SimulationMode
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import java.util.Locale

private const val SRC_ROUTE = "ll-route-src"
private const val LAYER_ROUTE = "ll-route-layer"
private const val SRC_PRIMARY_PIN = "ll-primary-pin-src"
private const val LAYER_PRIMARY_PIN_HALO = "ll-primary-pin-halo"
private const val LAYER_PRIMARY_PIN_CORE = "ll-primary-pin-core"
private const val SRC_DEST_PIN = "ll-dest-pin-src"
private const val LAYER_DEST_PIN_HALO = "ll-dest-pin-halo"
private const val LAYER_DEST_PIN_CORE = "ll-dest-pin-core"
private const val SRC_PLANNED = "ll-planned-src"
private const val LAYER_PLANNED_PULSE = "ll-planned-pulse"
private const val LAYER_PLANNED_WHITE = "ll-planned-white"
private const val LAYER_PLANNED_CORE = "ll-planned-core"
private const val SRC_OBSERVED = "ll-observed-src"
private const val LAYER_OBSERVED_WHITE = "ll-observed-white"
private const val LAYER_OBSERVED_CORE = "ll-observed-core"

@Composable
fun MapScreen(
    uiState: ControllerUiState,
    bottomPadding: Dp,
    onMapTap: (GeoCoordinate) -> Unit,
    onUserPan: () -> Unit,
    onRecenter: () -> Unit,
    onCycleMapStyle: () -> Unit,
    modifier: Modifier = Modifier,
    zoomDeltaEvent: Pair<Int, Double> = 0 to 0.0,
) {
    val primaryPin = when (uiState.selectedMode) {
        SimulationMode.HOLD -> uiState.selectedHoldPin
        SimulationMode.DRIVE -> uiState.driveOriginPin ?: uiState.observedTelemetry.gps?.coordinate
        SimulationMode.GPX -> null
    }
    val secondaryPin = if (uiState.selectedMode == SimulationMode.DRIVE) uiState.driveDestinationPin else null
    val plannedPos = if (uiState.isSessionActive) uiState.snapshot?.plannedFrame?.position else null
    val observedPos = uiState.observedTelemetry.gps?.coordinate
    val polyline = uiState.routePreview?.geometry ?: emptyList()

    val focusTarget = plannedPos ?: secondaryPin ?: primaryPin ?: observedPos ?: DEFAULT_MAP_CENTER

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("map_screen"),
    ) {
        val styleUrl = uiState.mapStyle.styleUrl
        if (styleUrl != null) {
            MapLibreNativeSurface(
                styleUrl = styleUrl,
                mode = uiState.selectedMode,
                focusTarget = focusTarget,
                manualPanActive = uiState.manualPanActive,
                bottomPadding = bottomPadding,
                primaryPin = primaryPin,
                secondaryPin = secondaryPin,
                plannedPosition = plannedPos,
                observedPosition = observedPos,
                polyline = polyline,
                onMapTap = onMapTap,
                onUserPan = onUserPan,
                zoomDeltaEvent = zoomDeltaEvent,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            OfflineMapCanvas(
                focusTarget = focusTarget,
                manualPanActive = uiState.manualPanActive,
                bottomPadding = bottomPadding,
                selectedPin = secondaryPin ?: primaryPin,
                plannedPosition = plannedPos,
                observedPosition = observedPos,
                polyline = polyline,
                mapStyle = uiState.mapStyle,
                onMapTap = onMapTap,
                onUserPan = onUserPan,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun MapLibreNativeSurface(
    styleUrl: String,
    mode: SimulationMode,
    focusTarget: GeoCoordinate,
    manualPanActive: Boolean,
    bottomPadding: Dp,
    primaryPin: GeoCoordinate?,
    secondaryPin: GeoCoordinate?,
    plannedPosition: GeoCoordinate?,
    observedPosition: GeoCoordinate?,
    polyline: List<GeoCoordinate>,
    onMapTap: (GeoCoordinate) -> Unit,
    onUserPan: () -> Unit,
    zoomDeltaEvent: Pair<Int, Double>,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    val bottomPaddingPx = with(density) { bottomPadding.roundToPx() }
    val latestOnMapTap by rememberUpdatedState(onMapTap)
    val latestOnUserPan by rememberUpdatedState(onUserPan)
    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleReadyVersion by remember { mutableStateOf(0) }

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

    // Load or reload MapLibre style when styleUrl changes
    LaunchedEffect(mapRef, styleUrl) {
        val map = mapRef ?: return@LaunchedEffect
        map.setStyle(Style.Builder().fromUri(styleUrl)) { style ->
            ensureOverlayLayers(style, mode)
            updateOverlaySources(
                style = style,
                mode = mode,
                primaryPin = primaryPin,
                secondaryPin = secondaryPin,
                plannedPosition = plannedPosition,
                observedPosition = observedPosition,
                polyline = polyline,
            )
            styleReadyVersion++
        }
    }

    // Update GeoJSON pins, blue dot, and route polyline smoothly on every state update
    LaunchedEffect(
        mapRef,
        styleReadyVersion,
        mode,
        primaryPin,
        secondaryPin,
        plannedPosition,
        observedPosition,
        polyline,
    ) {
        val map = mapRef ?: return@LaunchedEffect
        val style = map.style ?: return@LaunchedEffect
        if (!style.isFullyLoaded) return@LaunchedEffect
        ensureOverlayLayers(style, mode)
        updateOverlaySources(
            style = style,
            mode = mode,
            primaryPin = primaryPin,
            secondaryPin = secondaryPin,
            plannedPosition = plannedPosition,
            observedPosition = observedPosition,
            polyline = polyline,
        )
    }

    // Keep focus target framed cleanly above the floating bottom card
    LaunchedEffect(mapRef, focusTarget, manualPanActive, bottomPaddingPx) {
        val map = mapRef ?: return@LaunchedEffect
        if (!manualPanActive) {
            val target = LatLng(focusTarget.latitudeDegrees, focusTarget.longitudeDegrees)
            val currentZoom = map.cameraPosition.zoom.takeIf { it > 2.0 } ?: 14.2
            val position = CameraPosition.Builder()
                .target(target)
                .zoom(currentZoom)
                .padding(0.0, 120.0, 0.0, bottomPaddingPx.toDouble())
                .build()
            map.animateCamera(CameraUpdateFactory.newCameraPosition(position), 350)
        }
    }

    // Apply explicit +/- zoom button presses smoothly without resetting pan
    LaunchedEffect(mapRef, zoomDeltaEvent) {
        val map = mapRef ?: return@LaunchedEffect
        val (seq, delta) = zoomDeltaEvent
        if (seq == 0 || delta == 0.0) return@LaunchedEffect
        val nextZoom = (map.cameraPosition.zoom + delta).coerceIn(2.0, 19.5)
        map.animateCamera(CameraUpdateFactory.zoomTo(nextZoom), 220)
    }

    AndroidView(
        factory = {
            mapView.setOnGenericMotionListener { _, event ->
                val map = mapRef ?: return@setOnGenericMotionListener false
                if (event.action == MotionEvent.ACTION_SCROLL) {
                    val vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                    if (vScroll != 0f) {
                        val nextZoom = (map.cameraPosition.zoom + (vScroll * 0.85)).coerceIn(2.0, 19.5)
                        map.animateCamera(CameraUpdateFactory.zoomTo(nextZoom), 120)
                        return@setOnGenericMotionListener true
                    }
                }
                false
            }
            mapView.getMapAsync { map ->
                map.uiSettings.isCompassEnabled = false
                map.uiSettings.isLogoEnabled = false
                map.uiSettings.isAttributionEnabled = false
                map.uiSettings.isZoomGesturesEnabled = true
                map.uiSettings.isDoubleTapGesturesEnabled = true
                map.uiSettings.isQuickZoomGesturesEnabled = true
                map.uiSettings.isScrollGesturesEnabled = true
                val initialPos = CameraPosition.Builder()
                    .target(LatLng(focusTarget.latitudeDegrees, focusTarget.longitudeDegrees))
                    .zoom(14.2)
                    .padding(0.0, 120.0, 0.0, bottomPaddingPx.toDouble())
                    .build()
                map.cameraPosition = initialPos
                map.addOnMoveListener(
                    object : MapLibreMap.OnMoveListener {
                        override fun onMoveBegin(detector: org.maplibre.android.gestures.MoveGestureDetector) {
                            latestOnUserPan()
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
                    )?.let(latestOnMapTap)
                    true
                }
                mapRef = map
            }
            mapView
        },
        modifier = modifier,
    )
}

private fun ensureOverlayLayers(style: Style, mode: SimulationMode) {
    val routeHex = if (mode == SimulationMode.GPX) "#FF9500" else "#007AFF"
    val primaryHex = if (mode == SimulationMode.DRIVE) "#34C759" else "#007AFF"

    if (style.getSource(SRC_ROUTE) == null) {
        style.addSource(GeoJsonSource(SRC_ROUTE, emptyFeatureCollection()))
        style.addLayer(
            LineLayer(LAYER_ROUTE, SRC_ROUTE).withProperties(
                PropertyFactory.lineColor(routeHex),
                PropertyFactory.lineWidth(5.0f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    } else {
        (style.getLayer(LAYER_ROUTE) as? LineLayer)?.setProperties(PropertyFactory.lineColor(routeHex))
    }

    if (style.getSource(SRC_PRIMARY_PIN) == null) {
        style.addSource(GeoJsonSource(SRC_PRIMARY_PIN, emptyFeatureCollection()))
        style.addLayer(
            CircleLayer(LAYER_PRIMARY_PIN_HALO, SRC_PRIMARY_PIN).withProperties(
                PropertyFactory.circleRadius(11.5f),
                PropertyFactory.circleColor("#FFFFFF"),
                PropertyFactory.circleOpacity(0.96f),
            ),
        )
        style.addLayer(
            CircleLayer(LAYER_PRIMARY_PIN_CORE, SRC_PRIMARY_PIN).withProperties(
                PropertyFactory.circleRadius(8.0f),
                PropertyFactory.circleColor(primaryHex),
            ),
        )
    } else {
        (style.getLayer(LAYER_PRIMARY_PIN_CORE) as? CircleLayer)?.setProperties(PropertyFactory.circleColor(primaryHex))
    }

    if (style.getSource(SRC_DEST_PIN) == null) {
        style.addSource(GeoJsonSource(SRC_DEST_PIN, emptyFeatureCollection()))
        style.addLayer(
            CircleLayer(LAYER_DEST_PIN_HALO, SRC_DEST_PIN).withProperties(
                PropertyFactory.circleRadius(11.5f),
                PropertyFactory.circleColor("#FFFFFF"),
                PropertyFactory.circleOpacity(0.96f),
            ),
        )
        style.addLayer(
            CircleLayer(LAYER_DEST_PIN_CORE, SRC_DEST_PIN).withProperties(
                PropertyFactory.circleRadius(8.0f),
                PropertyFactory.circleColor("#FF3B30"),
            ),
        )
    }

    if (style.getSource(SRC_OBSERVED) == null) {
        style.addSource(GeoJsonSource(SRC_OBSERVED, emptyFeatureCollection()))
        style.addLayer(
            CircleLayer(LAYER_OBSERVED_WHITE, SRC_OBSERVED).withProperties(
                PropertyFactory.circleRadius(8.5f),
                PropertyFactory.circleColor("#FFFFFF"),
            ),
        )
        style.addLayer(
            CircleLayer(LAYER_OBSERVED_CORE, SRC_OBSERVED).withProperties(
                PropertyFactory.circleRadius(6.0f),
                PropertyFactory.circleColor("#34C759"),
            ),
        )
    }

    if (style.getSource(SRC_PLANNED) == null) {
        style.addSource(GeoJsonSource(SRC_PLANNED, emptyFeatureCollection()))
        style.addLayer(
            CircleLayer(LAYER_PLANNED_PULSE, SRC_PLANNED).withProperties(
                PropertyFactory.circleRadius(18.0f),
                PropertyFactory.circleColor("#007AFF"),
                PropertyFactory.circleOpacity(0.22f),
            ),
        )
        style.addLayer(
            CircleLayer(LAYER_PLANNED_WHITE, SRC_PLANNED).withProperties(
                PropertyFactory.circleRadius(9.0f),
                PropertyFactory.circleColor("#FFFFFF"),
            ),
        )
        style.addLayer(
            CircleLayer(LAYER_PLANNED_CORE, SRC_PLANNED).withProperties(
                PropertyFactory.circleRadius(6.2f),
                PropertyFactory.circleColor("#007AFF"),
            ),
        )
    }
}

private fun updateOverlaySources(
    style: Style,
    mode: SimulationMode,
    primaryPin: GeoCoordinate?,
    secondaryPin: GeoCoordinate?,
    plannedPosition: GeoCoordinate?,
    observedPosition: GeoCoordinate?,
    polyline: List<GeoCoordinate>,
) {
    (style.getSourceAs<GeoJsonSource>(SRC_ROUTE))?.setGeoJson(lineFeatureCollection(polyline))
    (style.getSourceAs<GeoJsonSource>(SRC_PRIMARY_PIN))?.setGeoJson(pointFeatureCollection(primaryPin))
    (style.getSourceAs<GeoJsonSource>(SRC_DEST_PIN))?.setGeoJson(
        if (mode == SimulationMode.DRIVE) pointFeatureCollection(secondaryPin) else emptyFeatureCollection(),
    )
    (style.getSourceAs<GeoJsonSource>(SRC_PLANNED))?.setGeoJson(pointFeatureCollection(plannedPosition))
    (style.getSourceAs<GeoJsonSource>(SRC_OBSERVED))?.setGeoJson(pointFeatureCollection(observedPosition))
}

private fun emptyFeatureCollection(): String = """{"type":"FeatureCollection","features":[]}"""

private fun pointFeatureCollection(coord: GeoCoordinate?): String {
    if (coord == null) return emptyFeatureCollection()
    return String.format(
        Locale.US,
        """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":{"type":"Point","coordinates":[%.7f,%.7f]},"properties":{}}]}""",
        coord.longitudeDegrees,
        coord.latitudeDegrees,
    )
}

private fun lineFeatureCollection(points: List<GeoCoordinate>): String {
    if (points.size < 2) return emptyFeatureCollection()
    val coords = points.joinToString(",") { pt ->
        String.format(Locale.US, "[%.7f,%.7f]", pt.longitudeDegrees, pt.latitudeDegrees)
    }
    return """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":{"type":"LineString","coordinates":[$coords]},"properties":{}}]}"""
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

    val backgroundColor = Color(0xFFEAF0F6)
    val gridColor = Color(0xFFCBD5E1)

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

            if (polyline.size >= 2) {
                val path = Path()
                polyline.forEachIndexed { idx, coord ->
                    val pt = toScreen(coord)
                    if (idx == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
                }
                drawPath(
                    path = path,
                    color = LabColors.Blue,
                    style = Stroke(width = 7f, cap = StrokeCap.Round),
                )
            }

            selectedPin?.let { pin ->
                val pt = toScreen(pin)
                drawCircle(color = Color.White, radius = 16f, center = pt)
                drawCircle(color = LabColors.Blue, radius = 11f, center = pt)
            }

            plannedPosition?.let { pos ->
                val pt = toScreen(pos)
                drawCircle(color = LabColors.Blue.copy(alpha = 0.25f), radius = 26f, center = pt)
                drawCircle(color = Color.White, radius = 13f, center = pt)
                drawCircle(color = LabColors.Blue, radius = 9f, center = pt)
            }

            observedPosition?.let { pos ->
                val pt = toScreen(pos)
                drawCircle(color = Color.White, radius = 11f, center = pt)
                drawCircle(color = LabColors.Green, radius = 8f, center = pt)
            }
        }
    }
}

private val DEFAULT_MAP_CENTER = GeoCoordinate(
    latitudeDegrees = 37.7749,
    longitudeDegrees = -122.4194,
    provenance = CoordinateProvenance.UNSPECIFIED,
)
