# Agent 03 execution specification: runtime and device boundary

> **Phase 1 archived.** Historical initial-phase instructions, retained for provenance and applicable technical requirements. The four original implementation PRs have merged. Do not dispatch or republish from this archived plan; follow the current [release readiness](../RELEASE-READINESS.md) and launch workstreams instead.

**Applies to:** [03-device-runtime.md](03-device-runtime.md), tasks C01-C08.
**Goal:** Specify clock, cancellation, recovery and device-validation behavior sufficiently precisely for independent implementation.
**Spec:** [plan review](../PLAN-REVIEW.md), [shared contracts](../CONTRACTS.md), and the original Agent 03 plan.
**Status:** Required implementation work. No hardware capability is established by this file.

## 1. Public module surface and correction to the hold example

Preserve the existing two-argument `SessionRunner.init(clock:backend:)` and every `SessionControlling` requirement. In addition, implement this additive, module-owned initializer for startup recovery:

```swift
public init(clock: any MonotonicClock,
            backend: any LocationBackend,
            recoveryRequired: Bool)
```

The original initializer delegates to recoveryRequired=false. With true, initial phase is unknown, message states that a previous device session has not been reconciled, and hold/start/resume are rejected. This is an explicitly coordinated addition to DeviceRuntime, not a change to shared LocationContracts. Agent 04 uses it only at the concrete composition root. It performs no network or device operation during initialization.

Use the actual required coordinate argument when creating a hold frame:

```swift
PlaybackFrame(elapsedSeconds: 0, coordinate: coordinate,
              distanceMeters: 0, modeledSpeedMPS: 0)
```

The original C02 shorthand omitted that required argument. Do not copy it literally.

Other composition APIs remain `ContinuousMonotonicClock()`, `PreviewBackend()`, and `UnavailableBackend()`. Native adapters and credential stores must have explicit injected construction; no global lookup of environment tokens, default devices or pairing files.

## 2. Implement and test in this order

C01 clock and fake barriers, C02 state/writer, C03 interruption and restoration, C04 splice transaction, C05 preview/transport adapter, C06 observer, then conditional C07 hardware work and C08 evidence. Implement PreviewBackend early enough to test the state machine, but do not mark the native adapter completed from those tests.

For each task, add failing behavioral assertions first, run the actual named class filter, implement, run that filter and Scripts/test.sh, inspect owned paths, and commit. Do not change shared source or package dependencies. The two-argument constructor must continue compiling throughout the branch.

## 3. Clock policy and bounded-operation deadlines

These are proposed runtime policies, not promises about iOS scheduling:

| Quantity | Exact v1 policy |
|---|---|
| Emission cadence | Absolute 500,000,000 ns slots, 2 Hz |
| Long scheduler gap | More than 5,000,000,000 ns since last scheduler wake |
| Prepare deadline | 15 seconds |
| Set-coordinate deadline | 3 seconds |
| Clear deadline | 3 seconds |
| Disconnect/abort deadline | 2 seconds |
| Stop drain budget | Up to 3 seconds, never beyond an operation's existing deadline |
| Splice lead | 3 seconds by caller convention; must remain strictly before destination |

Use injected monotonic time for deadline arithmetic and tests. The native transport must enforce its own I/O deadlines or provide a bounded abort that renders the channel unusable. A TaskGroup that cancels an uncooperative operation is not sufficient. No detached timed-out task may retain a channel that a new session will reuse.

On a normal stop, drain for at most three seconds, clear for at most three, and close for at most two. This is an eight-second budget while execution is available, not a real-time guarantee through OS suspension. If drain fails, quarantine/close instead of sending clear behind an uncertain old write; report unknown. A timeout must not leave unbounded outstanding continuations or keep creating new retry tasks.

Establish the playback origin after the first coordinate is successfully accepted by preview or acknowledged by the real service. Preparing and first-write latency are not silently consumed as playback time. Reset that origin when resuming, retaining the frozen elapsed anchor. At each wake, derive elapsed from monotonic time; never advance it by counting callbacks.

Test 5.0 seconds and 5.0 seconds plus one nanosecond separately. At exactly the scheduler-gap boundary, evaluate the current frame; beyond it, freeze at safe progress and require recovery/resume. This scheduler rule does not extend the shorter three-second transport deadline.

## 4. Writer, pause and reentrancy invariants

Store the full frame associated with each writer token, not only its coordinate. Safe progress is the elapsed/distance of the latest matching successful operation. For preview, local acceptance advances safe progress but never acknowledged-coordinate fields. A real receipt with false serviceAcknowledged or the wrong sequence makes the outcome uncertain.

Only one writer may execute across all actor awaits. The producer may replace one pending frame; it cannot launch another write. Recheck generation, operation token and relevant phase after every await, including calls to the asynchronous clock. Generation is necessary but not sufficient: pause does not create a new session, so phase and writer-token checks still matter.

Pause semantics are explicit: drop pending movement, stop producing, and settle an existing write within its original deadline. If that write succeeds, freeze at that write's frame; otherwise use the last known safe frame or enter unknown when service effects are uncertain. Do not claim the user paused at a coordinate the service never acknowledged. `pause()` returns only after the pause state is settled or uncertainty is published. Resume must not overtake this transition. During settling, prevent new starts/resumes and expose a static pending-pause message.

Stop during a pending pause wins. Stop invalidates the generation and suppresses both old success and old failure publications. Coalesce concurrent stops into the same cleanup operation; a second caller must not issue a second clear while the first is in flight. An already canceled operation cannot produce a new write.

When snapshot is called immediately after an extended suspension, evaluate the same stale-scheduler condition before returning an unqualified running state. UI polling must not temporarily show a fresh running position far down the route while the producer has not yet processed a stall.

Singleton legs and final endpoints still require successful acceptance. Never enter holding or awaitingBoundaryConfirmation before the endpoint operation settles. Confirming a singleton next leg must not automatically confirm a further segment.

## 5. Startup recovery and connection loss

With recoveryRequired=true, `stopAndClear()` must not return notActive merely because this process has no timeline. Enter stopping, establish a reviewed authorized service connection in a recovery-only path, send no location-setting command, request clear, then disconnect. Success requires actual clear acknowledgement and no unresolved writer. Prepare/clear/close uncertainty remains unknown and must not unlock hold/start. The caller keeps its unresolved-session marker until reconciliation succeeds.

Normal idle instances with no prior unresolved state may return notActive. A normal failed start that demonstrably had no service side effect can remain stopped. Do not infer that proof solely from an arbitrary thrown error. Keep a private state flag for possible service effects.

For native holding/paused sessions, a lost connection must reach the runtime even when there is no periodic coordinate write. Within DeviceRuntime, an optional public `BackendHealthReporting: Sendable` protocol may expose `healthEvents() async -> AsyncStream<BackendHealthEvent>`, with static events `connectionLost` and `stateUncertain`. SessionRunner conditionally subscribes to this module-owned capability; the real DeviceServiceBackend implements it when its transport supports reliable reporting. Events quarantine the backend and make the active session unknown. They never auto-resume it. Bound buffering to the latest event and cancel the subscription on stop.

A native backend without reliable loss reporting is not certified for sustained hold/background operation. Preview does not need to fake native health. Do not invent an acknowledged heartbeat unsupported by the underlying library.

## 6. C04 splice transaction and AppModel agreement

Use a pure module-owned `SessionTimelineSplicer` helper for candidate construction. Input is the immutable old generated-driving Timeline, anchor, and suffix. Validate all suffix numeric values, exactly one continuous leg, no gap metadata, matching first coordinate/distance/speed, and matching final coordinate/absolute distance with zero final speed. Spatial and speed continuity tolerances are 0.01 m and 0.01 m/s. Source endpoints remain exact where supplied.

Build old knots strictly before anchor time, append the exact original anchor frame once, then suffix knots after index zero with their times shifted by anchor time. The combined result, not merely the suffix, must obey the 500,000-knot and 24-hour bounds. Suffix distances remain absolute.

Candidate construction can be expensive. Before committing, obtain fresh monotonic time and revalidate current generation, revision, phase and unexpired anchor. Any await during construction or validation requires these checks again. The final assignment of timeline and increment of revision is atomic, with no await between its final guards and mutation. Once that assignment succeeds, return success rather than checking cancellation afterward and throwing as if no change occurred.

That success is Agent 04's commit point for updating its presentation-only timeline mirror and remaining duration. The runtime remains the sole timing authority. Existing pending writes before the future anchor remain valid; pending points at or beyond the changed interval must be recalculated or discarded. No sequence reset, origin reset, or immediate movement to the future anchor is allowed.

## 7. Required additional race and timing tests

Use ManualClock registration/completion barriers. Do not advance an hour in one step when the test is meant to model uninterrupted 2 Hz playback; that correctly triggers the stall policy instead. To test drift over an hour, advance one registered deadline at a time and explicitly settle the fake operation. Avoid Task.sleep and unbounded yield loops.

| Test | Required assertion |
|---|---|
| `testInitialWriteLatencyDoesNotConsumePlayback` | Prepare and first write take controlled time; first running frame is elapsed zero, not their total latency. |
| `testOneHourHasNoAccumulatedWriteDelay` | With 40 ms fake write latency and normal wakes, endpoint is due at 3,600 s of playback, not 3,888 s. |
| `testPauseSettlesInFlightFrame` | A newer in-flight frame succeeds during pause; resume starts at that exact safe frame, not an earlier or unsent one. |
| `testStopWinsOverPendingPause` | Stop, then old pause completion: phase cannot become paused/running again; no additional set occurs. |
| `testConcurrentStopClearsOnce` | Two callers share one cleanup outcome and one clear invocation. |
| `testThreeSecondWriteTimeoutQuarantinesChannel` | A delayed set reaches its deadline; no second set/clear is queued on the uncertain channel. |
| `testSnapshotProcessesSuspensionBeforeClaimingRunning` | Clock advances beyond five seconds without producer execution; snapshot cannot claim uninterrupted current playback. |
| `testStartupRecoveryDoesNotSetCoordinate` | recoveryRequired=true: start rejected; stop performs prepare/clear/disconnect with zero set calls. |
| `testFailedStartupRecoveryRemainsUnknown` | Failed recovery clear does not return notActive or enable a new session. |
| `testHealthLossWhileHoldingBecomesUnknown` | Optional health stream emits connectionLost during hold; state becomes unknown without waiting for another set. |
| `testExpiredDuringSpliceConstructionRejected` | Clock passes the future anchor before final guard; old timeline/revision remain unchanged. |
| `testCommittedSpliceIsNotReportedAsCancelled` | Cancellation after the atomic commit cannot turn a successful replacement into a reported no-change result. |
| `testCombinedSpliceResourceLimit` | Individually legal prefix/suffix whose union exceeds the cap rejects before mutation. |

Run RuntimeClockTests, SessionRunnerTests, SessionFailureTests, DrivingSpliceTests and DeviceServiceBackendTests separately; require nonzero counts, then run Scripts/test.sh. Repeat deterministic race suites ten times and record failures rather than removing assertions. A manual-clock proof does not establish native transport cancellation.

## 8. Hardware implementation and validation gate

The actual bridge remains conditional on reviewed idevice API/ABI, reproducible build slices, signing, pairing and a real authorized connection. A guessed symbol declaration is not implementation. Record build commands, pinned source revision, transitive notices, tested architecture and exact OS build before enabling it.

To avoid the circular 'G5 must pass before G5 can be tested' rule, coordinate a DEBUG-only device-validation composition with Agent 04. It requires explicit local operator consent and validated connection prerequisites, shows 'Unverified device validation', and is absent from Release. It may exercise hold/clear/short playback solely to collect G5 evidence; it is not a certified device-mode release toggle. The normal device mode stays disabled until the matrix is verified.

Observer collection stays independent. Locked-screen results need legitimate reviewed sampling, not inference from the simulator UI. Native background behavior, clear restoration, pairing accessibility while locked and library timeouts remain unverified until measured. Do not close G5/G6 or enable production mode from a fake transport.
