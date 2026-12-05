import SwiftUI
import UniformTypeIdentifiers
import LocationContracts
import AppModel

struct GPXImportView: View {
    let model: LocationLabModel

    enum ReturnDestinationChoice: String, CaseIterable, Identifiable {
        case startDot = "True GPS"
        case gpxStart = "GPX Start"
        var id: String { rawValue }
    }

    @State private var importerPresented = false
    @State private var maximumSpeedText = "58"
    @State private var playbackRate: Double = 1.0
    @State private var reader = LocalGPXReader()
    @State private var library = GPXLibraryStore()
    @State private var currentLocationService = CurrentLocationService()
    @State private var fileMessage: String?
    @State private var lastLoadedData: Data?
    @State private var lastLoadedName: String?
    @State private var pendingDeleteItem: SavedGPXRoute?

    private var showsSampleButton: Bool {
        ProcessInfo.processInfo.arguments.contains("-uitest-preview")
    }

    @State private var driveToStart = false
    @State private var driveBack = false
    @State private var returnDestination: ReturnDestinationChoice = .gpxStart
    @State private var resolvedBlueDot: Coordinate?
    @State private var blueDotTask: Task<Coordinate?, Never>?

    private var gpxStartCoordinate: Coordinate? {
        model.state.compiledGPXTimeline?.legs.first?.knots.first?.coordinate
            ?? model.state.gpxDocument?.tracks.first?.segments.first?.points.first?.coordinate
    }

    private var blueDotDiffersFromGPXStart: Bool {
        guard let dot = resolvedBlueDot, let gpxStart = gpxStartCoordinate else { return false }
        return dot.distance(to: gpxStart) > 25
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                compactActionChip(
                    title: "Import",
                    systemImage: "doc.badge.plus",
                    tint: .orange,
                    filled: true,
                    isDisabled: !model.state.canRequestNewSession,
                    identifier: "import-gpx"
                ) {
                    importerPresented = true
                }

                if showsSampleButton {
                    compactActionChip(
                        title: "Sample",
                        systemImage: "waveform.path",
                        tint: .primary,
                        filled: false,
                        isDisabled: !model.state.canRequestNewSession,
                        identifier: "load-synthetic-gpx"
                    ) {
                        let data = PreviewComposition.syntheticGPXData
                        lastLoadedData = data
                        lastLoadedName = "Sample GPX"
                        Task { await importAndCompileRecordedTiming(data) }
                    }
                }

                if let document = model.state.gpxDocument,
                   let data = lastLoadedData,
                   let name = lastLoadedName ?? document.tracks.first?.name,
                   !library.items.contains(where: { $0.name.caseInsensitiveCompare(name) == .orderedSame }) {
                    Button {
                        library.save(name: name, data: data, trackCount: document.tracks.count)
                    } label: {
                        Image(systemName: "bookmark.badge.plus")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.orange)
                            .frame(width: 36, height: 36)
                            .background(Color.orange.opacity(0.14), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Save to Library")
                    .accessibilityIdentifier("save-gpx-library")
                }
            }

            if !library.items.isEmpty {
                libraryStrip
            }

            if model.state.isImportingGPX {
                ProgressView("Importing…")
                    .font(.caption)
            }
            if let fileMessage {
                Text(fileMessage)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if let document = model.state.gpxDocument {
                if document.tracks.count > 1 {
                    trackCompactRow(document: document)
                }
                timingCompactRow

                if let timeline = model.state.compiledGPXTimeline {
                    replayCompactSection(timeline: timeline)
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
                        let routeName = url.deletingPathExtension().lastPathComponent
                        fileMessage = nil
                        lastLoadedData = data
                        lastLoadedName = routeName
                        await importAndCompileRecordedTiming(data)
                        if let doc = model.state.gpxDocument {
                            library.save(name: routeName, data: data, trackCount: doc.tracks.count)
                        }
                    } catch LocalGPXReaderError.cancelled {
                        fileMessage = nil
                    } catch {
                        fileMessage = "Could not read file."
                    }
                }
            case .failure:
                fileMessage = nil
            }
        }
        .onAppear {
            library.reload()
        }
        .confirmationDialog(
            "Delete saved route?",
            isPresented: Binding(
                get: { pendingDeleteItem != nil },
                set: { if !$0 { pendingDeleteItem = nil } }
            ),
            titleVisibility: .visible
        ) {
            if let item = pendingDeleteItem {
                Button("Delete \(item.name)", role: .destructive) {
                    library.delete(item)
                    pendingDeleteItem = nil
                }
            }
            Button("Cancel", role: .cancel) {
                pendingDeleteItem = nil
            }
        }
        .onChange(of: driveToStart) { _, enabled in
            if enabled {
                returnDestination = .startDot
                fileMessage = nil
                _ = startBlueDotLookupIfNeeded(forceRefresh: true)
            }
        }
        .onChange(of: driveBack) { _, enabled in
            if enabled && returnDestination == .startDot {
                _ = startBlueDotLookupIfNeeded(forceRefresh: false)
            }
        }
    }

    private func importAndCompileRecordedTiming(_ data: Data) async {
        await model.importGPX(data)
        await compileRecordedTimingIfAvailable()
    }

    private func compileRecordedTimingIfAvailable() async {
        guard model.state.selectedGPXTrackIndex != nil,
              !model.state.canUseGeneratedTiming else {
            return
        }
        await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary)
    }

    private func compactActionChip(
        title: String,
        systemImage: String,
        tint: Color,
        filled: Bool,
        isSelected: Bool = false,
        isDisabled: Bool,
        identifier: String,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            HStack(spacing: 5) {
                Image(systemName: systemImage)
                    .font(.caption.weight(.semibold))
                Text(title)
                    .font(.caption.weight(.semibold))
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .foregroundStyle(isDisabled ? Color.secondary : (filled ? Color.white : Color.primary))
            .frame(maxWidth: .infinity)
            .frame(height: 36)
            .padding(.horizontal, 8)
            .background(
                isDisabled ? Color(.tertiarySystemFill) : (filled ? tint : Color(.tertiarySystemFill)),
                in: RoundedRectangle(cornerRadius: 10, style: .continuous)
            )
        }
        .buttonStyle(.plain)
        .disabled(isDisabled)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .accessibilityIdentifier(identifier)
    }

    private var libraryStrip: some View {
        let onSelect: @MainActor @Sendable (SavedGPXRoute) -> Void = { item in
            guard let data = library.loadData(for: item) else { return }
            lastLoadedData = data
            lastLoadedName = item.name
            fileMessage = nil
            Task { await importAndCompileRecordedTiming(data) }
        }
        let onDelete: @MainActor @Sendable (SavedGPXRoute) -> Void = { item in
            pendingDeleteItem = item
        }

        return ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 5) {
                ForEach(library.items) { @Sendable item in
                    GPXLibraryPill(item: item, onSelect: onSelect, onDelete: onDelete)
                }
            }
        }
        .accessibilityIdentifier("gpx-library")
    }

    private func trackCompactRow(document: GPXDocument) -> some View {
        let selectedIndex = model.state.selectedGPXTrackIndex ?? 0
        let track = document.tracks.indices.contains(selectedIndex) ? document.tracks[selectedIndex] : nil
        let model = model
        let trackOptions = document.tracks.enumerated().map { index, track in
            GPXTrackOption(
                id: index,
                title: track.name ?? "Track \(index + 1)",
                onSelect: {
                    model.selectTrack(index: index)
                    Task { @MainActor in
                        guard model.state.selectedGPXTrackIndex != nil,
                              !model.state.canUseGeneratedTiming else {
                            return
                        }
                        await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary)
                    }
                }
            )
        }

        return HStack(spacing: 6) {
            Menu {
                ForEach(trackOptions) { @Sendable option in
                    GPXTrackMenuButton(option: option)
                }
            } label: {
                HStack(spacing: 4) {
                    Image(systemName: "point.topleft.down.curvedto.point.bottomright.up")
                        .font(.caption2)
                        .foregroundStyle(.orange)
                    Text(track?.name ?? "Track \(selectedIndex + 1)")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                    Image(systemName: "chevron.up.chevron.down")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                }
            }
            .accessibilityIdentifier("track-picker")

            Spacer(minLength: 4)
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 5)
        .background(Color(.tertiarySystemFill).opacity(0.6), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
    }

    private var timingCompactRow: some View {
        HStack(spacing: 5) {
            compactActionChip(
                title: "Recorded",
                systemImage: "clock",
                tint: .orange,
                filled: isRecordedTimingActive,
                isSelected: isRecordedTimingActive,
                isDisabled: model.state.selectedGPXTrackIndex == nil || model.state.isCompilingGPX,
                identifier: "compile-recorded-gpx"
            ) {
                Task { await model.compileGPX(mode: .recorded, gapPolicy: .pauseAtBoundary) }
            }

            compactActionChip(
                title: "Dynamic",
                systemImage: "gauge.with.dots.needle.67percent",
                tint: .orange,
                filled: isDynamicTimingActive,
                isSelected: isDynamicTimingActive,
                isDisabled: model.state.selectedGPXTrackIndex == nil || model.state.isCompilingGPX || Double(maximumSpeedText) == nil,
                identifier: "compile-generated-gpx"
            ) {
                guard let speedKmh = Double(maximumSpeedText) else { return }
                let mode = GPXTimingMode.dynamicSpeed(maximumMetersPerSecond: speedKmh / 3.6)
                Task { await model.compileGPX(mode: mode, gapPolicy: .pauseAtBoundary) }
            }

            HStack(spacing: 3) {
                TextField("58", text: $maximumSpeedText)
                    .keyboardType(.numbersAndPunctuation)
                    .font(.caption.monospacedDigit())
                    .multilineTextAlignment(.trailing)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .frame(width: 42)
                    .accessibilityIdentifier("generated-speed-input")
                Text("km/h")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }
            .padding(.horizontal, 7)
            .frame(height: 36)
            .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        }
    }

    private var isRecordedTimingActive: Bool {
        model.state.compiledGPXTimeline?.source == .recordedGPX
    }

    private var isDynamicTimingActive: Bool {
        model.state.compiledGPXTimeline?.source == .generatedGPX
    }

    private func replayCompactSection(timeline: Timeline) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            LabSpeedControl(
                rate: $playbackRate,
                baseDurationSeconds: timeline.durationSeconds,
                tint: .orange,
                identifierPrefix: "gpx"
            )

            HStack(spacing: 5) {
                togglePill(
                    title: "To Start",
                    systemImage: "car.fill",
                    isOn: $driveToStart,
                    identifier: "gpx-drive-to-start"
                )

                togglePill(
                    title: "Return",
                    systemImage: "arrow.uturn.backward",
                    isOn: $driveBack,
                    identifier: "gpx-drive-back"
                )

                if driveBack {
                    Button {
                        returnDestination = returnDestination == .startDot ? .gpxStart : .startDot
                        if returnDestination == .startDot {
                            _ = startBlueDotLookupIfNeeded(forceRefresh: false)
                        }
                    } label: {
                        Text(returnDestination.rawValue)
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(.orange)
                            .lineLimit(1)
                            .padding(.horizontal, 8)
                            .frame(height: 30)
                            .background(Color.orange.opacity(0.14), in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("gpx-return-target")
                }
            }

            LabPrimaryActionButton(
                title: "Start Replay",
                systemImage: "play.fill",
                tint: .orange,
                isLoading: model.state.isStarting,
                isDisabled: !model.state.canRequestNewSession,
                identifier: "start-replay"
            ) {
                LabDesign.dismissKeyboard()
                startGPXReplay()
            }
        }
    }

    private func togglePill(
        title: String,
        systemImage: String,
        isOn: Binding<Bool>,
        identifier: String
    ) -> some View {
        Button {
            withAnimation(LabDesign.snappySpring) {
                isOn.wrappedValue.toggle()
            }
        } label: {
            HStack(spacing: 4) {
                Image(systemName: systemImage)
                    .font(.caption2.weight(.semibold))
                Text(title)
                    .font(.caption2.weight(.semibold))
                    .lineLimit(1)
            }
            .foregroundStyle(isOn.wrappedValue ? .white : .primary)
            .frame(maxWidth: .infinity)
            .frame(height: 30)
            .padding(.horizontal, 8)
            .background(
                isOn.wrappedValue ? Color.orange : Color(.tertiarySystemFill),
                in: Capsule()
            )
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isOn.wrappedValue ? .isSelected : [])
        .accessibilityIdentifier(identifier)
    }

    @discardableResult
    private func startBlueDotLookupIfNeeded(forceRefresh: Bool) -> Task<Coordinate?, Never> {
        if let existing = blueDotTask {
            return existing
        }
        if !forceRefresh, let cached = resolvedBlueDot {
            return Task { cached }
        }
        let allowSimulated = model.state.session.phase.allowsSimulatedCurrentLocation
        let fallback = model.state.session.planned?.coordinate ?? model.state.holdCoordinate
        let task = Task<Coordinate?, Never> {
            let resolved: Coordinate?
            if let current = try? await currentLocationService.coordinate(allowSimulated: allowSimulated) {
                resolved = current
                if !allowSimulated {
                    model.recordOriginalTrueCoordinate(current)
                }
            } else {
                resolved = fallback
            }
            if let resolved {
                resolvedBlueDot = resolved
            }
            blueDotTask = nil
            return resolved
        }
        blueDotTask = task
        return task
    }

    private func startGPXReplay() {
        Task {
            fileMessage = nil
            let needsBlueDot = driveToStart || (driveBack && returnDestination == .startDot)
            var blueDot = resolvedBlueDot
            if needsBlueDot && blueDot == nil {
                blueDot = await startBlueDotLookupIfNeeded(forceRefresh: false).value
            }
            if driveToStart && blueDot == nil {
                fileMessage = "Could not get your current GPS location for To Start."
                return
            }
            if driveBack && returnDestination == .startDot && blueDot == nil {
                fileMessage = "Could not get your current GPS location for Return."
                return
            }

            let origin: Coordinate? = driveToStart ? blueDot : nil
            let target: LocationLabModel.GPXReturnTarget
            if !driveBack {
                target = .none
            } else if returnDestination == .startDot, let blueDot {
                target = .coordinate(blueDot)
            } else {
                target = .gpxStart
            }

            await model.startGPX(
                playbackRate: playbackRate,
                driveToStartFrom: origin,
                returnTarget: target
            )
        }
    }
}

private struct GPXLibraryPill: View {
    let item: SavedGPXRoute
    let onSelect: @MainActor @Sendable (SavedGPXRoute) -> Void
    let onDelete: @MainActor @Sendable (SavedGPXRoute) -> Void

    nonisolated init(
        item: SavedGPXRoute,
        onSelect: @escaping @MainActor @Sendable (SavedGPXRoute) -> Void,
        onDelete: @escaping @MainActor @Sendable (SavedGPXRoute) -> Void
    ) {
        self.item = item
        self.onSelect = onSelect
        self.onDelete = onDelete
    }

    var body: some View {
        HStack(spacing: 4) {
            Button {
                onSelect(item)
            } label: {
                Label(item.name, systemImage: "bookmark.fill")
                    .font(.caption2.weight(.medium))
                    .foregroundStyle(.primary)
                    .lineLimit(1)
            }
            .buttonStyle(.plain)

            Button {
                onDelete(item)
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 9, weight: .bold))
                    .foregroundStyle(.secondary)
                    .padding(2)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Delete \(item.name)")
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 4)
        .background(Color(.tertiarySystemFill), in: Capsule())
    }
}

private struct GPXTrackOption: Identifiable, Sendable {
    let id: Int
    let title: String
    let onSelect: @MainActor @Sendable () -> Void
}

private struct GPXTrackMenuButton: View {
    let option: GPXTrackOption

    nonisolated init(option: GPXTrackOption) {
        self.option = option
    }

    var body: some View {
        Button(option.title, action: option.onSelect)
    }
}
