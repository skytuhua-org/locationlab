import XCTest
import LocationContracts
import DeviceRuntime

final class RuntimeClockTests: XCTestCase, @unchecked Sendable {
    func testClockDeadlineArithmetic() {
        XCTAssertEqual(SessionTiming.nanoseconds(fromSeconds: 0.5), 500_000_000)
        XCTAssertEqual(SessionTiming.nanoseconds(fromSeconds: 2), 2_000_000_000)
        XCTAssertNil(SessionTiming.nanoseconds(fromSeconds: -0.1))
        XCTAssertNil(SessionTiming.nanoseconds(fromSeconds: .infinity))
        XCTAssertEqual(SessionTiming.checkedAdd(10, 20), 30)
        XCTAssertNil(SessionTiming.checkedAdd(UInt64.max, 1))
        XCTAssertEqual(SessionTiming.clampedAdd(UInt64.max - 1, 2), UInt64.max)

        let duration = SessionTiming.duration(forNanosecondsSinceOrigin: 1_500_000_000)
        XCTAssertEqual(duration?.components.seconds, 1)
        XCTAssertEqual(duration?.components.attoseconds, 500_000_000_000_000_000)
    }

    func testManualClockWakesAtExactDeadline() async throws {
        let clock = ManualClock()
        let sleeper = Task { try await clock.sleep(untilNanoseconds: 500_000_000) }

        let registered = await pumpUntil { await clock.waiterCount() == 1 }
        XCTAssertTrue(registered)
        try await clock.advance(to: 499_999_999)
        let beforeDeadlineCount = await clock.waiterCount()
        XCTAssertEqual(beforeDeadlineCount, 1)
        try await clock.advance(to: 500_000_000)
        try await sleeper.value
        let afterDeadlineCount = await clock.waiterCount()
        XCTAssertEqual(afterDeadlineCount, 0)
    }

    func testManualClockCancellation() async throws {
        let clock = ManualClock()
        let sleeper = Task { try await clock.sleep(untilNanoseconds: 1_000_000_000) }
        let registered = await pumpUntil { await clock.waiterCount() == 1 }
        XCTAssertTrue(registered)

        sleeper.cancel()
        do {
            try await sleeper.value
            XCTFail("cancelled sleep unexpectedly completed")
        } catch {
            XCTAssertTrue(error is CancellationError)
        }
        let removed = await pumpUntil { await clock.waiterCount() == 0 }
        XCTAssertTrue(removed)
    }

    func testElapsedFromMonotonicOrigin() {
        let elapsed = SessionTiming.elapsedSeconds(
            anchorSeconds: 10,
            originNanoseconds: 1_000_000_000,
            nowNanoseconds: 3_500_000_000,
            playbackRate: 2,
            durationSeconds: 60
        )
        XCTAssertEqual(elapsed, 15, accuracy: 0.000_000_001)
    }

    func testElapsedClampAndOverflow() {
        let clamped = SessionTiming.elapsedSeconds(
            anchorSeconds: 58,
            originNanoseconds: 0,
            nowNanoseconds: 10_000_000_000,
            playbackRate: 1,
            durationSeconds: 60
        )
        XCTAssertEqual(clamped, 60)

        let backwards = SessionTiming.elapsedSeconds(
            anchorSeconds: 7,
            originNanoseconds: 10,
            nowNanoseconds: 1,
            playbackRate: 1,
            durationSeconds: 60
        )
        XCTAssertEqual(backwards, 7)

        let overflowSafe = SessionTiming.elapsedSeconds(
            anchorSeconds: 0,
            originNanoseconds: 0,
            nowNanoseconds: UInt64.max,
            playbackRate: 4,
            durationSeconds: 60
        )
        XCTAssertEqual(overflowSafe, 60)
    }

    func testRecordingBackendControlledCompletionAndCancellation() async throws {
        let backend = RecordingBackend()
        await backend.configure(set: .manual)
        let coordinate = try Coordinate(latitude: 37, longitude: -122)

        let controlled = Task { try await backend.setCoordinate(coordinate, sequence: 9) }
        let controlledRegistered = await pumpUntil { await backend.pendingSetCount() == 1 }
        XCTAssertTrue(controlledRegistered)
        let completed = await backend.completeNextSet(serviceAcknowledged: true)
        XCTAssertTrue(completed)
        let receipt = try await controlled.value
        XCTAssertEqual(receipt, EmissionReceipt(sequence: 9, serviceAcknowledged: true))

        let cancelled = Task { try await backend.setCoordinate(coordinate, sequence: 10) }
        let cancelledRegistered = await pumpUntil { await backend.pendingSetCount() == 1 }
        XCTAssertTrue(cancelledRegistered)
        cancelled.cancel()
        do {
            _ = try await cancelled.value
            XCTFail("cancelled backend write unexpectedly succeeded")
        } catch {
            XCTAssertTrue(error is CancellationError)
        }
        let pendingRemoved = await pumpUntil { await backend.pendingSetCount() == 0 }
        XCTAssertTrue(pendingRemoved)
    }
}
