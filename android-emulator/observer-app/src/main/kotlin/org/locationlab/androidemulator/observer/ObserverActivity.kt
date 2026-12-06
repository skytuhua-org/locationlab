package org.locationlab.androidemulator.observer

import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale

class ObserverActivity : ComponentActivity() {

    private lateinit var clockProbe: ClockProbe
    private lateinit var locationCollector: LocationCollector
    private lateinit var sensorCollector: SensorCollector
    private lateinit var exporter: ObservationExporter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT

        clockProbe = ClockProbe()
        locationCollector = LocationCollector(applicationContext, clockProbe)
        sensorCollector = SensorCollector(applicationContext, clockProbe)
        exporter = ObservationExporter(File(filesDir, "observations"))

        setContent {
            MaterialTheme {
                ObserverScreen(
                    clockProbe = clockProbe,
                    locationCollector = locationCollector,
                    sensorCollector = sensorCollector,
                    exporter = exporter,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        locationCollector.start()
        sensorCollector.start()
    }

    override fun onPause() {
        locationCollector.stop()
        sensorCollector.stop()
        super.onPause()
    }
}

@Composable
private fun ObserverScreen(
    clockProbe: ClockProbe,
    locationCollector: LocationCollector,
    sensorCollector: SensorCollector,
    exporter: ObservationExporter,
) {
    var tick by remember { mutableStateOf(0L) }
    var lastExportPath by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(250L)
            tick++
        }
    }

    // Read live state each UI refresh tick
    val latestLoc = remember(tick) { locationCollector.latest() }
    val locCount = remember(tick) { locationCollector.totalCount() }
    val locCadence = remember(tick) { locationCollector.observedCadenceHz() }
    val metadataList = remember(tick) { sensorCollector.metadata() }

    Scaffold { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(12.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text("LocationLab Guest Observer", style = MaterialTheme.typography.titleLarge)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        val file = exporter.exportJsonl(
                            clockSample = clockProbe.sample(),
                            sensorMetadata = sensorCollector.metadata(),
                            locations = locationCollector.snapshot(),
                            sensors = sensorCollector.snapshotAll(),
                        )
                        lastExportPath = file.absolutePath
                    },
                    modifier = Modifier.sizeIn(minHeight = 48.dp),
                ) {
                    Text("Export JSONL")
                }
                OutlinedButton(
                    onClick = {
                        locationCollector.clear()
                        sensorCollector.clear()
                    },
                    modifier = Modifier.sizeIn(minHeight = 48.dp),
                ) {
                    Text("Clear Buffers")
                }
            }

            lastExportPath?.let { path ->
                Text("Exported: $path", style = MaterialTheme.typography.bodySmall)
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(12.dp)) {
                    Text("GPS (LocationManager.GPS_PROVIDER)", style = MaterialTheme.typography.titleSmall)
                    if (locationCollector.permissionMissing) {
                        Text("Location permission not granted", color = MaterialTheme.colorScheme.error)
                    } else if (latestLoc == null) {
                        Text("Awaiting GPS callbacks...", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text(
                            String.format(
                                Locale.US,
                                "Lat/Lon: %.6f, %.6f · Samples: %d · %.2f Hz",
                                latestLoc.latitudeDegrees,
                                latestLoc.longitudeDegrees,
                                locCount,
                                locCadence,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "Alt: ${latestLoc.altitudeMeters?.let { String.format(Locale.US, "%.1f m", it) } ?: "absent"} · " +
                                "Speed: ${latestLoc.speedMps?.let { String.format(Locale.US, "%.2f m/s", it) } ?: "absent"} · " +
                                "Bearing: ${latestLoc.bearingDegrees?.let { String.format(Locale.US, "%.1f°", it) } ?: "absent"}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(12.dp)) {
                    Text("Sensors (20,000 µs, 0 batching)", style = MaterialTheme.typography.titleSmall)
                    metadataList.forEach { meta ->
                        val latest = sensorCollector.latestFor(meta.sensorType)
                        val count = sensorCollector.totalCountFor(meta.sensorType)
                        val hz = sensorCollector.observedCadenceHz(meta.sensorType)
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "${meta.typeName} (${if (meta.isRequiredRaw) "required" else "optional"}) · ${if (meta.available) "available" else "unavailable"}",
                                style = MaterialTheme.typography.labelLarge,
                            )
                            if (meta.available) {
                                Text(
                                    text = "${meta.name ?: "unknown"} · ${meta.vendor ?: "unknown"} · range=${meta.maximumRange} · minDelay=${meta.minDelayUs}µs",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                val valuesText = latest?.values?.joinToString(", ") { String.format(Locale.US, "%.3f", it) }
                                    ?: "awaiting callback"
                                Text(
                                    text = "Values: [$valuesText] · n=$count · ${String.format(Locale.US, "%.1f", hz)} Hz",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}
