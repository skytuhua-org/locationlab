import SwiftUI
import UniformTypeIdentifiers
import LocationContracts
import AppModel


private struct GPXTrackReviewMap: View {
    let track: GPXTrack
    let trackIdentity: String

    @State private var segments: [[Coordinate]] = []
    @State private var simplified = false

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if !segments.isEmpty {
                MapScreen(
                    selectedCoordinate: nil,
                    secondaryCoordinate: nil,
                    routeCoordinates: [],
                    gpxSegments: segments,
                    allowsSelection: false,
                    accessibilityID: "gpx-review-map"
                ) { _ in }
            }
            if simplified {
                Text("Large track map preview is simplified; replay compilation still uses the complete local data.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .task(id: trackIdentity) {
            segments = []
            simplified = false
            let worker = Task.detached(priority: .userInitiated) { () throws -> [[Coordinate]] in
                var loaded: [[Coordinate]] = []
                loaded.reserveCapacity(track.segments.count)
                for segment in track.segments {
                    try Task.checkCancellation()
                    var coordinates: [Coordinate] = []
                    coordinates.reserveCapacity(segment.points.count)
                    for point in segment.points {
                        try Task.checkCancellation()
                        coordinates.append(point.coordinate)
                    }
                    loaded.append(coordinates)
                }
                return loaded
            }
            let loaded: [[Coordinate]]
            do {
                loaded = try await withTaskCancellationHandler {
                    try await worker.value
                } onCancel: {
                    worker.cancel()
                }
            } catch {
                return
            }
            guard !Task.isCancelled else { return }
            segments = loaded
            simplified = loaded.count > MapDisplayLimits.maximumRenderedGPXSegments ||
                loaded.reduce(0) { $0 + $1.count } > MapDisplayLimits.maximumRenderedGPXPoints
        }
    }
}

struct GPXImportView: View {
    let model: LocationLabModel

    @State private var importerPresented = false
    @State private var constantSpeedText = "4"
    @State private var playbackRateText = "1"
    @State private var reader = LocalGPXReader()
    @State private var fileMessage: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Import stays local and memory-only in this preview. Files are never uploaded.")
                .font(.footnote)
                .foregroundStyle(.secondary)

            HStack {
                Button("Import GPX File") { importerPresented = true }
                    .buttonStyle(.borderedProminent)
                    .disabled(!model.state.canRequestNewSession)
                    .accessibilityIdentifier("import-gpx")
                Button("Load Synthetic GPX") {
                    Task { await model.importGPX(PreviewComposition.syntheticGPXData) }
                }
                .buttonStyle(.bordered)
                .disabled(!model.state.canRequestNewSession)
                .accessibilityIdentifier("load-synthetic-gpx")
            }

            if model.state.isImportingGPX {
                ProgressView("Reading GPX locally")
            }
            if let fileMessage {
                Text(fileMessage)
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }

            if let document = model.state.gpxDocument {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Imported tracks")
                        .font(.headline)
                    if document.tracks.count > 1 {
                        Text("Choose one track; segments are never concatenated automatically.")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                    ForEach(document.tracks.indices, id: \.self) { index in
                        let track = document.tracks[index]
                        Button {
                            model.selectTrack(index: index)
                        } label: {
                            HStack {
                                VStack(alignment: .leading) {
                                    Text(track.name ?? "Track \(index + 1)")
                                    Text("\(track.segments.count) segment(s), \(track.segments.reduce(0) { $0 + $1.points.count }) point(s)")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                                if model.state.selectedGPXTrackIndex == index {
                                    Image(systemName: "checkmark.circle.fill")
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .buttonStyle(.bordered)
                        .accessibilityIdentifier(index == 0 ? "track-picker" : "track-picker-\(index)")
                    }

                    if let selectedIndex = model.state.selectedGPXTrackIndex,
                       document.tracks.indices.contains(selectedIndex) {
                        GPXTrackReviewMap(
                            track: document.tracks[selectedIndex],
                            trackIdentity: "\(document.originalSHA256)-\(selectedIndex)"
                        )
                    }

                    if !document.waypoints.isEmpty {
                        Text("Waypoints are hold locations only.")
                            .font(.footnote)
                        ForEach(document.waypoints.indices, id: \.self) { index in
                            Button("Use waypoint \(index + 1) as Hold") {
                                model.selectWaypoint(index: index)
                            }
                            .buttonStyle(.borderless)
                        }
                    }

                    if !document.diagnostics.isEmpty {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("Diagnostics")
                                .font(.headline)
                            ForEach(Array(document.diagnostics.enumerated()), id: \.offset) { _, diagnostic in
                                Text(diagnosticText(diagnostic))
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                }

                VStack(alignment: .leading, spacing: 8) {
                    Text("Replay timing")
                        .font(.headline)
                    Button("Compile Recorded Timing") {
                        Task { await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary) }
                    }
                    .buttonStyle(.bordered)
                    .disabled(model.state.selectedGPXTrackIndex == nil || model.state.isCompilingGPX)
                    .accessibilityIdentifier("compile-recorded-gpx")

                    HStack {
                        TextField("Speed m/s", text: $constantSpeedText)
                            .keyboardType(.numbersAndPunctuation)
                            .textFieldStyle(.roundedBorder)
                            .accessibilityIdentifier("generated-speed-input")
                        Button("Compile Generated") {
                            guard let speed = Double(constantSpeedText) else { return }
                            Task { await model.compileGPX(mode: .constantSpeed(metersPerSecond: speed), gapPolicy: .pauseAtBoundary) }
                        }
                        .buttonStyle(.bordered)
                        .disabled(model.state.selectedGPXTrackIndex == nil || model.state.isCompilingGPX || Double(constantSpeedText) == nil)
                        .accessibilityIdentifier("compile-generated-gpx")
                    }
                }

                if let timeline = model.state.compiledGPXTimeline {
                    Text("Compiled \(timeline.source == .recordedGPX ? "recorded" : "generated") replay: \(formatDuration(timeline.durationSeconds)), \(timeline.legs.count) segment leg(s).")
                        .font(.footnote)
                    HStack {
                        TextField("Rate", text: $playbackRateText)
                            .keyboardType(.numbersAndPunctuation)
                            .textFieldStyle(.roundedBorder)
                            .accessibilityIdentifier("playback-rate-input")
                        Button("Start Replay") {
                            guard let rate = Double(playbackRateText) else { return }
                            Task { await model.startGPX(playbackRate: rate) }
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled(!model.state.canRequestNewSession || Double(playbackRateText) == nil)
                        .accessibilityIdentifier("start-replay")
                    }
                }
            }
        }
        .fileImporter(
            isPresented: $importerPresented,
            allowedContentTypes: [UTType(filenameExtension: "gpx") ?? .xml],
            allowsMultipleSelection: false
        ) { result in
            switch result {
            case .success(let urls):
                guard let url = urls.first else { return }
                Task {
                    do {
                        let data = try await reader.read(url: url)
                        fileMessage = nil
                        await model.importGPX(data)
                    } catch LocalGPXReaderError.cancelled {
                        fileMessage = nil
                    } catch {
                        fileMessage = "The selected file could not be read locally."
                    }
                }
            case .failure:
                fileMessage = nil
            }
        }
    }

    private func diagnosticText(_ diagnostic: ImportDiagnostic) -> String {
        let track = diagnostic.trackIndex + 1
        let segment = diagnostic.segmentIndex.map { $0 + 1 }
        switch diagnostic.code {
        case .missingTimestamp: return "Track \(track): missing timestamp; generated timing is available."
        case .nonMonotonicTimestamp: return "Track \(track): timestamps move backwards."
        case .equalTimeConflict: return "Track \(track): conflicting points share a timestamp."
        case .sparseSamples: return "Track \(track): sparse samples; interpolation is approximate."
        case .segmentGap: return "Track \(track), segment \(segment ?? 0): source gap requires explicit confirmation."
        case .emptySegment: return "Track \(track): empty segment."
        case .extremeJump: return "Track \(track): extreme jump requires review."
        case .invalidElevation: return "Track \(track): invalid elevation ignored."
        }
    }

    private func formatDuration(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds >= 0, seconds.rounded() < Double(Int.max) else { return "Unavailable" }
        let totalSeconds = Int(seconds.rounded())
        return "\(totalSeconds / 60) min \(totalSeconds % 60) s"
    }
}
