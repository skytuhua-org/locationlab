# LocationLab Android Emulator — Contracts

## Units & Coordinate Frames

- **Public UI & API speed units**: Kilometers per hour (`km/h`) for display and user validation.
- **Internal physics & domain units**: Strict SI (`m`, `m/s`, `m/s^2`, `rad`, `rad/s`, `s`, `uT`), WGS84 degrees in `(latitudeDegrees, longitudeDegrees)` order.
- **World frame**: Local East-North-Up (ENU) tangent plane (`+X` East, `+Y` North, `+Z` Up).
- **Course / heading**: Clockwise from true North in radians (`[0, 2*pi)`).
- **Android body frame**: Standard Android `SensorEvent` axes (`+X` right, `+Y` top, `+Z` out of screen), transformed from vehicle/world frame via `DeviceMount` quaternion.
- **Gravity convention**: Accelerometer measures specific force `f = a_world - g_world`, so a stationary flat device reads `(0, 0, +9.80665) m/s^2`.

## Control Protocol (`:control-protocol`)

- **Transport**: Loopback-only (`127.0.0.1` / `adb reverse`) HTTP + WebSocket served by `ControlServer`.
- **Protocol negotiation**: `ProtocolVersion.CURRENT` is checked on every `CommandEnvelope`; incompatible major versions return `ResultStatus.UNSUPPORTED`.
- **Idempotency**: Duplicate `requestId` values return the cached `CommandResult`.
- **Fencing**:
  - `sessionGeneration` increments on every restore/stop boundary; frames or commands carrying a stale generation are rejected (`STALE_GENERATION` / dropped by `FrameDispatcher`).
  - `timelineRevision` increments on live profile switches, playback rate changes, and Drive Back splices; mismatched `expectedTimelineRevision` returns `STALE_REVISION`.
- **Capabilities**: `GetDiagnostics` exposes `EmulatorCapabilities` including `primaryTransport` (`GRPC_CONTROLLER` vs `ADB_CONSOLE_DEGRADED`) and `supportsFullSyntheticSensors`. Requesting synthetic sensors on an unqualified/degraded transport is rejected with `ResultStatus.UNSUPPORTED`.

## Timeline & Playback Rate Contracts

- **Playback rate range**: `0.25x` to `4.0x` in 16 discrete steps (`PlaybackRate`, step 1..16 = `step * 0.25`).
- **Recorded GPX mode (`GpxTimingMode.RECORDED`)**:
  - Requires valid monotonic timestamps (`RecordedTimingValidator`).
  - Rate changes apply a smooth slew (`RecordedTimeWarp.withRateChange`) preserving position continuity with zero teleportation.
- **Dynamic mode (`Drive` and `GpxTimingMode.DYNAMIC`)**:
  - Enforces a hard **58 km/h** (`16.111 m/s`) dynamic speed cap plus profile-specific ceilings (`CAR` 58 km/h, `BIKE` 40 km/h, `WALKING` 8 km/h, `RUNNING` 18 km/h).
  - When `maxSpeed * requestedRate` exceeds the cap, the planner clamps speed, sets `rateLimited = true`, and reports the actual `effectiveRateMultiplier < requestedRate.multiplier`.
  - Traffic stops (red lights) dwell for fixed wall-clock duration with zero speed and stationary gravity-only sensors.
- **Motion profile switching**: `SetMotionProfile` validates `profile.supports(mount)` and queues the switch for atomic application at the next simulation frame boundary, bumping `timelineRevision`.
- **Dispatch safety**: A sustained RPC dispatch stall `>= 250 ms` triggers an automatic safety pause (`SessionState.PAUSED`).

## GPX Security & Resource Bounds (`:gpx-core`)

- XML external entities (XXE), DOCTYPE/DTD declarations, and entity expansion are disabled.
- Maximum file size: 20 MiB.
- Maximum points: 100,000.
- Maximum segments: 1,024.
- Maximum recorded duration: 48 hours.
- Library items actively referenced by a running/paused/holding session cannot be deleted (`ResultStatus.BUSY`).
