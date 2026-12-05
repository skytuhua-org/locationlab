import Foundation
import LocationContracts

/// A persistent host-side command session. Location simulation requires the developer-service
/// connection to remain open between writes, so one-shot helper invocations are not valid proof
/// of physical behavior.
public protocol PersistentCommandSession: Sendable {
    func nextLine() async throws -> String
    func sendLine(_ line: String) async throws
    func close() async
}

public protocol PersistentCommandRunning: Sendable {
    func start() async throws -> any PersistentCommandSession
}

/// Host-side physical-device transport using a persistent, operator-built location-helper process.
/// The helper owns pairing and native transport details. Acknowledgement is true only for the
/// explicit `service-acknowledged` protocol result; transport completion without service proof
/// remains unacknowledged.
public struct IdevicePersistentTransport: DeveloperTransport {
    private actor SessionState {
        private var session: (any PersistentCommandSession)?

        func current() -> (any PersistentCommandSession)? { session }
        func store(_ session: any PersistentCommandSession) { self.session = session }
        func take() -> (any PersistentCommandSession)? {
            defer { session = nil }
            return session
        }
    }

    private let runner: any PersistentCommandRunning
    private let state = SessionState()

    public init(runner: any PersistentCommandRunning) {
        self.runner = runner
    }

    public func prepare() async throws -> DeviceTransportPreparation {
        if await state.current() == nil {
            let session = try await startReadySessionWithBackoff()
            await state.store(session)
        }
        return DeviceTransportPreparation(authorizedDevice: true, locationServiceAvailable: true)
    }

    public func setCoordinate(_ coordinate: Coordinate, operationID: UInt64) async throws -> DeviceTransportAcknowledgement {
        let session = try await preparedSession()
        let line: String
        do {
            try await session.sendLine("set \(coordinate.latitude) \(coordinate.longitude)")
            line = try await session.nextLine()
        } catch {
            await invalidateSession()
            throw error
        }
        switch line {
        case "set-service-acknowledged":
            return DeviceTransportAcknowledgement(acknowledged: true)
        case "set-transport-complete":
            return DeviceTransportAcknowledgement(acknowledged: false)
        default:
            await invalidateSession()
            throw RuntimeError.backendUnavailable
        }
    }

    public func clear() async throws -> DeviceTransportAcknowledgement {
        let session = try await preparedSession()
        let line: String
        do {
            try await session.sendLine("clear")
            line = try await session.nextLine()
        } catch {
            await invalidateSession()
            throw error
        }
        switch line {
        case "clear-service-acknowledged":
            return DeviceTransportAcknowledgement(acknowledged: true)
        case "clear-transport-complete":
            return DeviceTransportAcknowledgement(acknowledged: false)
        default:
            await invalidateSession()
            throw RuntimeError.backendUnavailable
        }
    }

    public func close() async {
        guard let session = await state.take() else { return }
        await session.close()
    }

    private func startReadySessionWithBackoff() async throws -> any PersistentCommandSession {
        var backoffNanoseconds: UInt64 = 250_000_000
        while !Task.isCancelled {
            do {
                let session = try await runner.start()
                do {
                    guard try await session.nextLine() == "ready" else {
                        throw RuntimeError.backendUnavailable
                    }
                    return session
                } catch {
                    await session.close()
                    throw error
                }
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                guard !Task.isCancelled else { throw CancellationError() }
                try await Task.sleep(nanoseconds: backoffNanoseconds)
                backoffNanoseconds = min(backoffNanoseconds * 2, 30_000_000_000)
            }
        }
        throw CancellationError()
    }

    private func preparedSession() async throws -> any PersistentCommandSession {
        guard let session = await state.current() else { throw RuntimeError.backendUnavailable }
        return session
    }

    private func invalidateSession() async {
        guard let session = await state.take() else { return }
        await session.close()
    }
}

#if os(macOS)
public struct ProcessPersistentCommandRunner: PersistentCommandRunning {
    private enum Connection: Sendable {
        case usb
        case tcp(deviceIP: String, pairingFilePath: String)
        case wifi(pairingFilePath: String)
        case remotePairing(deviceIP: String, pairingFilePath: String, port: UInt16)
    }

    private let executablePath: String
    private let connection: Connection

    public init(executablePath: String, deviceIP: String, pairingFilePath: String) {
        self.executablePath = executablePath
        self.connection = .tcp(deviceIP: deviceIP, pairingFilePath: pairingFilePath)
    }

    private init(executablePath: String, connection: Connection) {
        self.executablePath = executablePath
        self.connection = connection
    }

    public static func usb(executablePath: String) -> ProcessPersistentCommandRunner {
        ProcessPersistentCommandRunner(executablePath: executablePath, connection: .usb)
    }

    public static func wifi(
        executablePath: String,
        pairingFilePath: String
    ) -> ProcessPersistentCommandRunner {
        ProcessPersistentCommandRunner(
            executablePath: executablePath,
            connection: .wifi(pairingFilePath: pairingFilePath)
        )
    }

    public static func remotePairing(
        executablePath: String,
        deviceIP: String,
        pairingFilePath: String,
        port: UInt16 = 49_152
    ) -> ProcessPersistentCommandRunner {
        ProcessPersistentCommandRunner(
            executablePath: executablePath,
            connection: .remotePairing(deviceIP: deviceIP, pairingFilePath: pairingFilePath, port: port)
        )
    }

    public func start() async throws -> any PersistentCommandSession {
        guard validPath(executablePath) else { throw RuntimeError.backendUnavailable }
        let arguments: [String]
        switch connection {
        case .usb:
            arguments = ["serve", "usb"]
        case let .tcp(deviceIP, pairingFilePath):
            guard validDeviceIP(deviceIP), validPath(pairingFilePath) else {
                throw RuntimeError.backendUnavailable
            }
            arguments = ["serve", "tcp", deviceIP, pairingFilePath]
        case let .wifi(pairingFilePath):
            guard validPath(pairingFilePath) else { throw RuntimeError.backendUnavailable }
            arguments = ["serve", "wifi", pairingFilePath]
        case let .remotePairing(deviceIP, pairingFilePath, port):
            guard validDeviceIP(deviceIP), validPath(pairingFilePath), port != 0 else {
                throw RuntimeError.backendUnavailable
            }
            arguments = ["serve", "rp", deviceIP, pairingFilePath, String(port)]
        }
        return try await ProcessPersistentCommandSession.start(
            executablePath: executablePath,
            arguments: arguments
        )
    }

    private func validDeviceIP(_ value: String) -> Bool {
        !value.isEmpty && value.count <= 128 && value.allSatisfy { character in
            character.isLetter || character.isNumber || character == "." || character == ":" || character == "-"
        }
    }

    private func validPath(_ value: String) -> Bool {
        !value.isEmpty && value.count <= 1024 && value.allSatisfy { !$0.isNewline && $0 != "\0" }
    }
}

public actor ProcessPersistentCommandSession: PersistentCommandSession {
    private let process: Process
    private let input: FileHandle
    private var readerTask: Task<Void, Never>?
    private var pendingLines: [String] = []
    private var waiters: [UInt64: CheckedContinuation<String, Error>] = [:]
    private var nextWaiterID: UInt64 = 0
    private var outputFinished = false
    private var closed = false
    private let pendingOutput: FileHandle

    public static func start(executablePath: String, arguments: [String]) async throws -> ProcessPersistentCommandSession {
        let session = try ProcessPersistentCommandSession(executablePath: executablePath, arguments: arguments)
        await session.startReader()
        return session
    }

    private init(executablePath: String, arguments: [String]) throws {
        let process = Process()
        let inputPipe = Pipe()
        let outputPipe = Pipe()
        process.executableURL = URL(fileURLWithPath: executablePath)
        process.arguments = arguments
        process.standardInput = inputPipe
        process.standardOutput = outputPipe
        process.standardError = FileHandle.nullDevice
        self.process = process
        self.input = inputPipe.fileHandleForWriting
        try process.run()
        self.pendingOutput = outputPipe.fileHandleForReading
    }

    deinit {
        readerTask?.cancel()
        if process.isRunning { process.terminate() }
    }

    private func startReader() {
        let output = pendingOutput
        readerTask = Task { [weak self] in
            do {
                for try await line in output.bytes.lines {
                    await self?.appendLine(line)
                }
            } catch {
                // EOF and reader cancellation both finish the protocol stream below.
            }
            await self?.finishOutput()
        }
    }

    public func nextLine() async throws -> String {
        if !pendingLines.isEmpty {
            return pendingLines.removeFirst()
        }
        guard !outputFinished, !closed else { throw RuntimeError.backendUnavailable }
        let waiterID = nextWaiterID
        nextWaiterID += 1
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                waiters[waiterID] = continuation
                if Task.isCancelled, let waiter = waiters.removeValue(forKey: waiterID) {
                    waiter.resume(throwing: CancellationError())
                    terminateForCancellation()
                }
            }
        } onCancel: {
            Task { await self.cancelWaiter(waiterID) }
        }
    }

    public func sendLine(_ line: String) async throws {
        guard !closed, process.isRunning, !outputFinished else { throw RuntimeError.backendUnavailable }
        guard !line.contains("\n"), !line.contains("\r"), !line.isEmpty, line.count <= 512 else {
            throw RuntimeError.backendUnavailable
        }
        do {
            try input.write(contentsOf: Data((line + "\n").utf8))
        } catch {
            throw RuntimeError.backendUnavailable
        }
    }

    public func close() async {
        guard !closed else { return }
        closed = true
        if process.isRunning {
            try? input.write(contentsOf: Data("close\n".utf8))
            try? input.close()
            for _ in 0..<20 where process.isRunning {
                try? await Task.sleep(nanoseconds: 25_000_000)
            }
            if process.isRunning { process.terminate() }
        } else {
            try? input.close()
        }
        if process.isRunning {
            process.terminate()
            for _ in 0..<20 where process.isRunning {
                try? await Task.sleep(nanoseconds: 10_000_000)
            }
        }
        if process.isRunning { kill(process.processIdentifier, SIGKILL) }
        readerTask?.cancel()
        finishOutput()
    }

    private func appendLine(_ line: String) {
        if let (id, waiter) = waiters.min(by: { $0.key < $1.key }) {
            waiters.removeValue(forKey: id)
            waiter.resume(returning: line)
        } else {
            pendingLines.append(line)
        }
    }

    private func finishOutput() {
        guard !outputFinished else { return }
        outputFinished = true
        let remaining = waiters.values
        waiters.removeAll()
        for waiter in remaining {
            waiter.resume(throwing: RuntimeError.backendUnavailable)
        }
    }

    private func cancelWaiter(_ waiterID: UInt64) {
        guard let waiter = waiters.removeValue(forKey: waiterID) else { return }
        waiter.resume(throwing: CancellationError())
        terminateForCancellation()
    }

    private func terminateForCancellation() {
        closed = true
        try? input.close()
        if process.isRunning { process.terminate() }
        finishOutput()
    }
}
#endif
