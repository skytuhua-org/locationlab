import Foundation
import LocationContracts

/// Starter only. Agent 01 owns implementation.
public struct GPXImporter: GPXImporting {
    public init() {}
    public func parse(_ data: Data) throws -> GPXDocument { throw ContractError.notImplemented }
}
public struct RecordedTrackCompiler: RecordedTrackCompiling {
    public init() {}
    public func compile(_ track: GPXTrack, gapPolicy: GapPolicy) throws -> Timeline { throw ContractError.notImplemented }
    public func compileConstantSpeed(_ track: GPXTrack, metersPerSecond: Double, gapPolicy: GapPolicy) throws -> Timeline { throw ContractError.notImplemented }
}
