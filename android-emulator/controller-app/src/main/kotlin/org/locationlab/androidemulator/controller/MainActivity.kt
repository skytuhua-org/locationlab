package org.locationlab.androidemulator.controller

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import org.locationlab.androidemulator.domain.GpxLibraryItem

class MainActivity : ComponentActivity() {

    private lateinit var diagnosticsCollector: GuestDiagnosticsCollector
    private lateinit var viewModel: ControllerViewModel

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        if (granted.values.any { it }) {
            diagnosticsCollector.startForegroundCollection()
        }
    }

    private val openGpxDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            readAndImportGpx(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
        )
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT

        diagnosticsCollector = GuestDiagnosticsCollector(applicationContext)
        viewModel = ViewModelProvider(
            this,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ControllerViewModel(
                        observedTelemetrySource = diagnosticsCollector,
                    ) as T
                }
            },
        )[ControllerViewModel::class.java]

        intent?.getStringExtra(BootstrapReceiver.EXTRA_BOOTSTRAP_TICKET)?.let { raw ->
            viewModel.handleBootstrapIntent(raw)
        }
        viewModel.rehydrateFromHost()
        requestLocationPermissionIfNeeded()

        setContent {
            LabTheme {
                val uiState by viewModel.uiState.collectAsState()
                ControllerScreen(
                    uiState = uiState,
                    onSelectMode = viewModel::selectMode,
                    onToggleSheetExpanded = viewModel::toggleSheetExpanded,
                    onSetShowDiagnostics = viewModel::setShowDiagnostics,
                    onMapTap = viewModel::onMapTap,
                    onUserPan = viewModel::onUserMapPan,
                    onRecenter = viewModel::onRecenterMap,
                    onCycleMapStyle = viewModel::cycleMapStyle,
                    onHoldQueryChange = viewModel::updateHoldQuery,
                    onSearchHold = viewModel::searchHoldPlaces,
                    onSelectHoldPlace = viewModel::selectHoldPlace,
                    onDriveOriginModeChange = viewModel::setDriveUseCurrentLocation,
                    onDriveTargetOrigin = viewModel::targetDriveOrigin,
                    onDriveTargetDestination = viewModel::targetDriveDestination,
                    onDriveDestinationQueryChange = viewModel::updateDriveDestinationQuery,
                    onSearchDriveDestination = viewModel::searchDriveDestination,
                    onSelectDriveDestination = viewModel::selectDriveDestination,
                    onImportGpxClick = {
                        openGpxDocumentLauncher.launch(
                            arrayOf("application/gpx+xml", "application/xml", "text/xml", "*/*"),
                        )
                    },
                    onSelectGpx = viewModel::selectGpxItem,
                    onRequestDeleteGpx = viewModel::requestDeleteGpx,
                    onCancelDeleteGpx = viewModel::cancelDeleteGpx,
                    onConfirmDeleteGpx = viewModel::confirmDeleteGpx,
                    onGpxTimingModeChange = viewModel::setGpxTimingMode,
                    onDynamicMaxSpeedChange = viewModel::updateDynamicMaxSpeedInput,
                    onGpxToStartChange = viewModel::setGpxToStart,
                    onGpxReturnEnabledChange = viewModel::setGpxReturnEnabled,
                    onGpxReturnTargetChange = viewModel::setGpxReturnTarget,
                    onSelectProfile = viewModel::selectMotionProfile,
                    onSelectMount = viewModel::selectDeviceMount,
                    onSensorsEnabledChange = viewModel::setSyntheticSensorsEnabled,
                    onNoiseProfileChange = viewModel::setNoiseProfile,
                    onPlaybackRateStepChange = viewModel::setPlaybackRateStep,
                    onStart = viewModel::startSession,
                    onTogglePauseResume = viewModel::togglePauseResume,
                    onDriveBack = viewModel::driveBack,
                    onRestoreLocation = viewModel::restoreLocation,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(BootstrapReceiver.EXTRA_BOOTSTRAP_TICKET)?.let { raw ->
            viewModel.handleBootstrapIntent(raw)
        }
    }

    override fun onResume() {
        super.onResume()
        diagnosticsCollector.startForegroundCollection()
    }

    override fun onPause() {
        diagnosticsCollector.stopForegroundCollection()
        super.onPause()
    }

    private fun requestLocationPermissionIfNeeded() {
        val hasFine = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
        }
    }

    private fun readAndImportGpx(uri: Uri) {
        val displayName = resolveDisplayName(uri) ?: "Imported.gpx"
        try {
            contentResolver.openInputStream(uri)?.use { stream ->
                val maxBytes = GpxLibraryItem.MAX_FILE_BYTES.toInt()
                val buffer = stream.readNBytes(maxBytes + 1)
                if (buffer.size > maxBytes) {
                    viewModel.importGpxBytes(displayName, ByteArray(maxBytes + 1))
                } else {
                    viewModel.importGpxBytes(displayName, buffer)
                }
            }
        } catch (_: Exception) {
            // Handled cleanly without crashing activity.
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }
}
