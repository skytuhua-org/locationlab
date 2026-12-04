import LocationContracts

/// Pure state-entry helpers used by SessionRunner; asynchronous reconciliation stays in the actor.
enum SessionTransition {
    static func canBeginSession(from phase: SessionPhase) -> Bool {
        phase == .idle || phase == .stopped
    }

    static func canPause(from phase: SessionPhase) -> Bool {
        phase == .running
    }

    static func canResume(from phase: SessionPhase) -> Bool {
        phase == .paused
    }

    static func canConfirmNextLeg(from phase: SessionPhase) -> Bool {
        phase == .awaitingBoundaryConfirmation
    }

    static func acceptsDrivingSplice(from phase: SessionPhase) -> Bool {
        phase == .running
    }

    static func endpointPhase(hasAnotherLeg: Bool) -> SessionPhase {
        hasAnotherLeg ? .awaitingBoundaryConfirmation : .holding
    }
}
