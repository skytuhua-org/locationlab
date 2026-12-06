# LocationLab Android Emulator — Architecture

## Topology

LocationLab Android runs as a split **local JVM host** plus **Android emulator guest** system so that GPS and raw IMU sensor injection use the official Android Emulator gRPC interface without requiring root, Xposed, or mock-location spoofing inside the guest OS:

```
+---------------------------+        loopback HTTP/WS        +---------------------------+
|  :controller-app (APK)    | <----------------------------> |  :host (Local JVM)        |
|  Map-first Compose UI     |    adb reverse (127.0.0.1)     |  SessionCoordinator       |
|  Hold / Drive / GPX       |                                |  RecoveryJournal          |
|  Diagnostics Sheet        |                                |  GpxLibraryRepository     |
+---------------------------+                                +-------------+-------------+
                                                                           |
                                                             gRPC (EmulatorController)
                                                             or ADB console fallback
                                                                           v
+---------------------------+                                +---------------------------+
|  :observer-app (APK)      |   reads Android OS APIs only   |  Android Emulator AVD     |
|  Zero project deps        | <----------------------------- |  GPS + Accel/Gyro/Mag     |
|  JSONL trace exporter     |                                |  PhysicalModel            |
+---------------------------+                                +---------------------------+
```

## Module Layout (`android-emulator/`)

| Module | Type | Responsibility |
|---|---|---|
| `:domain` | Pure Kotlin JVM | Shared immutable models (`GeoCoordinate`, `Speed`, `PlaybackRate`, `MotionProfile`, `DeviceMount`, `KinematicFrame`, `SessionSnapshot`, `EmulatorCapabilities`, `RestoreOutcome`). |
| `:control-protocol` | Pure Kotlin JVM | Versioned JSON command/result envelopes, protocol negotiation, generation/revision fencing. |
| `:gpx-core` | Pure Kotlin JVM | Hardened streaming `BoundedGpxParser` (XXE/DTD/entity expansion disabled; 20 MiB / 100k points / 1,024 segments / 48h limits) and `RecordedTimingValidator`. |
| `:simulation-core` | Pure Kotlin JVM | Geodesy, `RoundedPath`, `RecordedPathFitter`, `DynamicPacePlanner` (58 km/h cap, jerk/accel/lateral limits), `TrafficSchedule`, `RecordedTimeWarp`, `GpsObservationModel`, multi-modal `SensorSynthesizer`, `TimelineCompiler`, `TimelineSplicer`. |
| `:routing` | Pure Kotlin JVM | `ProviderPolicy`, `RouteNormalizer`, `OsrmRoutingProvider`, `NominatimSearchProvider`, `ConnectorRoutePlanner`, `OfflineFixtureRoutingProvider`. |
| `:emulator-bridge` | Kotlin JVM | `AvdDiscovery`, `EmulatorAuthentication` (loopback-only JWT/JWK or bearer token), `ControllerGrpcAdapter`, `AdbConsoleAdapter`, `CapabilityProbe`, `PhysicalModelRestoreStrategy`. |
| `:host` | Kotlin JVM | `SessionCoordinator`, `MonotonicScheduler`, `FrameDispatcher`, `RestoreCoordinator`, `RecoveryJournal`, `GpxLibraryRepository` (SQLite), `ControllerBootstrap`, `ControlServer`, CLI `Main` with `AvdOwnerLock`. |
| `:verification` | Kotlin JVM | `EmulatorScenarioRunner`, `TraceComparator`, `LatencyAnalyzer`, `RestoreQualification`, and 15 end-to-end verification scenarios. |
| `:controller-app` | Android APK | Portrait-locked map-first Compose UI (MapLibre + offline canvas fallback), 45% capped bottom sheet, Hold/Drive/GPX controls, in-sheet diagnostics. |
| `:observer-app` | Android APK | Independent verification observer with zero project dependencies; collects `LocationManager` + `SensorManager` (20,000 us, 0 batching) and exports JSONL. |

## Multi-Modal Physics (`:simulation-core`)

`SensorSynthesizer` produces physically coherent accelerometer, gyroscope, and magnetometer frames in the Android sensor body frame across all five motion profiles and supported `DeviceMount` orientations (`FLAT`, `PORTRAIT_DASH`, `LANDSCAPE_DASH`, `HANDLEBAR`, `HANDHELD`, `POCKET`):

- **Stationary**: Gravity-only accelerometer (`|a| ~= 9.80665 m/s^2`), near-zero gyroscope, world magnetic field rotated by heading and mount.
- **Car**: Longitudinal acceleration/braking, centripetal lateral acceleration (`v * omega`), yaw rate, mild chassis vibration.
- **Bike**: Coordinated turn banking (`phi = atan(v * omega / g)`), banking roll rate, and speed-coupled pedaling cadence modulation.
- **Walking**: Speed-coupled gait cycle (~1.5–2.5 Hz) with vertical impact harmonics and stride sway.
- **Running**: Higher-frequency (~2.5–3.8 Hz), higher-amplitude foot-strike and vertical/fore-aft stride dynamics.

GPS observations (`GpsObservationModel`) add bounded seeded wander decoupled from inertial sensors so IMU integration remains consistent with the planned trajectory.

## Restore Semantics & Crash Recovery

1. Before the first emulator mutation, `SessionCoordinator` captures the pre-session `StartingBaseline` (GPS + raw sensors + `PhysicalModel`) and atomically persists an unresolved entry in `RecoveryJournal`.
2. **Normal arrival** (Drive or GPX) transitions to `HOLDING` at the terminal coordinate with stationary sensors.
3. **Drive Back** splices a return trajectory to the original starting baseline and **automatically restores** on arrival.
4. **Restore transaction** (`RestoreCoordinator`):
   - Immediately increments `sessionGeneration` to fence off in-flight or delayed motion frames.
   - Drains/cancels in-flight RPCs via `FrameDispatcher.drainInFlight()`.
   - Restores baseline GPS and releases sensor overrides via `PhysicalModelRestoreStrategy`.
   - Clears `RecoveryJournal` **only** when `RestoreOutcome.isFullyRestored` is true; otherwise transitions to `RESTORE_UNCONFIRMED`.
5. On host or emulator restart (new `emulatorEpoch`), any unresolved `RecoveryJournal` places the coordinator in `RESTORE_REQUIRED` and blocks new simulations (`RESTORE_UNRESOLVED`) until `RestoreLocation` succeeds.
