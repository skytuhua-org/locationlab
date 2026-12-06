# LocationLab Android Emulator — Runbook

## Prerequisites

- **JDK 17** (Temurin 17 recommended).
- **Android SDK** with `platforms;android-35`, `build-tools;35.0.0`, and `platform-tools` (`ANDROID_HOME` configured; do not commit `local.properties`).
- **Android Emulator** (API 35 AVD) for live hardware/emulator qualification.

## Build & Verify Locally

From `android-emulator/`:

```bash
./gradlew \
  :domain:test \
  :control-protocol:test \
  :gpx-core:test \
  :simulation-core:test \
  :routing:test \
  :emulator-bridge:test \
  :host:test \
  :verification:test \
  :controller-app:testDebugUnitTest \
  :observer-app:testDebugUnitTest \
  :controller-app:assembleDebug \
  :observer-app:assembleDebug
```

Debug APKs are output to:
- `android-emulator/controller-app/build/outputs/apk/debug/controller-app-debug.apk`
- `android-emulator/observer-app/build/outputs/apk/debug/observer-app-debug.apk`

## Running Against a Live Android Emulator AVD

1. **Start an API 35 AVD** with gRPC enabled (default on modern Android Emulator builds):
   ```bash
   emulator -avd Pixel_9_API_35
   ```
2. **Install Controller and Observer APKs**:
   ```bash
   adb install -r android-emulator/controller-app/build/outputs/apk/debug/controller-app-debug.apk
   adb install -r android-emulator/observer-app/build/outputs/apk/debug/observer-app-debug.apk
   ```
3. **Run the Host CLI** (discovers the running AVD, acquires the per-AVD `AvdOwnerLock`, probes capabilities, starts loopback `ControlServer`, and configures `adb reverse` + controller bootstrap):
   ```bash
   ./gradlew :host:run --args="start --avd Pixel_9_API_35"
   ```
4. **Launch Controller & Observer**:
   - Open **LocationLab Controller** on the emulator to select Hold / Drive / GPX, motion profile, playback rate, and view live planned vs. submitted vs. readback diagnostics.
   - Open **LocationLab Observer** independently to record OS-observed `LocationManager` + `SensorManager` (50 Hz, 0 batching) JSONL traces for qualification.

## Live AVD Qualification (M0 / M7)

Automated CI executes all 15 end-to-end verification scenarios in `:verification:test` against `SimulatedEmulatorTransport`. Live Android Emulator AVD qualification still requires running on a host with a booted API 35 AVD to verify:

- **M0 (Bridge & Restore Probe)**: Confirm `EmulatorController` gRPC token/JWT auth, `setGps`/`setSensor`/`getPhysicalModel`/`setPhysicalModel` readback, and clean sensor override release on the target emulator build.
- **M7 (End-to-End Observer Qualification)**: Record `:observer-app` JSONL traces across Hold, Drive, GPX, multi-modal profiles, rate changes, Drive Back, and emulator restart, and compare against host planned traces using `TraceComparator`, `LatencyAnalyzer`, and `RestoreQualification`.
