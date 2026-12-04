import Foundation
import Observation
import LocationContracts


public struct SystemMonotonicClock: MonotonicClock {
    public init() {}

    public func nowNanoseconds() async -> UInt64 {
        UInt64(DispatchTime.now().uptimeNanoseconds)
    }

    public func sleep(untilNanoseconds deadline: UInt64) async throws {
        let now = DispatchTime.now().uptimeNanoseconds
        guard deadline > now else { return }
        try await Task.sleep(nanoseconds: deadline - now)
    }
}

public enum RouteRefreshStatus: Equatable, Sendable {
    case inactive
    case scheduled
    case refreshed(retrievedAt: Date)
    case stale
    case routeChanged
}

public struct RouteRefreshConfiguration: Equatable, Sendable {
    public let intervalSeconds: Double
    public let leadSeconds: Double

    public init(intervalSeconds: Double = 120, leadSeconds: Double = 3) {
        self.intervalSeconds = intervalSeconds
        self.leadSeconds = leadSeconds
    }
}

@MainActor
@Observable
public final class RouteRefreshCoordinator {
    public private(set) var status: RouteRefreshStatus = .inactive
    public private(set) var updatedRoutePlan: RoutePlan?

    @ObservationIgnored private let routing: any RoutingProvider
    @ObservationIgnored private let driving: any DrivingCompiling
    @ObservationIgnored private let session: any SessionControlling
    @ObservationIgnored private let clock: any MonotonicClock
    @ObservationIgnored private let configuration: RouteRefreshConfiguration
    @ObservationIgnored private var worker: Task<Void, Never>?
    @ObservationIgnored private var generation: UInt64 = 0
    @ObservationIgnored private var activeSessionGeneration: UInt64 = 0
    @ObservationIgnored private var activeRequest: RouteRequest?
    @ObservationIgnored private var activeRoute: RoutePlan?

    public init(
        routing: any RoutingProvider,
        driving: any DrivingCompiling,
        session: any SessionControlling,
        clock: any MonotonicClock,
        configuration: RouteRefreshConfiguration = RouteRefreshConfiguration()
    ) {
        self.routing = routing
        self.driving = driving
        self.session = session
        self.clock = clock
        self.configuration = configuration
    }

    public func start(route: RoutePlan, request: RouteRequest, sessionGeneration: UInt64) {
        guard configuration.intervalSeconds.isFinite, configuration.intervalSeconds >= 60,
              configuration.leadSeconds.isFinite, configuration.leadSeconds > 0,
              route.policy.simulationAuthorized else { return }
        cancelWorker()
        generation &+= 1
        activeSessionGeneration = sessionGeneration
        activeRequest = request
        activeRoute = route
        updatedRoutePlan = route
        status = .scheduled
        let operation = generation
        worker = Task { [weak self] in
            await self?.run(operation: operation)
        }
    }

    public func pause() {
        cancelWorker()
        if status != .inactive { status = .stale }
    }

    public func resume() {
        guard let route = activeRoute, let request = activeRequest else { return }
        start(route: updatedRoutePlan ?? route, request: request, sessionGeneration: activeSessionGeneration)
    }

    public func stop() {
        cancelWorker()
        generation &+= 1
        activeSessionGeneration = 0
        activeRequest = nil
        activeRoute = nil
        status = .inactive
    }

    private func cancelWorker() {
        worker?.cancel()
        worker = nil
    }

    private func run(operation: UInt64) async {
        guard configuration.intervalSeconds.isFinite, configuration.intervalSeconds > 0 else { return }
        let interval = UInt64(configuration.intervalSeconds * 1_000_000_000)
        var deadline = await clock.nowNanoseconds() &+ interval

        while !Task.isCancelled, operation == generation {
            do {
                try await clock.sleep(untilNanoseconds: deadline)
                guard !Task.isCancelled, operation == generation else { return }
                guard let request = activeRequest, let currentRoute = updatedRoutePlan ?? activeRoute else { return }
                let snapshot = await session.snapshot()
                guard snapshot.phase == .running, snapshot.generation == activeSessionGeneration else {
                    status = .stale
                    return
                }

                do {
                    let newRoute = try await routing.route(request)
                    guard operation == generation, !Task.isCancelled else { return }
                    guard newRoute.policy.simulationAuthorized else {
                        status = .stale
                        continue
                    }
                    guard newRoute.geometryVersion == currentRoute.geometryVersion, newRoute.vertices == currentRoute.vertices else {
                        status = .routeChanged
                        return
                    }
                    try await applyRefresh(route: newRoute, operation: operation)
                } catch {
                    guard operation == generation, !Task.isCancelled else { return }
                    status = .stale
                }

                let now = await clock.nowNanoseconds()
                deadline = deadline &+ interval
                while deadline <= now { deadline = deadline &+ interval }
            } catch {
                return
            }
        }
    }

    private func applyRefresh(route: RoutePlan, operation: UInt64) async throws {
        let firstAnchor = try await session.drivingSpliceAnchor(leadSeconds: configuration.leadSeconds)
        try await compileAndSubmit(route: route, anchor: firstAnchor, operation: operation)
        guard operation == generation, !Task.isCancelled else { return }
        updatedRoutePlan = route
        status = .refreshed(retrievedAt: route.retrievedAt)
    }

    private func compileAndSubmit(route: RoutePlan, anchor: DrivingSpliceAnchor, operation: UInt64) async throws {
        let compiler = driving
        let profile = try VehicleProfile()
        let suffix = try await Task.detached(priority: .userInitiated) {
            try compiler.compileRemaining(route: route, profile: profile, anchor: anchor.frame)
        }.value
        guard operation == generation, !Task.isCancelled else { throw ContractError.cancelled }
        do {
            try await session.replaceDrivingRemainder(anchor: anchor, suffix: suffix)
        } catch ContractError.staleProposal {
            guard operation == generation, !Task.isCancelled else { throw ContractError.cancelled }
            let retryAnchor = try await session.drivingSpliceAnchor(leadSeconds: configuration.leadSeconds)
            let retrySuffix = try await Task.detached(priority: .userInitiated) {
                try compiler.compileRemaining(route: route, profile: profile, anchor: retryAnchor.frame)
            }.value
            guard operation == generation, !Task.isCancelled else { throw ContractError.cancelled }
            try await session.replaceDrivingRemainder(anchor: retryAnchor, suffix: retrySuffix)
        }
    }
}
