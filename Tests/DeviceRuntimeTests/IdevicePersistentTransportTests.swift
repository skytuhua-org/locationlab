import XCTest
import LocationContracts
@testable import DeviceRuntime

private actor FakePersistentSession: PersistentCommandSession {
    private var incoming: [String]
    private(set) var sentLines: [String] = []
    private(set) var closeCount = 0

    init(incoming: [String]) {
        self.incoming = incoming
    }

    func nextLine() async throws -> String {
        guard !incoming.isEmpty else { throw RuntimeError.backendUnavailable }
        return incoming.removeFirst()
    }

    func sendLine(_ line: String) async throws {
        sentLines.append(line)
    }

    func close() async {
        closeCount += 1
    }
}

private struct FakePersistentRunner: PersistentCommandRunning {
    let session: any PersistentCommandSession
    func start() async throws -> any PersistentCommandSession { session }
}

private actor SequencedFakePersistentRunner: PersistentCommandRunning {
    private var sessions: [any PersistentCommandSession]

    init(sessions: [any PersistentCommandSession]) {
        self.sessions = sessions
    }

    func start() async throws -> any PersistentCommandSession {
        guard !sessions.isEmpty else { throw RuntimeError.backendUnavailable }
        return sessions.removeFirst()
    }
}

private actor RetryableFakeRunner: PersistentCommandRunning {
    private let session: any PersistentCommandSession
    private var attempts = 0

    init(session: any PersistentCommandSession) {
        self.session = session
    }

    func start() async throws -> any PersistentCommandSession {
        attempts += 1
        if attempts == 1 { throw RuntimeError.backendUnavailable }
        return session
    }

    func attemptCount() -> Int { attempts }
}

final class IdevicePersistentTransportTests: XCTestCase {
    func testPrepareConsumesReadyAndKeepsSessionOpen() async throws {
        let session = FakePersistentSession(incoming: ["ready"])
        let transport = IdevicePersistentTransport(runner: FakePersistentRunner(session: session))
        let preparation = try await transport.prepare()
        XCTAssertTrue(preparation.authorizedDevice)
        XCTAssertTrue(preparation.locationServiceAvailable)
    }

    func testPrepareRetriesAfterHelperExitWithBackoff() async throws {
        let session = FakePersistentSession(incoming: ["ready"])
        let runner = RetryableFakeRunner(session: session)
        let transport = IdevicePersistentTransport(runner: runner)

        _ = try await transport.prepare()

        let attempts = await runner.attemptCount()
        XCTAssertEqual(attempts, 2)
    }

    func testSetAndClearUsePersistentSessionAndServiceAcknowledgement() async throws {
        let session = FakePersistentSession(incoming: [
            "ready",
            "set-service-acknowledged",
            "clear-service-acknowledged"
        ])
        let transport = IdevicePersistentTransport(runner: FakePersistentRunner(session: session))
        _ = try await transport.prepare()
        let coordinate = try Coordinate(latitude: 37.3317, longitude: -122.0302)
        let setResult = try await transport.setCoordinate(coordinate, operationID: 7)
        let clearResult = try await transport.clear()
        XCTAssertTrue(setResult.acknowledged)
        XCTAssertTrue(clearResult.acknowledged)
        let sent = await session.sentLines
        XCTAssertEqual(sent, ["set 37.3317 -122.0302", "clear"])
    }

    func testTransportCompletionWithoutServiceProofIsNotAcknowledged() async throws {
        let session = FakePersistentSession(incoming: ["ready", "set-transport-complete"])
        let transport = IdevicePersistentTransport(runner: FakePersistentRunner(session: session))
        _ = try await transport.prepare()
        let result = try await transport.setCoordinate(try Coordinate(latitude: 1, longitude: 2), operationID: 1)
        XCTAssertFalse(result.acknowledged)
    }

    func testMalformedProtocolFailsClosed() async {
        let session = FakePersistentSession(incoming: ["ready", "unexpected-response"])
        let transport = IdevicePersistentTransport(runner: FakePersistentRunner(session: session))
        do {
            _ = try await transport.prepare()
            _ = try await transport.setCoordinate(try Coordinate(latitude: 1, longitude: 2), operationID: 1)
            XCTFail("expected protocol failure")
        } catch {}
    }

    func testSetTransportErrorInvalidatesPersistentSession() async {
        let session = FakePersistentSession(incoming: ["ready", "set-error transport-failed"])
        let transport = IdevicePersistentTransport(runner: FakePersistentRunner(session: session))
        do {
            _ = try await transport.prepare()
            _ = try await transport.setCoordinate(try Coordinate(latitude: 1, longitude: 2), operationID: 1)
            XCTFail("expected transport failure")
        } catch {}
        let closes = await session.closeCount
        XCTAssertEqual(closes, 1)
    }

    func testPrepareStartsReplacementAfterTransportFailure() async throws {
        let staleSession = FakePersistentSession(incoming: ["ready", "set-error transport-failed"])
        let replacementSession = FakePersistentSession(incoming: ["ready", "set-service-acknowledged"])
        let transport = IdevicePersistentTransport(
            runner: SequencedFakePersistentRunner(sessions: [staleSession, replacementSession])
        )
        _ = try await transport.prepare()
        await expectAsyncThrows {
            _ = try await transport.setCoordinate(
                try Coordinate(latitude: 1, longitude: 2),
                operationID: 1
            )
        }

        let replacementPreparation = try await transport.prepare()
        XCTAssertTrue(replacementPreparation.authorizedDevice)
        let acknowledgement = try await transport.setCoordinate(
            try Coordinate(latitude: 1, longitude: 2),
            operationID: 2
        )
        XCTAssertTrue(acknowledgement.acknowledged)
        let staleCloseCount = await staleSession.closeCount
        XCTAssertEqual(staleCloseCount, 1)
    }

    func testClearTransportErrorInvalidatesPersistentSession() async {
        let session = FakePersistentSession(incoming: ["ready", "clear-error transport-failed"])
        let transport = IdevicePersistentTransport(runner: FakePersistentRunner(session: session))
        do {
            _ = try await transport.prepare()
            _ = try await transport.clear()
            XCTFail("expected transport failure")
        } catch {}
        let closes = await session.closeCount
        XCTAssertEqual(closes, 1)
    }

    func testCloseClosesSamePersistentSessionOnce() async throws {
        let session = FakePersistentSession(incoming: ["ready"])
        let transport = IdevicePersistentTransport(runner: FakePersistentRunner(session: session))
        _ = try await transport.prepare()
        await transport.close()
        await transport.close()
        let closes = await session.closeCount
        XCTAssertEqual(closes, 1)
    }
}

#if os(macOS)
final class ProcessPersistentCommandSessionTests: XCTestCase {
    func testCancellingBlockedWriteTerminatesHelperProcess() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let helper = directory.appendingPathComponent("fake-blocking-helper.py")
        let started = directory.appendingPathComponent("write-started")
        let terminated = directory.appendingPathComponent("helper-terminated")
        let script = """
        #!/usr/bin/env python3
        import signal
        import sys
        import time
        started = "\(started.path)"
        terminated = "\(terminated.path)"
        def finish(signum, frame):
            open(terminated, 'w').close()
            sys.exit(0)
        signal.signal(signal.SIGTERM, finish)
        print('ready', flush=True)
        for raw in sys.stdin:
            if raw.startswith('set '):
                open(started, 'w').close()
                while True:
                    time.sleep(1)
        """
        try script.write(to: helper, atomically: true, encoding: .utf8)
        try FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: helper.path)

        let transport = IdevicePersistentTransport(
            runner: ProcessPersistentCommandRunner.usb(executablePath: helper.path)
        )
        _ = try await transport.prepare()
        let write = Task {
            try await transport.setCoordinate(try Coordinate(latitude: 1, longitude: 2), operationID: 1)
        }
        let startedWrite = await waitForFile(started, attempts: 100)
        XCTAssertTrue(startedWrite)
        write.cancel()
        do {
            _ = try await write.value
            XCTFail("cancelled write unexpectedly succeeded")
        } catch {}
        XCTAssertTrue(FileManager.default.fileExists(atPath: terminated.path))
    }


    func testUSBRunnerUsesUSBHelperMode() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let helper = directory.appendingPathComponent("fake-usb-helper.py")
        let script = """
        #!/usr/bin/env python3
        import sys
        if sys.argv[1:] != ['serve', 'usb']:
            sys.exit(2)
        print('ready', flush=True)
        for raw in sys.stdin:
            if raw.strip() == 'close':
                print('closed', flush=True)
                break
        """
        try script.write(to: helper, atomically: true, encoding: .utf8)
        try FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: helper.path)

        let transport = IdevicePersistentTransport(runner: ProcessPersistentCommandRunner.usb(executablePath: helper.path))
        let preparation = try await transport.prepare()
        XCTAssertTrue(preparation.authorizedDevice)
        XCTAssertTrue(preparation.locationServiceAvailable)
        await transport.close()
    }

    func testWifiRunnerUsesWifiHelperMode() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let helper = directory.appendingPathComponent("fake-wifi-helper.py")
        let script = """
        #!/usr/bin/env python3
        import sys
        if sys.argv[1:] != ['serve', 'wifi', 'pairing.plist']:
            sys.exit(2)
        print('ready', flush=True)
        for raw in sys.stdin:
            if raw.strip() == 'close':
                print('closed', flush=True)
                break
        """
        try script.write(to: helper, atomically: true, encoding: .utf8)
        try FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: helper.path)

        let transport = IdevicePersistentTransport(
            runner: ProcessPersistentCommandRunner.wifi(
                executablePath: helper.path,
                pairingFilePath: "pairing.plist"
            )
        )
        let preparation = try await transport.prepare()
        XCTAssertTrue(preparation.authorizedDevice)
        await transport.close()
    }


    func testRemotePairingRunnerUsesRemotePairingHelperMode() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let helper = directory.appendingPathComponent("fake-rp-helper.py")
        let script = """
        #!/usr/bin/env python3
        import sys
        if sys.argv[1:] != ['serve', 'rp', '192.0.2.10', 'pairing.plist', '49152']:
            sys.exit(2)
        print('ready', flush=True)
        for raw in sys.stdin:
            if raw.strip() == 'close':
                print('closed', flush=True)
                break
        """
        try script.write(to: helper, atomically: true, encoding: .utf8)
        try FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: helper.path)

        let transport = IdevicePersistentTransport(
            runner: ProcessPersistentCommandRunner.remotePairing(
                executablePath: helper.path,
                deviceIP: "192.0.2.10",
                pairingFilePath: "pairing.plist"
            )
        )
        let preparation = try await transport.prepare()
        XCTAssertTrue(preparation.authorizedDevice)
        XCTAssertTrue(preparation.locationServiceAvailable)
        await transport.close()
    }


    func testRepeatedProcessPrepareAndCloseDoesNotDeadlock() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let helper = directory.appendingPathComponent("fake-close-helper.py")
        let script = """
        #!/usr/bin/env python3
        import sys
        print('ready', flush=True)
        for raw in sys.stdin:
            if raw.strip() == 'close':
                print('closed', flush=True)
                break
        """
        try script.write(to: helper, atomically: true, encoding: .utf8)
        try FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: helper.path)

        for _ in 0..<20 {
            let transport = IdevicePersistentTransport(runner: ProcessPersistentCommandRunner.usb(executablePath: helper.path))
            _ = try await transport.prepare()
            await transport.close()
        }
    }

    func testProcessBackedPersistentSessionKeepsOneProcessAcrossOperations() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let helper = directory.appendingPathComponent("fake-helper.py")
        let script = """
        #!/usr/bin/env python3
        import sys
        print('ready', flush=True)
        for raw in sys.stdin:
            line = raw.strip()
            if line.startswith('set '):
                print('set-service-acknowledged', flush=True)
            elif line == 'clear':
                print('clear-service-acknowledged', flush=True)
            elif line == 'close':
                print('closed', flush=True)
                break
        """
        try script.write(to: helper, atomically: true, encoding: .utf8)
        try FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: helper.path)

        let runner = ProcessPersistentCommandRunner(
            executablePath: helper.path,
            deviceIP: "192.0.2.10",
            pairingFilePath: directory.appendingPathComponent("pairing.plist").path
        )
        let transport = IdevicePersistentTransport(runner: runner)
        _ = try await transport.prepare()
        let first = try await transport.setCoordinate(try Coordinate(latitude: 1.25, longitude: 2.5), operationID: 1)
        let second = try await transport.setCoordinate(try Coordinate(latitude: 3.25, longitude: 4.5), operationID: 2)
        let clear = try await transport.clear()
        XCTAssertTrue(first.acknowledged)
        XCTAssertTrue(second.acknowledged)
        XCTAssertTrue(clear.acknowledged)
        await transport.close()
    }

    private func waitForFile(_ url: URL, attempts: Int) async -> Bool {
        for _ in 0..<attempts {
            if FileManager.default.fileExists(atPath: url.path) { return true }
            try? await Task.sleep(nanoseconds: 10_000_000)
        }
        return FileManager.default.fileExists(atPath: url.path)
    }
}
#endif
