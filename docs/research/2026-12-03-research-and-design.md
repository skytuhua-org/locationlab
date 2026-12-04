# iPhone GPS simulator: research and proposed design

Research date: December 3, 2026.

Status: source-backed design, not an implemented or hardware-validated application. No user device, iOS build, GPX file, or application source was provided. Public project documentation and selected implementation files were inspected. No upstream build or test suite was executed.

## 1. Decision

Build an iPhone-first location simulation application with three independent modes: hold a chosen location, drive a road route with traffic-aware timing, and replay a GPX timeline. Use a native SwiftUI interface, a deterministic Swift simulation package, and an isolated device-service backend based on the MIT-licensed idevice library. Anole is the closest functional prototype and a useful starting point when its GPL license fits the intended distribution. [S01, S02]

The important distinction is between changing coordinates inside this application's UI and changing the locations that other applications receive. The latter needs access to developer location-simulation services. A normal CLLocationManager is not a public system-wide location setter. Current open-source projects demonstrate an on-device route through pairing credentials and a local developer tunnel. This is not an ordinary Internet VPN changing GPS, and it does not physically alter GPS radio signals. [S02, S03, S04, S05]

Assume a personally controlled, non-jailbroken device and a developer-signed installation for the initial product. Do not make public App Store acceptance a prerequisite. Do not advertise universal compatibility, invisibility to other applications, or guaranteed operation after process termination. Apple's documented source-information field allows applications to identify software-simulated location. [S06, S07]

## 2. Feasibility and the first decision gate

On-device simulation is a real engineering option, not merely a desktop remote control interface. StikDebug and LocSim document working local developer-service connections. StikDebug's current pairing instructions additionally describe on-device pairing on iOS/iPadOS 27 and later. Older setups use a computer to create a device-specific pairing credential. Initial installation and signing remain separate requirements from generating the pairing file. [S03, S04, S08]

Choose support by tested combinations of hardware, exact iOS build, signing configuration, tunnel backend, and idevice revision. Treat iOS 17.4 and newer as a candidate research range, not a blanket compatibility promise. Do not assume that one application's minimum deployment target establishes support for every later build.

Before implementing traffic, verify one physical target device:

1. Connect to its developer services from an on-device app.
2. Set two separated coordinates and observe fresh locations in a separate receiver app.
3. Move through a short timed sequence.
4. Switch to another foreground app, lock the screen, and continue a one-hour test.
5. Clear the simulation and verify fresh location observations again.
6. Interrupt the tunnel, change network conditions, and test recovery without silently claiming success.

This gate can reject the proposed runtime strategy without invalidating the GPX or driving engine. A persistent desktop helper is an explicit fallback for unsupported devices, not a hidden prerequisite of the advertised phone-only mode.

## 3. Prior art and what to reuse

| Project | Evidence and relevance | Decision |
| --- | --- | --- |
| laatortuejaune/anole | Native iOS and macOS applications; shared Swift core; road movement, GPX, acceleration and cornering. GPL-3.0-or-later. | Closest prototype. Evaluate a fork for personal/open-source use; do not copy its code into a differently licensed product without resolving obligations. [S01] |
| jkcoxson/idevice | Rust iOS-services library with native integration support. MIT. The inspected DVT location interface has set and clear operations. | Preferred low-level foundation. Pin a tested revision behind a narrow Swift adapter. [S02, S09] |
| Rockykln/locsim | Native application with its own local tunnel; MIT; documented developer setup and background behavior. | Useful one-app onboarding and tunnel reference. Its documented automatic driving speeds are heuristics, not segment-level live traffic. [S04] |
| StikDebug/StikDebug | On-device developer-service integration and evolving pairing support. AGPL-3.0. | Compatibility and protocol reference; separate its license from idevice's license. [S03, S08] |
| doronz88/pymobiledevice3 | Python device-services implementation and GPX playback. | Reference backend and optional computer helper. Keep the new scheduler independent of its convenience GPX loop. [S10] |
| Schlaubischlump/LocationSimulator | Established macOS application; current documentation says iOS 17+ is unsupported. | Historical UX reference, not the primary backend for this project. [S11] |
| GeoPortApp/geoport-ios | Documents an on-device product, but the inspected repository contains documentation/assets rather than its native implementation. | Competitive reference, not a reusable application codebase. [S12] |

### What source inspection established

Anole's SpeedProfile.swift contains road-speed samples, curvature-derived ceilings, backward braking propagation, and forward acceleration constraints. It also includes a legal-speed fidelity floor intended to keep clear motorways fast. A traffic extension must not let that floor override a real congestion estimate. The architecture describes calibration to a route-wide ETA; matching one final ETA does not identify where congestion occurs. [S13, S14]

The idevice location client sends latitude and longitude through the DVT LocationSimulation service. The inspected API does not expose speed, course, altitude, or accuracy setters. The application may compute those quantities internally, but must not claim that they are injected into CLLocation fields. The client also requires a maintained connection. [S09]

The inspected pymobiledevice3 GPX loop waits for each recorded time interval and then awaits a location write. As an inference from that control flow, write latency can accumulate across a long replay. It also flattens track points across segment boundaries. Use the transport implementation as a reference, not that convenience loop as the timing specification. [S10]

Reviewed snapshots:

- Anole: `063a23792b2b762294ed3b27977a4e0655136dda`.
- idevice: `49e95846aede47a819177fcd51fcfbf92f1087a1`.
- StikDebug: `63713ea2100660dc7066ee0e8d962858026f97aa`.

These are research anchors, not a recommendation to ship those revisions without builds, dependency review, and device tests.

## 4. Product behavior

### Hold location

Search, enter coordinates, or select a map point. Show the selected coordinate before applying it. Keep an explicit session state and a prominent Restore Actual Location control. Show requested location, last acknowledged command, and last observed system location as different values. An acknowledgement is not proof that every application accepted the coordinate.

### Drive A to B

Choose a route and inspect its shape, expected duration, traffic freshness, and data-quality labels. Begin at A only through an explicit start action; never silently add a journey from the physical location to A. Once running, provide pause, resume, end-at-destination behavior, and stop/restore. Default completion behavior is hold at B until the user clears the simulation.

The product should model road-following travel, not reproduce the exact behavior of an unidentified real driver. Road geometry is not lane-level positioning. Stops or traffic-light timing that are not supplied by a reliable data source must be marked as modeled.

### GPX replay

Import through Files/share sheet. Present tracks, segments, elapsed time, timestamp completeness, and validation warnings. Recorded-timing mode preserves the original timeline. A separate modeled-driving mode may retime and optionally map-match a path. Never silently convert one into the other.

### Session status

Expose setup needed, connecting, holding, running, paused, reconnecting, stopping, stopped, and failed/unknown states. A failed write must never leave the interface showing an unqualified active state. The map can animate independently of device writes, but its preview must not be mistaken for confirmed system output.

## 5. Architecture

Use these boundaries:

- **App/UI:** SwiftUI screens, map presentation, import, onboarding, permissions, and session controls.
- **SimulationCore:** platform-light Swift package containing geometry, GPX normalization, timelines, motion profiles, and deterministic evaluation.
- **RoutingAdapters:** traffic-provider requests and normalization into a vendor-neutral route model.
- **DeviceBridge:** an actor that owns pairing/session handles and serializes idevice calls.
- **SessionCoordinator:** controls lifecycle, scheduling, progress, reconnection, and restoration.
- **LocalTunnel:** initially an external developer tunnel for the spike; a bundled Network Extension is a separately validated deployment task.
- **Observer:** a small independent receiver app used to record what Core Location actually delivers.

The simulation core must not import a map SDK, read Core Location, hold API credentials, or perform network requests. The device backend must not parse GPX, decide routes, or calculate traffic speeds. This separation allows the same timeline to feed an on-device backend, a test recorder, or a desktop helper.

Proposed normalized data:

`Coordinate` stores WGS84 latitude/longitude in degrees. `RoutePlan` stores an immutable geometry version, vertices, leg boundaries, maneuvers, segment annotations, provider attribution, retrieval time, and applicable retention/export policy. `Segment` stores source geometry indices, distance, estimated duration, optional speed limit, and data provenance. `Timeline` maps elapsed seconds to position and internally computed motion. `LocationCommand` carries only fields supported by the chosen backend. `EmissionReceipt` records transport completion without claiming independent observation.

Preserve provider geometry indices until annotations have been mapped. Any resampling needs an explicit mapping from original segments to distance along the path. A common integration failure is to simplify a polyline first and then apply traffic indices from the original geometry.

Keep a pre-simulation fix only as **last known actual location**. Once simulation starts, the app's own Core Location callbacks can also contain simulated coordinates. They are not an independent live source of the phone's physical position.

## 6. Routing and traffic provider selection

### First technical choice: Mapbox Directions

The driving-traffic profile provides current/historical-traffic routing and per-coordinate-pair distance, duration, speed, and congestion annotations. Maximum-speed annotations are available but can be unknown and are documented as beta. Request full geometry and preserve annotation alignment. This is a closer technical fit to a timed trajectory than congestion color categories alone. [S15, S16]

Proposed initial request options:

```text
profile = mapbox/driving-traffic
overview = full
geometries = geojson
annotations = distance,duration,speed,congestion_numeric,maxspeed
steps = true
```

Validate the actual supported response shape and country coverage using recorded fixtures. Avoid assuming every segment has speed-limit data, or that a speed estimate represents a live measurement from a particular vehicle.

### Google alternative

Google Routes offers traffic-aware polylines whose intervals are categorized as NORMAL, SLOW, or TRAFFIC_JAM. Those categories are not numerical per-segment speeds. A Google-based version would need a separate speed model and careful duration calibration. [S17]

Google's published policies constrain map display, storage, export, and derived content. Do not casually combine Google route output with a MapKit display or offer downloadable provider-derived GPX. Google's documented exceptions also mean that a blanket claim that all caching is prohibited would be inaccurate. [S18]

### Other choices

TomTom is a credible traffic/routing candidate; its route API exposes traffic sections and related speed/delay information. That does not by itself establish a numerical speed for every geometry edge. An open-data routing engine is useful for a non-live fallback, but static road geometry and posted limits cannot substitute for live traffic. [S19]

The provider interface should allow replacement. The application should distinguish live estimate, historical estimate, road-class fallback, and missing data. Never convert missing information into a false claim of real-time traffic.

### Licensing is not yet cleared

The technical recommendation is not a finding that standard mapping contracts authorize feeding derived locations into unrelated third-party applications, indefinite route storage, or route export. Those are explicit pre-release checks. The current Mapbox product-terms landing page was available, but its linked PDF was not retrievable in this research session. No claim of Mapbox license clearance is made. User-owned GPX should remain separate from restricted provider content. [S20]

## 7. Movement engine

Represent the path as cumulative distance `s`, then compute a time-to-distance function `s(t)`. Interpolate only along the selected geometry; do not advance latitude and longitude independently or draw a smooth curve that cuts through a building.

Start with each segment's estimated average speed `v = distance / duration` when both values are valid. This is a reference pace, not a promise of instantaneous speed. Apply vehicle-profile limits, known road limits, curve constraints, stops, and acceleration/deceleration limits. On a congested motorway, the traffic pace must win over the idea that all motorways should be fast.

For a curve with radius `r`, a proposed speed ceiling is `sqrt(a_lateral * r)`. On a distance step `ds`, forward acceleration limits the next speed to `sqrt(v_current^2 + 2*a_accel*ds)`. A backward pass using the braking limit establishes early deceleration before turns and stops. Jerk limiting can be added after the basic bounded profile is verified.

Use proposed starting comfort parameters of 1.5 m/s² acceleration, 2.0 m/s² braking, and 1.5 m/s² lateral acceleration for development fixtures. These are adjustable simulation choices, not claimed universal driver measurements. They apply to generated driving, not strict replay of a recorded trace.

Respect positive-length, zero-speed segments: they require a stop/dwell representation or an invalid-plan diagnostic, not zero travel time. Use actual final segment lengths rather than assuming every spatial grid cell has the same length.

Traffic timing often already includes aggregate delay. Do not add arbitrary red-light stops on top and then count the delay twice. Treat the provider ETA as a target constrained by the modeled journey. When a timing target is physically inconsistent with configured limits, show the discrepancy instead of increasing speeds beyond the constraints.

Initial injection cadence is a proposed 2 Hz, subject to measurement. Evaluate 1 Hz and higher rates during device tests. A UI refresh rate is not the injection rate. Prefer a bounded pipeline with at most one write in flight and one replaceable pending point. Never build an unbounded backlog of stale positions.

For live traffic, begin with a configurable 60-120 second refresh interval while running. This is an engineering starting point, not a vendor guarantee. Do not fetch on every GPS tick. A new traffic snapshot affects only the untraveled portion, is versioned with its geometry, and is blended into the current speed. Reroutes must start from the current simulated route position and direction without teleportation.

Offline behavior is to continue the existing permitted snapshot with a stale-data label, or use an explicitly selected non-live fallback. Stop querying while paused. Refreshing approximately every one to two minutes entails roughly 30-60 updates per active hour, not thousands of calls per hour.

## 8. GPX correctness and real time

GPX distinguishes waypoints, routes, tracks, and track segments; a segment break is meaningful. Timestamps are optional. Therefore not every GPX file describes a recorded, continuously timed drive. [S21]

### Recorded-timing mode

Normalize valid timestamps to relative offsets from the first selected point. A trace lasting 45 minutes should take 45 minutes at 1x playback, excluding explicit user pauses. Rebase the session to the present; do not inject a stale historical wall-clock date merely because the file was recorded years ago.

Evaluate with a monotonic session clock:

```text
elapsed = playbackRate * (monotonicNow - sessionStart - accumulatedPausedTime)
fix = timeline.evaluate(elapsed)
```

Schedule absolute deadlines. Brief send delays select the currently due sample rather than permanently shifting all later samples. For an interruption longer than the configured tolerance, pause the session and require an explicit resume action instead of jumping far down the route.

Preserve dwell periods, repeated coordinates with increasing timestamps, and observed speed changes. A strict replay must not be modified by today's traffic. Interpolation between sparse recorded points is an approximation, not a recovered historic route.

### Untimed or partially timed files

Do not call playback original-speed replay when the data cannot support that claim. Offer a chosen speed or a generated road/traffic timeline as a different mode. Keep the original file unchanged and retain the validation report.

### Validation and boundaries

Support GPX 1.0 and 1.1 namespaces, tracks and routes, optional elevation, multiple tracks, and multiple segments. Treat a set of isolated waypoints as locations until the user intentionally creates an itinerary.

Reject non-finite or out-of-range coordinates. Flag descending timestamps, incompatible duplicate times, extreme implied jumps, missing timestamps, and large gaps. Never sort points by timestamp to conceal a broken path. At an unexplained segment break, pause by default rather than drawing a straight-line bridge. Offer repair or road snapping only as an explicit transformation.

Disable external XML entities and network entity resolution. Proposed first-version resource limits are 25 MiB input and 250,000 points, with a clear error rather than partial silent import. Parse outside the UI thread, preserve the original bytes locally, and store an integrity hash.

Elevation and inferred speed/course belong in the application's internal model and diagnostics. Mark them unsupported for device injection when the active backend only accepts latitude and longitude.

## 9. Runtime, restoration, and security

Apple's background-location mechanisms are relevant, but they are not a general guarantee that an arbitrary loop runs forever. Validate legitimate location/background sessions against the actual deployment target. A local VPN being active does not establish that the containing app's scheduler is running. Do not rely on silent-audio tricks or hidden functionality. [S22, S23]

An embedded packet tunnel requires the appropriate entitlement and a separate policy review. Apple's documentation limits the intended uses of packet-tunnel providers. Technical feasibility in an open-source application does not prove a new distribution will be accepted. Sideloading does not remove applicable developer agreements. [S24, S25]

On a successful explicit stop, stop scheduling, send the simulation-clear command while the channel remains usable, record its outcome, and close the connection. Where fresh observations are available, distinguish clear requested, service acknowledged, fresh location observed, and state unknown. A new coordinate or a successful write is not sufficient to prove the phone has returned to its physical location.

If the process is killed or the tunnel fails, the operating system may return to actual location. Do not promise that the physical location can never reappear. Restore-on-crash behavior must be measured for each supported configuration.

Pairing files are device credentials. Keep them private, encrypted/protected on device, out of diagnostics, and out of server uploads. Design protected-file accessibility for the intended locked-screen session without making credentials unnecessarily broadly available. A passcode change can invalidate a pairing credential according to StikDebug's pairing documentation. [S08]

No cloud account is needed for the first version. User GPX remains local by default. Online routing necessarily discloses the route request to the selected provider; show that before submission. Keep secret server API credentials on a server when required; use restricted public client tokens only where the provider's SDK is designed for them. Record attribution and retention policy with provider-derived data.

Diagnostics should include monotonic elapsed time, sequence number, planned position, write start/finish, route version, connection state, and receiver samples where available. Redact credentials and make coordinate-bearing logs opt-in. Maintain separate intended, acknowledged, and observed traces.

## 10. Acceptance criteria and roadmap

### Gate A: physical-device feasibility

A selected exact device/build can set, hold, move, clear, switch apps, and run a locked-screen session. Report all fields received by the observer, including source information, speed/course validity, accuracy, and timestamp. Record Wi-Fi/cellular establishment and reconnect requirements rather than extrapolating one backend's behavior to every implementation.

### Gate B: useful fixed-location app

Onboarding, credential handling, map search/input, held position, explicit status, and restore control work. Failed connection, denied permissions, and failed clear operations produce honest user-visible states.

### Gate C: correct GPX product

Recorded-timing playback has no cumulative clock drift in deterministic tests. Multiple segments, pauses, gaps, malformed files, sparse data, and absent timestamps have specified behavior. One-hour physical replay records the measured timing and spatial error; do not claim physical sampling precision solely from unit tests.

### Gate D: road-following dynamics

Generated routes obey geometry, start and end conditions, bounded acceleration and braking, curve limits, and known speed ceilings. Independent fixtures include a motorway exit, roundabout, parallel frontage road, overpass, short route, and congested motorway.

### Gate E: live traffic

Normalize provider responses, verify array alignment, label data provenance, apply updates only ahead of progress, avoid duplicate delay, and validate reroute continuity. License review covers the intended simulation use, display, retention, and export. No private GPX is uploaded as a side effect of enabling exact replay.

### Gate F: release resilience

Validate one-hour and extended runs, low-power/thermal conditions, app switching, screen locking, permission revocation, tunnel loss, API failure, quota exhaustion, device restart, signing expiry, and credential replacement. Publish a tested support matrix, not an unrestricted version badge.

The highest-risk unknown is sustained on-device operation on the actual phone. Traffic-aware trajectory generation and GPX parsing should not be built into that uncertainty; they should remain reusable, deterministic components.

## Source register

The URLs below identify primary sources. Repository claims are attributed to their maintainers and are not substituted for hardware validation. Source observations are summarized; design choices and acceptance thresholds are proposals.

- S01. Anole README: `https://raw.githubusercontent.com/laatortuejaune/anole/main/README.md`
- S02. idevice repository: `https://github.com/jkcoxson/idevice`
- S03. StikDebug repository: `https://github.com/StikDebug/StikDebug`
- S04. LocSim README: `https://raw.githubusercontent.com/Rockykln/locsim/main/README.md`
- S05. Apple Core Location: `https://developer.apple.com/documentation/corelocation`
- S06. Apple simulated-location source flag: `https://developer.apple.com/documentation/corelocation/cllocationsourceinformation/issimulatedbysoftware`
- S07. Apple App Review Guidelines: `https://developer.apple.com/app-store/review/guidelines/`
- S08. StikDebug pairing: `https://raw.githubusercontent.com/StikDebug/StikDebug/main/PAIRING.md`
- S09. Inspected idevice DVT client: `https://github.com/jkcoxson/idevice/blob/49e95846aede47a819177fcd51fcfbf92f1087a1/idevice/src/services/dvt/location_simulation.rs`
- S10. pymobiledevice3 GPX loop: `https://raw.githubusercontent.com/doronz88/pymobiledevice3/master/pymobiledevice3/services/dvt/instruments/location_simulation_base.py`
- S11. LocationSimulator: `https://github.com/Schlaubischlump/LocationSimulator`
- S12. GeoPort iOS repository: `https://github.com/GeoPortApp/geoport-ios`
- S13. Anole speed profile, inspected: `https://github.com/laatortuejaune/anole/blob/063a23792b2b762294ed3b27977a4e0655136dda/Sources/AnoleCore/SpeedProfile.swift`
- S14. Anole architecture: `https://raw.githubusercontent.com/laatortuejaune/anole/main/ARCHITECTURE.md`
- S15. Mapbox Directions API: `https://docs.mapbox.com/api/navigation/directions/`
- S16. Mapbox routing explanation: `https://docs.mapbox.com/help/dive-deeper/directions/`
- S17. Google traffic polylines: `https://developers.google.com/maps/documentation/routes/traffic_on_polylines`
- S18. Google Routes policies: `https://developers.google.com/maps/documentation/routes/policies`
- S19. TomTom Calculate Route: `https://docs.tomtom.com/routing-api/documentation/tomtom-maps/v1/calculate-route`
- S20. Mapbox current product terms landing page: `https://www.mapbox.com/legal/product-terms` (linked PDF unavailable during this research).
- S21. GPX 1.1 schema documentation: `https://www.topografix.com/GPX/1/1/`
- S22. Apple background location: `https://developer.apple.com/documentation/corelocation/handling-location-updates-in-the-background`
- S23. StikDebug session code, inspected: `https://github.com/StikDebug/StikDebug/blob/63713ea2100660dc7066ee0e8d962858026f97aa/StikDebug/Services/LocationSimulationSession.swift`
- S24. Apple packet tunnel provider: `https://developer.apple.com/documentation/networkextension/nepackettunnelprovider`
- S25. Apple TN3120 and developer agreement: `https://developer.apple.com/documentation/technotes/tn3120-expected-use-cases-for-network-extension-packet-tunnel-providers` and `https://developer.apple.com/support/terms/apple-developer-program-license-agreement/`
