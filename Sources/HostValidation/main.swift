import Foundation
import LocationContracts
import ReplayCore
import DrivingCore
import DeviceRuntime
import HostRelay

private enum HostValidationError: Error, CustomStringConvertible {
    case usage
    case invalidInput(String)
    case validationFailed(String)

    var description: String {
        switch self {
        case .usage:
            return """
            usage:
              locationlab-host hold usb <helper> <latitude> <longitude> <seconds>
              locationlab-host hold rp <helper> <device-ip> <pairing-file> <latitude> <longitude> <seconds>
              locationlab-host gpx usb <helper> <gpx-file> <maximum-mps> <playback-rate>
              locationlab-host gpx rp <helper> <device-ip> <pairing-file> <gpx-file> <maximum-mps> <playback-rate>
              locationlab-host drive usb <helper> <origin-latitude> <origin-longitude> <destination-latitude> <destination-longitude>
              locationlab-host drive rp <helper> <device-ip> <pairing-file> <origin-latitude> <origin-longitude> <destination-latitude> <destination-longitude>
              locationlab-host serve usb <helper> [token] [port]
              locationlab-host serve wifi <helper> <pairing-file> <token> <port>
              locationlab-host serve rp <helper> <device-ip> <pairing-file> [token] [port]
            """
        case .invalidInput(let detail), .validationFailed(let detail):
            return detail
        }
    }
}

private enum ConnectionSpec {
    case usb(helper: String)
    case wifi(helper: String, pairingFile: String)
    case remotePairing(helper: String, deviceIP: String, pairingFile: String)

    var runner: ProcessPersistentCommandRunner {
        switch self {
        case .usb(let helper):
            return .usb(executablePath: helper)
        case .wifi(let helper, let pairingFile):
            return .wifi(executablePath: helper, pairingFilePath: pairingFile)
        case .remotePairing(let helper, let deviceIP, let pairingFile):
            return .remotePairing(
                executablePath: helper,
                deviceIP: deviceIP,
                pairingFilePath: pairingFile
            )
        }
    }
}

@main
private struct LocationLabHostValidation {
    static func main() async {
        do {
            try await run()
        } catch {
            FileHandle.standardError.write(Data("locationlab-host: \(error)\n".utf8))
            Foundation.exit(1)
        }
    }

    private static func run() async throws {
        let arguments = Array(CommandLine.arguments.dropFirst())
        guard let command = arguments.first else { throw HostValidationError.usage }
        switch command {
        case "hold":
            try await runHold(arguments)
        case "gpx":
            try await runGPX(arguments)
        case "drive":
            try await runDrive(arguments)
        case "serve":
            try await runServe(arguments)
        default:
            throw HostValidationError.usage
        }
    }

    private static func runHold(_ arguments: [String]) async throws {
        let spec: ConnectionSpec
        let latitudeText: String
        let longitudeText: String
        let secondsText: String
        if arguments.count == 6, arguments[1] == "usb" {
            spec = .usb(helper: arguments[2])
            latitudeText = arguments[3]
            longitudeText = arguments[4]
            secondsText = arguments[5]
        } else if arguments.count == 8, arguments[1] == "rp" {
            spec = .remotePairing(helper: arguments[2], deviceIP: arguments[3], pairingFile: arguments[4])
            latitudeText = arguments[5]
            longitudeText = arguments[6]
            secondsText = arguments[7]
        } else {
            throw HostValidationError.usage
        }
        guard let latitude = Double(latitudeText), latitude.isFinite, (-90...90).contains(latitude),
              let longitude = Double(longitudeText), longitude.isFinite, (-180...180).contains(longitude),
              let seconds = Double(secondsText), seconds.isFinite, (1...3_600).contains(seconds) else {
            throw HostValidationError.invalidInput("invalid hold coordinate or duration")
        }

        let coordinate = try Coordinate(latitude: latitude, longitude: longitude)
        let harness = try makeHarness(spec)
        let session = harness.session
        try await session.hold(coordinate)
        let now = await harness.clock.nowNanoseconds()
        try await harness.clock.sleep(untilNanoseconds: now + UInt64(seconds * 1_000_000_000))
        let active = await session.snapshot()
        guard active.phase == .holding, active.lastAcknowledgedSequence != nil else {
            await harness.finishWithoutThrowing()
            throw HostValidationError.validationFailed("hold did not reach an acknowledged active state")
        }
        let outcome = await session.stopAndClear()
        await harness.backend.disconnect()
        print("hold-validation outcome=\(outcome.rawValue) acknowledged-sequence=\(active.lastAcknowledgedSequence ?? 0)")
        guard outcome == .serviceAcknowledged else {
            throw HostValidationError.validationFailed("clear was not service acknowledged")
        }
    }

    private static func runGPX(_ arguments: [String]) async throws {
        let spec: ConnectionSpec
        let gpxPath: String
        let speedText: String
        let rateText: String
        if arguments.count == 6, arguments[1] == "usb" {
            spec = .usb(helper: arguments[2])
            gpxPath = arguments[3]
            speedText = arguments[4]
            rateText = arguments[5]
        } else if arguments.count == 8, arguments[1] == "rp" {
            spec = .remotePairing(helper: arguments[2], deviceIP: arguments[3], pairingFile: arguments[4])
            gpxPath = arguments[5]
            speedText = arguments[6]
            rateText = arguments[7]
        } else {
            throw HostValidationError.usage
        }
        guard let maximumSpeed = Double(speedText), maximumSpeed.isFinite, maximumSpeed > 0, maximumSpeed <= 100,
              let rate = Double(rateText), rate.isFinite, (0.25...4).contains(rate) else {
            throw HostValidationError.invalidInput("invalid dynamic GPX speed or playback rate")
        }
        let data = try Data(contentsOf: URL(fileURLWithPath: gpxPath))
        let document = try GPXImporter().parse(data)
        guard let track = document.tracks.first else { throw HostValidationError.invalidInput("GPX has no track") }
        let timeline = try RecordedTrackCompiler().compileDynamicSpeed(
            track,
            maximumMetersPerSecond: maximumSpeed,
            gapPolicy: .pauseAtBoundary
        )

        let harness = try makeHarness(spec)
        let session = harness.session
        try await session.start(timeline, playbackRate: rate)
        let playbackSeconds = timeline.durationSeconds / rate
        let deadlineNanoseconds = await harness.clock.nowNanoseconds()
            + UInt64(min(playbackSeconds + 10, 7_200) * 1_000_000_000)

        var sawAcknowledgedWrite = false
        var completedMovement = false
        while await harness.clock.nowNanoseconds() < deadlineNanoseconds {
            let snapshot = await session.snapshot()
            sawAcknowledgedWrite = sawAcknowledgedWrite || snapshot.lastAcknowledgedSequence != nil
            if snapshot.phase == .awaitingBoundaryConfirmation {
                try? await session.confirmNextLeg()
            }
            if snapshot.phase == .stopped { break }
            if snapshot.phase == .unknown { throw HostValidationError.validationFailed("session entered unknown state") }
            if snapshot.phase == .holding, snapshot.legIndex == timeline.legs.count - 1 {
                completedMovement = true
                break
            }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }

        let outcome = await session.stopAndClear()
        await harness.backend.disconnect()
        let final = await session.snapshot()
        print("gpx-validation outcome=\(outcome.rawValue) phase=\(final.phase.rawValue) acknowledged=\(sawAcknowledgedWrite)")
        guard sawAcknowledgedWrite, completedMovement, outcome == .serviceAcknowledged else {
            throw HostValidationError.validationFailed("GPX validation did not complete movement with acknowledged set and clear")
        }
    }


    private static func runDrive(_ arguments: [String]) async throws {
        let spec: ConnectionSpec
        let coordinateText: [String]
        if arguments.count == 7, arguments[1] == "usb" {
            spec = .usb(helper: arguments[2])
            coordinateText = Array(arguments[3...6])
        } else if arguments.count == 9, arguments[1] == "rp" {
            spec = .remotePairing(helper: arguments[2], deviceIP: arguments[3], pairingFile: arguments[4])
            coordinateText = Array(arguments[5...8])
        } else {
            throw HostValidationError.usage
        }
        guard coordinateText.count == 4,
              let originLatitude = Double(coordinateText[0]), originLatitude.isFinite, (-90...90).contains(originLatitude),
              let originLongitude = Double(coordinateText[1]), originLongitude.isFinite, (-180...180).contains(originLongitude),
              let destinationLatitude = Double(coordinateText[2]), destinationLatitude.isFinite, (-90...90).contains(destinationLatitude),
              let destinationLongitude = Double(coordinateText[3]), destinationLongitude.isFinite, (-180...180).contains(destinationLongitude) else {
            throw HostValidationError.invalidInput("invalid drive endpoint coordinate")
        }

        let origin = try Coordinate(latitude: originLatitude, longitude: originLongitude)
        let destination = try Coordinate(latitude: destinationLatitude, longitude: destinationLongitude)
        let request = RouteRequest(origin: origin, destination: destination)
        let plan = try await AppleMapKitRoutingProvider().route(request)
        guard plan.policy.simulationAuthorized else { throw HostValidationError.validationFailed("route is not authorized for simulation") }
        let result = try DrivingCompiler().compile(route: plan, profile: VehicleProfile())
        guard result.timeline.source == .generatedDriving else { throw HostValidationError.validationFailed("route did not compile as driving") }
        guard result.timeline.durationSeconds <= 7_200 else {
            throw HostValidationError.invalidInput("drive validation is limited to routes of at most two hours")
        }

        let harness = try makeHarness(spec)
        let session = harness.session
        try await session.start(result.timeline, playbackRate: 1)
        let routeDistance = zip(plan.vertices, plan.vertices.dropFirst()).map { $0.0.distance(to: $0.1) }.reduce(0, +)
        print("drive-validation route-distance-m=\(routeDistance) modeled-duration-s=\(result.timeline.durationSeconds)")

        let startNanoseconds = await harness.clock.nowNanoseconds()
        let timeoutNanoseconds = UInt64((result.timeline.durationSeconds + 120) * 1_000_000_000)
        var sawAcknowledgedWrite = false
        var completedMovement = false
        while await harness.clock.nowNanoseconds() < startNanoseconds + timeoutNanoseconds {
            let snapshot = await session.snapshot()
            sawAcknowledgedWrite = sawAcknowledgedWrite || snapshot.lastAcknowledgedSequence != nil
            if snapshot.phase == .unknown { throw HostValidationError.validationFailed("session entered unknown state") }
            if snapshot.phase == .stopped { break }
            if snapshot.phase == .holding {
                completedMovement = true
                break
            }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }

        let outcome = await session.stopAndClear()
        await harness.backend.disconnect()
        let final = await session.snapshot()
        print("drive-validation outcome=\(outcome.rawValue) phase=\(final.phase.rawValue) acknowledged=\(sawAcknowledgedWrite)")
        guard sawAcknowledgedWrite, completedMovement, outcome == .serviceAcknowledged else {
            throw HostValidationError.validationFailed("drive validation did not complete movement with acknowledged set and clear")
        }
    }


    private static func runServe(_ arguments: [String]) async throws {
        let spec: ConnectionSpec
        let token: String
        let portText: String?
        if (3...5).contains(arguments.count), arguments[1] == "usb" {
            spec = .usb(helper: arguments[2])
            token = arguments.count >= 4 ? arguments[3] : generatedToken()
            portText = arguments.count == 5 ? arguments[4] : nil
        } else if (5...7).contains(arguments.count), arguments[1] == "rp" {
            spec = .remotePairing(helper: arguments[2], deviceIP: arguments[3], pairingFile: arguments[4])
            token = arguments.count >= 6 ? arguments[5] : generatedToken()
            portText = arguments.count == 7 ? arguments[6] : nil
        } else if arguments.count == 6, arguments[1] == "wifi" {
            spec = .wifi(helper: arguments[2], pairingFile: arguments[3])
            token = arguments[4]
            portText = arguments[5]
        } else {
            throw HostValidationError.usage
        }
        guard token.count >= 16, token.count <= 256, !token.contains("\n"), !token.contains("\r") else {
            throw HostValidationError.invalidInput("relay token must be 16...256 characters without newlines")
        }
        var requestedPort: UInt16 = 0
        if let portText {
            guard let parsed = UInt16(portText), parsed != 0 else {
                throw HostValidationError.invalidInput("relay port must be 1...65535")
            }
            requestedPort = parsed
        }

        let harness = try makeHarness(spec)
        let advertisesBonjour: Bool
        if case .wifi = spec {
            advertisesBonjour = true
        } else {
            advertisesBonjour = false
        }
        let server = HostRelayServer(
            session: harness.session,
            token: token,
            port: requestedPort,
            allowLAN: true,
            advertiseBonjour: advertisesBonjour
        )
        let port = try await server.start()
        if case .wifi = spec {
            print("host-relay port=\(port)")
        } else {
            let addresses = localIPv4Addresses().joined(separator: ",")
            print("host-relay port=\(port) addresses=\(addresses) token=\(token)")
        }
        print("keep this process running while controlling the device from the iOS app")
        fflush(stdout)
        let shutdownSources = installShutdownHandlers(server: server, harness: harness)
        _ = shutdownSources
        while !Task.isCancelled {
            try? await Task.sleep(nanoseconds: 3_600_000_000_000)
        }
        await server.cancel()
        await harness.finishWithoutThrowing()
    }

    private static func installShutdownHandlers(server: HostRelayServer, harness: Harness) -> [DispatchSourceSignal] {
        var sources: [DispatchSourceSignal] = []
        for signalNumber in [SIGINT, SIGTERM] {
            signal(signalNumber, SIG_IGN)
            let source = DispatchSource.makeSignalSource(signal: signalNumber, queue: .global(qos: .userInitiated))
            source.setEventHandler {
                print("shutdown requested; clearing host-controlled session")
                fflush(stdout)
                Task {
                    await server.cancel()
                    await harness.finishWithoutThrowing()
                    Foundation.exit(0)
                }
            }
            source.resume()
            sources.append(source)
        }
        return sources
    }

    private static func generatedToken() -> String {
        let alphabet = Array("ABCDEFGHJKLMNPQRSTUVWXYZ23456789")
        var generator = SystemRandomNumberGenerator()
        func group() -> String {
            String((0..<4).map { _ in alphabet[Int.random(in: 0..<alphabet.count, using: &generator)] })
        }
        return [group(), group(), group(), group()].joined(separator: "-")
    }

    private static func localIPv4Addresses() -> [String] {
        var interfaces: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&interfaces) == 0, let first = interfaces else { return [] }
        defer { freeifaddrs(interfaces) }
        var results: [String] = []
        for interface in sequence(first: first, next: { $0.pointee.ifa_next }) {
            guard interface.pointee.ifa_addr.pointee.sa_family == UInt8(AF_INET),
                  (interface.pointee.ifa_flags & UInt32(IFF_LOOPBACK)) == 0,
                  let address = interface.pointee.ifa_addr else { continue }
            var hostBuffer = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            let length = socklen_t(address.pointee.sa_len)
            guard getnameinfo(address, length, &hostBuffer, socklen_t(hostBuffer.count), nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let bytes = hostBuffer.prefix { $0 != 0 }.map { UInt8(bitPattern: $0) }
            results.append(String(decoding: bytes, as: UTF8.self))
        }
        return Array(Set(results)).sorted()
    }

    private static func makeHarness(_ spec: ConnectionSpec) throws -> Harness {
        guard FileManager.default.isExecutableFile(atPath: spec.helperPath) else {
            throw HostValidationError.invalidInput("helper is not executable")
        }
        let clock = ContinuousMonotonicClock()
        let transport = IdevicePersistentTransport(runner: spec.runner)
        let backend = DeviceServiceBackend(transport: transport, clock: clock)
        let session = SessionRunner(clock: clock, backend: backend)
        return Harness(clock: clock, backend: backend, session: session)
    }
}

private struct Harness {
    let clock: ContinuousMonotonicClock
    let backend: DeviceServiceBackend
    let session: SessionRunner

    func finishWithoutThrowing() async {
        _ = await session.stopAndClear()
        await backend.disconnect()
    }
}

private extension ConnectionSpec {
    var helperPath: String {
        switch self {
        case .usb(let helper), .wifi(let helper, _), .remotePairing(let helper, _, _):
            return helper
        }
    }
}
