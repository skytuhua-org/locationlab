import SwiftUI
import UniformTypeIdentifiers
import LocationContracts
import AppModel

struct GPXImportView: View {
    let model: LocationLabModel
    let mapPreviewSimplified: Bool

    @State private var importerPresented = false
    @State private var maximumSpeedText = "16"
    @State private var playbackRateText = "1"
    @State private var reader = LocalGPXReader()
    @State private var fileMessage: String?
    @State private var showDiagnostics = false

    private let ratePresets = ["0.5", "1", "2", "4"]

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Label("GPX Replay", systemImage: "point.topleft.down.curvedto.point.bottomright.up")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                Text("Local only")
                    .font(.caption2.weight(.medium))
                    .foregroundStyle(.secondary)
            }

            HStack(spacing: 8) {
                Button {
                    importerPresented = true
                } label: {
                    Label("Import GPX", systemImage: "doc.badge.plus")
                        .font(.subheadline.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 6)
                }
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.roundedRectangle(radius: LabDesign.controlCornerRadius))
                .tint(.orange)
                .disabled(!model.state.canRequestNewSession)
                .accessibilityIdentifier("import-gpx")

                Button {
                    Task { await model.importGPX(PreviewComposition.syntheticGPXData) }
                } label: {
                    Label("Synthetic GPX", systemImage: "waveform.path")
                        .font(.subheadline.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 6)
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.roundedRectangle(radius: LabDesign.controlCornerRadius))
                .disabled(!model.state.canRequestNewSession)
                .accessibilityIdentifier("load-synthetic-gpx")
            }

            if model.state.isImportingGPX {
                ProgressView("Reading GPX locally")
                    .font(.caption)
            }
            if let fileMessage {
                Text(fileMessage)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            if mapPreviewSimplified {
                Text("Large track map preview is simplified; replay compilation still uses the complete local data.")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }

            if let document = model.state.gpxDocument {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Track")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)

                    ForEach(document.tracks.indices, id: \.self) { index in
                        let track = document.tracks[index]
                        let isSelected = model.state.selectedGPXTrackIndex == index
                        Button {
                            model.selectTrack(index: index)
                        } label: {
                            HStack(spacing: 10) {
                                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                                    .foregroundStyle(isSelected ? .orange : .secondary)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(track.name ?? "Track \(index + 1)")
                                        .font(.subheadline.weight(.medium))
                                        .foregroundStyle(.primary)
                                    Text("\(track.segments.count) seg · \(track.segments.reduce(0) { $0 + $1.points.count }) pts")
                                        .font(.caption2.monospacedDigit())
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                            }
                            .padding(.horizontal, 10)
                            .padding(.vertical, 8)
                            .background(
                                isSelected ? Color.orange.opacity(0.14) : Color(.tertiarySystemFill),
                                in: RoundedRectangle(cornerRadius: 10, style: .continuous)
                            )
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier(index == 0 ? "track-picker" : "track-picker-\(index)")
                    }

                    if !document.waypoints.isEmpty {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 6) {
                                ForEach(document.waypoints.indices, id: \.self) { index in
                                    Button {
                                        model.selectWaypoint(index: index)
                                    } label: {
                                        Label("Waypoint \(index + 1) → Hold", systemImage: "mappin")
                                            .font(.caption.weight(.medium))
                                    }
                                    .buttonStyle(.bordered)
                                    .controlSize(.small)
                                }
                            }
                        }
                    }

                    if !document.diagnostics.isEmpty {
                        DisclosureGroup("Diagnostics (\(document.diagnostics.count))", isExpanded: $showDiagnostics) {
                            VStack(alignment: .leading, spacing: 4) {
                                ForEach(Array(document.diagnostics.enumerated()), id: \.offset) { _, diagnostic in
                                    Text(diagnosticText(diagnostic))
                                        .font(.caption2)
                                        .foregroundStyle(.secondary)
                                }
                            }
                            .padding(.top, 4)
                        }
                        .font(.caption.weight(.medium))
                    }
                }

                VStack(alignment: .leading, spacing: 8) {
                    Text("Replay Timing")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)

                    Button {
                        Task { await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary) }
                    } label: {
                        Label("Compile Recorded Timing", systemImage: "clock.arrow.circlepath")
                            .font(.subheadline.weight(.semibold))
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 6)
                    }
                    .buttonStyle(.bordered)
                    .buttonBorderShape(.roundedRectangle(radius: LabDesign.controlCornerRadius))
                    .disabled(model.state.selectedGPXTrackIndex == nil || model.state.isCompilingGPX)
                    .accessibilityIdentifier("compile-recorded-gpx")

                    HStack(spacing: 8) {
                        LabLabeledField(
                            tag: "m/s",
                            placeholder: "Max speed",
                            text: $maximumSpeedText,
                            identifier: "generated-speed-input"
                        )
                        Button("Compile Dynamic") {
                            guard let speed = Double(maximumSpeedText) else { return }
                            Task { await model.compileGPX(mode: .dynamicSpeed(maximumMetersPerSecond: speed), gapPolicy: .pauseAtBoundary) }
                        }
                        .font(.subheadline.weight(.semibold))
                        .buttonStyle(.bordered)
                        .buttonBorderShape(.roundedRectangle(radius: LabDesign.controlCornerRadius))
                        .disabled(model.state.selectedGPXTrackIndex == nil || model.state.isCompilingGPX || Double(maximumSpeedText) == nil)
                        .accessibilityIdentifier("compile-generated-gpx")
                    }

                    Text("Synthetic dynamic timing only: slower on curved or turning sections, up to the entered maximum on straight sections, with brief stops at selected sharp turns to simulate red lights. No provider or road classification is used.")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("dynamic-speed-explanation")
                }

                if let timeline = model.state.compiledGPXTimeline {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack(spacing: 8) {
                            LabMetricTile(
                                label: timeline.source == .recordedGPX ? "Recorded" : "Generated",
                                value: formatDuration(timeline.durationSeconds)
                            )
                            LabMetricTile(label: "Segments", value: "\(timeline.legs.count) leg(s)")
                        }

                        HStack(spacing: 6) {
                            ForEach(ratePresets, id: \.self) { preset in
                                Button("\(preset)x") {
                                    playbackRateText = preset
                                }
                                .font(.caption.weight(.semibold).monospacedDigit())
                                .buttonStyle(.bordered)
                                .tint(playbackRateText == preset ? .orange : .secondary)
                                .controlSize(.small)
                            }
                            Spacer(minLength: 4)
                            LabLabeledField(
                                tag: "RATE",
                                placeholder: "1",
                                text: $playbackRateText,
                                identifier: "playback-rate-input"
                            )
                            .frame(width: 96)
                        }

                        LabPrimaryActionButton(
                            title: "Start Replay",
                            systemImage: "play.fill",
                            tint: .orange,
                            isLoading: model.state.isStarting,
                            isDisabled: !model.state.canRequestNewSession || Double(playbackRateText) == nil,
                            identifier: "start-replay"
                        ) {
                            guard let rate = Double(playbackRateText) else { return }
                            Task { await model.startGPX(playbackRate: rate) }
                        }
                    }
                    .padding(12)
                    .background(Color(.secondarySystemBackground).opacity(0.7), in: RoundedRectangle(cornerRadius: LabDesign.cardCornerRadius, style: .continuous))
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
        return "\(totalSeconds / 60)m \(totalSeconds % 60)s"
    }
}
