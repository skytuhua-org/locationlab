import Foundation
import LocationContracts

struct GPXValidationResult: Sendable {
    let tracks: [GPXTrack]
    let diagnostics: [ImportDiagnostic]
}

/// Deterministic validation shared by import and compilation. Diagnostics follow
/// document order and use zero-based track, segment, and point indices.
enum GPXValidation {
    static func validateImportedTracks(
        _ tracks: [GPXTrack],
        maximumDiagnosticCount: Int
    ) throws -> GPXValidationResult {
        var diagnostics: [ImportDiagnostic] = []
        var sanitizedTracks: [GPXTrack] = []
        sanitizedTracks.reserveCapacity(tracks.count)

        let order: [ImportDiagnostic.Code] = [
            .segmentGap, .emptySegment, .missingTimestamp, .invalidElevation,
            .nonMonotonicTimestamp, .equalTimeConflict, .sparseSamples, .extremeJump
        ]
        var firstByCode: [ImportDiagnostic.Code: ImportDiagnostic] = [:]
        func append(_ diagnostic: ImportDiagnostic) throws {
            // Traversal is in ascending point order, with boundary diagnostics first.
            if firstByCode[diagnostic.code] == nil {
                firstByCode[diagnostic.code] = diagnostic
            }
        }
        func flushSegment() throws {
            for code in order {
                guard let diagnostic = firstByCode[code] else { continue }
                guard diagnostics.count < maximumDiagnosticCount else {
                    throw ReplayError.resourceLimit
                }
                diagnostics.append(diagnostic)
            }
            firstByCode.removeAll(keepingCapacity: true)
        }

        for (trackIndex, track) in tracks.enumerated() {
            if Task.isCancelled { throw ReplayError.cancelled }
            var sanitizedSegments: [GPXSegment] = []
            sanitizedSegments.reserveCapacity(track.segments.count)
            var previousBoundaryPoint: GPXPoint?

            for (segmentIndex, segment) in track.segments.enumerated() {
                if segmentIndex > 0 {
                    try append(ImportDiagnostic(
                        code: .segmentGap,
                        trackIndex: trackIndex,
                        segmentIndex: segmentIndex
                    ))
                    if let previousTimestamp = previousBoundaryPoint?.timestamp,
                       let currentTimestamp = segment.points.first?.timestamp {
                        let gap = currentTimestamp.timeIntervalSince(previousTimestamp)
                        if gap.isFinite, gap < 0 {
                            try append(ImportDiagnostic(
                                code: .nonMonotonicTimestamp,
                                trackIndex: trackIndex,
                                segmentIndex: segmentIndex,
                                pointIndex: 0
                            ))
                        }
                    }
                }

                if segment.points.isEmpty {
                    try append(ImportDiagnostic(
                        code: .emptySegment,
                        trackIndex: trackIndex,
                        segmentIndex: segmentIndex
                    ))
                }

                var sanitizedPoints: [GPXPoint] = []
                sanitizedPoints.reserveCapacity(segment.points.count)
                var previousPoint: GPXPoint?
                for (pointIndex, point) in segment.points.enumerated() {
                    if Task.isCancelled { throw ReplayError.cancelled }
                    if point.timestamp == nil {
                        try append(ImportDiagnostic(
                            code: .missingTimestamp,
                            trackIndex: trackIndex,
                            segmentIndex: segmentIndex,
                            pointIndex: pointIndex
                        ))
                    }
                    if let elevation = point.elevationMeters, !elevation.isFinite {
                        try append(ImportDiagnostic(
                            code: .invalidElevation,
                            trackIndex: trackIndex,
                            segmentIndex: segmentIndex,
                            pointIndex: pointIndex
                        ))
                    }

                    if let previousPoint,
                       let previousTimestamp = previousPoint.timestamp,
                       let currentTimestamp = point.timestamp {
                        let elapsed = currentTimestamp.timeIntervalSince(previousTimestamp)
                        let distance = previousPoint.coordinate.distance(to: point.coordinate)
                        let moved = previousPoint.coordinate != point.coordinate
                        if elapsed.isFinite, distance.isFinite {
                            if elapsed < 0 {
                                try append(ImportDiagnostic(
                                    code: .nonMonotonicTimestamp,
                                    trackIndex: trackIndex,
                                    segmentIndex: segmentIndex,
                                    pointIndex: pointIndex
                                ))
                            } else if elapsed == 0, moved {
                                try append(ImportDiagnostic(
                                    code: .equalTimeConflict,
                                    trackIndex: trackIndex,
                                    segmentIndex: segmentIndex,
                                    pointIndex: pointIndex
                                ))
                            } else if elapsed > 0, moved {
                                if elapsed > 30 {
                                    try append(ImportDiagnostic(
                                        code: .sparseSamples,
                                        trackIndex: trackIndex,
                                        segmentIndex: segmentIndex,
                                        pointIndex: pointIndex
                                    ))
                                }
                                if distance / elapsed > 100 {
                                    try append(ImportDiagnostic(
                                        code: .extremeJump,
                                        trackIndex: trackIndex,
                                        segmentIndex: segmentIndex,
                                        pointIndex: pointIndex
                                    ))
                                }
                            }
                        }
                    }

                    sanitizedPoints.append(GPXPoint(
                        coordinate: point.coordinate,
                        timestamp: point.timestamp,
                        elevationMeters: point.elevationMeters?.isFinite == true ? point.elevationMeters : nil
                    ))
                    previousPoint = point
                }

                try flushSegment()
                sanitizedSegments.append(GPXSegment(points: sanitizedPoints))
                if let last = segment.points.last {
                    previousBoundaryPoint = last
                }
            }

            sanitizedTracks.append(GPXTrack(
                name: track.name,
                kind: track.kind,
                segments: sanitizedSegments
            ))
        }

        return GPXValidationResult(tracks: sanitizedTracks, diagnostics: diagnostics)
    }
}
