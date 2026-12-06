# LocationLab Android Emulator Foundation

This Gradle workspace is an additive Android/JVM foundation. The domain and control-protocol modules define the frozen v1 contracts; the remaining JVM modules are staged integration points.

## Modules and dependency direction

```text
 :domain <----- :control-protocol
   ^  ^  ^              ^
   |  |  +-- :routing   |
   |  +----- :gpx-core  |
   |          ^         |
   |          +-- :simulation-core
   +----- :emulator-bridge
     \          \       /
      +---------- :host
                   ^
                   +-- :verification
```

- `:domain` — immutable, validated location, motion, timeline, sensor, session, capability and restore contracts; no project dependencies.
- `:control-protocol` — version negotiation and JSON commands, results, events and bootstrap tickets; depends on `:domain`.
- `:gpx-core` and `:routing` — each depends on `:domain`.
- `:simulation-core` — depends on `:domain` and `:gpx-core`.
- `:emulator-bridge` — depends on `:domain`; protocol stubs and protobuf code generation arrive with the bridge stage.
- `:host` — depends on domain, control-protocol, gpx-core, simulation-core, routing and emulator-bridge.
- `:verification` — depends on domain, gpx-core, simulation-core, routing, emulator-bridge and host.
- `:controller-app` — Android controller placeholder; depends on domain and control-protocol; application ID/namespace `org.locationlab.androidemulator.controller`.
- `:observer-app` — standalone Android observer placeholder with no project dependencies; application ID/namespace `org.locationlab.androidemulator.observer`.

Only `:domain` permits a runtime dependency on `kotlinx-serialization-core`, for wire annotations and generated serializers. It has no Android, I/O, gRPC or coroutine dependency. The protocol depends on domain; integration modules depend inward on domain and expose only the dependencies specified by their module contracts.

## Android module selection

All eight JVM modules are always included. Android applications are included when the Gradle property `includeAndroid=true` is supplied, excluded when `includeAndroid=false` is supplied, or otherwise included when `ANDROID_HOME`, `ANDROID_SDK_ROOT` or `local.properties`'s `sdk.dir` is non-blank. The property takes precedence over SDK detection. Settings prints the decision and reason. No default is stored in `gradle.properties`.

Use `-PincludeAndroid=false` to force a JVM-only build even on a machine with an Android SDK. Do not commit `local.properties`.

## Build and test

Run these commands from this directory:

```shell
./gradlew :domain:test :control-protocol:test
./gradlew :domain:test :control-protocol:test :gpx-core:test :simulation-core:test :routing:test :emulator-bridge:test :host:test :verification:test
./gradlew :domain:test :control-protocol:test :gpx-core:test :simulation-core:test :routing:test :emulator-bridge:test :host:test :verification:test -PincludeAndroid=false
./gradlew :controller-app:assembleDebug :observer-app:assembleDebug
```

The Android apps use compile/target SDK 35 and min SDK 29. Their current screens are Compose placeholders; the controller declares INTERNET for its future loopback transport and the observer declares ACCESS_FINE_LOCATION.

## Motion profile defaults

These are simulation parameters, not empirical measurements. Speeds are km/h; acceleration and vibration values are SI.

| Profile | Default / max km/h | Accel / brake / lateral / jerk (SI) | Cadence Hz | Band Hz | Vibration RMS / stationary RMS m/s² | Gyro RMS rad/s | Magnetometer RMS µT | GPS lateral RMS / bound m | Attitude variation ° | Default / allowed mount | Traffic |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---|
| CAR | 58 / 200 | 1.5 / 2.0 / 1.5 / 2.0 | 0.0 | 2–12 | 0.03 / 0.003 | 0.001 | 0.05 | 0.3 / 1.0 | 0.2 | FLAT / FLAT, HANDHELD | yes |
| BIKE | 22 / 60 | 1.0 / 2.5 / 2.0 / 2.0 | 1.3 | 1–15 | 0.15 / 0.003 | 0.003 | 0.05 | 0.5 / 1.5 | 1.0 | HANDLEBAR / HANDLEBAR, POCKET, HANDHELD | yes |
| WALKING | 5 / 8 | 0.5 / 1.0 / 1.0 / 1.0 | 1.8 | 1–5 | 1.0 / 0.003 | 0.02 | 0.1 | 1.0 / 3.0 | 3.0 | HANDHELD / HANDHELD, POCKET, FLAT | no |
| RUNNING | 11 / 25 | 1.0 / 1.5 / 1.5 / 2.0 | 2.7 | 1–8 | 3.0 / 0.003 | 0.05 | 0.1 | 1.0 / 3.0 | 5.0 | POCKET / POCKET, HANDHELD | no |
| STATIONARY | 0 / 0 | 0 / 0 / 0 / 0 | 0.0 | 0–0 | 0 / 0.003 | 0.0002 | 0.05 | 0.3 / 1.0 | 0.0 | FLAT / all four mounts | no |
