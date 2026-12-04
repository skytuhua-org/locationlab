import Foundation
import Observation
import LocationContracts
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
    public private(set) var updatedTimeline: Timeline?
    public private(set) var updatedRevision: UInt64?
    public private(set) var lastAcceptedMonotonicNanoseconds: UInt64?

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

    public func start(route: RoutePlan, request: RouteRequest, sessionGeneration: UInt64, timeline: Timeline? = nil, revision: UInt64? = nil) {
        guard configuration.intervalSeconds.isFinite, configuration.intervalSeconds >= 60, configuration.intervalSeconds <= 86_400,
              configuration.leadSeconds.isFinite, configuration.leadSeconds > 0,
              route.policy.simulationAuthorized else { return }
        let previousWorker = worker
        cancelWorker()
        generation &+= 1
        activeSessionGeneration = sessionGeneration
        activeRequest = request
        activeRoute = route
        updatedRoutePlan = route
        updatedTimeline = timeline
        updatedRevision = revision
        lastAcceptedMonotonicNanoseconds = nil
        status = .scheduled
        let operation = generation
        worker = Task { [weak self] in
            await previousWorker?.value
            guard !Task.isCancelled else { return }
            await self?.run(operation: operation)
        }
    }

    public func pause() {
        cancelWorker()
    }

    public func resume() {
        guard let route = activeRoute, let request = activeRequest else { return }
        start(route: updatedRoutePlan ?? route, request: request, sessionGeneration: activeSessionGeneration, timeline: updatedTimeline, revision: updatedRevision)
    }

    public func stop() {
        cancelWorker()
        generation &+= 1
        activeSessionGeneration = 0
        activeRequest = nil
        activeRoute = nil
        updatedRoutePlan = nil
        updatedTimeline = nil
        updatedRevision = nil
        lastAcceptedMonotonicNanoseconds = nil
        status = .inactive
    }

    private func cancelWorker() {
        worker?.cancel()
    }

    private func run(operation: UInt64) async {
        guard configuration.intervalSeconds.isFinite, configuration.intervalSeconds > 0 else { return }
        let interval = UInt64(configuration.intervalSeconds * 1_000_000_000)
        let initial = await clock.nowNanoseconds().addingReportingOverflow(interval)
        guard !initial.overflow else { status = .stale; return }
        var deadline = initial.partialValue

        while !Task.isCancelled, operation == generation {
            do {
                try await clock.sleep(untilNanoseconds: deadline)
                guard !Task.isCancelled, operation == generation else { return }
                guard let request = activeRequest, let currentRoute = updatedRoutePlan ?? activeRoute else { return }
                let snapshot = await session.snapshot()
                guard !Task.isCancelled, operation == generation else { return }
                guard snapshot.phase == .running, snapshot.generation == activeSessionGeneration else {
                    status = .stale
                    return
                }

                do {
                    let newRoute = try await routing.route(request)
                    guard operation == generation, !Task.isCancelled else { return }
                    guard newRoute.policy.simulationAuthorized else { throw ContractError.notAuthorized }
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
                let elapsedSinceDeadline = now >= deadline ? now - deadline : 0
                let intervalsToAdvance = elapsedSinceDeadline / interval + 1
                let advancement = intervalsToAdvance.multipliedReportingOverflow(by: interval)
                guard !advancement.overflow else { status = .stale; return }
                let next = deadline.addingReportingOverflow(advancement.partialValue)
                guard !next.overflow else { status = .stale; return }
                deadline = next.partialValue
            } catch {
                return
            }
        }
    }

    private func applyRefresh(route: RoutePlan, operation: UInt64) async throws {
        let firstAnchor = try await session.drivingSpliceAnchor(leadSeconds: configuration.leadSeconds)
        do {
            try await compileAndSubmit(route: route, anchor: firstAnchor, operation: operation)
        } catch ContractError.staleProposal {
            guard operation == generation, !Task.isCancelled else { throw ContractError.cancelled }
            let retryAnchor = try await session.drivingSpliceAnchor(leadSeconds: configuration.leadSeconds)
            try await compileAndSubmit(route: route, anchor: retryAnchor, operation: operation)
        }
    }

    private func compileAndSubmit(route: RoutePlan, anchor: DrivingSpliceAnchor, operation: UInt64) async throws {
        let compiler = driving
        let profile = try VehicleProfile()
        let task = Task.detached(priority: .userInitiated) {
            try compiler.compileRemaining(route: route, profile: profile, anchor: anchor.frame)
        }
        let suffix = try await withTaskCancellationHandler {
            try await task.value
        } onCancel: {
            task.cancel()
        }
        guard operation == generation, !Task.isCancelled else { throw ContractError.cancelled }
        let nextRevision = anchor.revision.addingReportingOverflow(1)
        guard !nextRevision.overflow else { throw ContractError.invalidTimeline }
        var candidate: Timeline?
        if let timeline = updatedTimeline {
            guard updatedRevision == anchor.revision, timeline.legs.count == 1 else { throw ContractError.staleProposal }
            let leg = try PresentationTimelineSplicer.splice(oldLeg: timeline.legs[0], anchorFrame: anchor.frame, suffix: suffix)
            candidate = try Timeline(source: .generatedDriving, legs: [leg])
        }
        try await session.replaceDrivingRemainder(anchor: anchor, suffix: suffix)
        // Once the runtime commits, cancellation must not hide that committed revision.
        guard activeRequest != nil, activeSessionGeneration == anchor.generation else { return }
        updatedRoutePlan = route
        updatedTimeline = candidate
        updatedRevision = nextRevision.partialValue
        lastAcceptedMonotonicNanoseconds = await clock.nowNanoseconds()
        if operation == generation, !Task.isCancelled {
            status = .refreshed(retrievedAt: route.retrievedAt)
        }
    }
}
