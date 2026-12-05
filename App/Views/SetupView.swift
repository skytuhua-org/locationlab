import SwiftUI
import LocationContracts
import AppModel

enum DrivePinTarget: Equatable {
    case origin
    case destination
}

struct SetupView: View {
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @Namespace private var modePillNamespace

    let model: LocationLabModel

    @State private var holdLatitudeText = ""
    @State private var holdLongitudeText = ""

    @State private var originLatitudeText = ""
    @State private var originLongitudeText = ""
    @State private var destinationLatitudeText = ""
    @State private var destinationLongitudeText = ""
    @State private var activeDriveTarget: DrivePinTarget = .origin

    @State private var gpxSegments: [[Coordinate]] = []
    @State private var gpxSimplified = false

    @State private var mapStyleOption: LabMapStyleOption = .standard
    @State private var recenterToken = 0
    @State private var showDiagnosticsSheet = false
    @State private var isSheetCollapsed = false
    @State private var attemptedAutomaticRelayConnect = false

    private var isCompactHeight: Bool {
        verticalSizeClass == .compact
    }

    private var activeGPXTrackIdentity: String? {
        guard let document = model.state.gpxDocument,
              let index = model.state.selectedGPXTrackIndex,
              document.tracks.indices.contains(index) else { return nil }
        return "\(document.originalSHA256)-\(index)"
    }

    private var mapSelectedCoordinate: Coordinate? {
        switch model.state.mode {
        case .hold:
            return (try? CoordinateTextParser.parse(latitudeText: holdLatitudeText, longitudeText: holdLongitudeText))
                ?? model.state.holdCoordinate
        case .drive:
            return try? CoordinateTextParser.parse(latitudeText: originLatitudeText, longitudeText: originLongitudeText)
        case .gpx:
            return nil
        }
    }

    private var mapSecondaryCoordinate: Coordinate? {
        guard model.state.mode == .drive else { return nil }
        return try? CoordinateTextParser.parse(latitudeText: destinationLatitudeText, longitudeText: destinationLongitudeText)
    }

    private var mapRouteCoordinates: [Coordinate] {
        guard model.state.mode == .drive,
              let plan = model.state.routePlan,
              plan.policy.simulationAuthorized else { return [] }
        return plan.vertices
    }

    private var mapGPXSegments: [[Coordinate]] {
        guard model.state.mode == .gpx else { return [] }
        return gpxSegments
    }

    private var mapPlannedCoordinate: Coordinate? {
        // During host-controlled execution the system user-location annotation already
        // reflects the simulated position; drawing the planned frame as another blue dot
        // makes it look like two physical locations are active.
        guard !model.state.hostRelayConnected else { return nil }
        switch model.state.session.phase {
        case .preparing, .holding, .running, .paused, .awaitingBoundaryConfirmation, .reconnecting, .stopping:
            return model.state.session.planned?.coordinate
        case .idle, .stopped, .unknown:
            return nil
        }
    }

    private var mapAccessibilityID: String {
        if model.state.mode == .gpx && !gpxSegments.isEmpty {
            return "gpx-review-map"
        }
        return "preview-map"
    }

    private var sessionPollingID: String {
        "\(scenePhase)-\(PlaybackPanel.shouldDisplay(for: model.state))"
    }

    private var hasMapTarget: Bool {
        mapSelectedCoordinate != nil || mapSecondaryCoordinate != nil || !mapRouteCoordinates.isEmpty || !mapGPXSegments.isEmpty
    }

    var body: some View {
        ZStack {
            if !isCompactHeight {
                fullBleedMap
                    .ignoresSafeArea()
            }

            VStack(spacing: 0) {
                topChrome
                    .padding(.horizontal, 14)
                    .padding(.top, 6)

                if isCompactHeight {
                    compactLandscapeBody
                } else {
                    portraitOverlayBody
                }
            }
        }
        .toolbar(.hidden, for: .navigationBar)
        .sheet(isPresented: $showDiagnosticsSheet) {
            DiagnosticsView(model: model)
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
        .onAppear {
            syncHoldFromModel()
            syncDriveFromModel()
            connectSavedHostRelayIfNeeded()
        }
        .onChange(of: model.state.holdCoordinate) { _, _ in
            syncHoldFromModel()
        }
        .task(id: activeGPXTrackIdentity) {
            await loadSelectedGPXSegments()
        }
        .task(id: sessionPollingID) {
            guard scenePhase == .active, PlaybackPanel.shouldDisplay(for: model.state) else { return }
            while !Task.isCancelled {
                await model.refreshSnapshot()
                try? await Task.sleep(for: .milliseconds(250))
            }
        }
        .onChange(of: scenePhase) { _, newPhase in
            switch newPhase {
            case .active:
                Task { await model.sceneDidBecomeActive() }
            case .inactive, .background:
                model.sceneDidBecomeInactive()
            @unknown default:
                model.sceneDidBecomeInactive()
            }
        }
    }

    private var fullBleedMap: some View {
        MapScreen(
            mode: model.state.mode,
            selectedCoordinate: mapSelectedCoordinate,
            secondaryCoordinate: mapSecondaryCoordinate,
            plannedCoordinate: mapPlannedCoordinate,
            routeCoordinates: mapRouteCoordinates,
            gpxSegments: mapGPXSegments,
            allowsSelection: model.state.mode != .gpx,
            accessibilityID: mapAccessibilityID,
            mapStyleOption: mapStyleOption,
            recenterToken: recenterToken
        ) { coordinate in
            handleMapTap(coordinate)
        }
    }

    private var portraitOverlayBody: some View {
        VStack(spacing: 10) {
            Spacer(minLength: 8)

            HStack {
                Spacer()
                VStack(spacing: 8) {
                    if hasMapTarget {
                        floatingMapButton(systemImage: "scope", label: "Recenter map") {
                            recenterToken &+= 1
                        }
                    }
                    floatingMapButton(systemImage: mapStyleOption.systemImage, label: mapStyleOption.accessibilityLabel) {
                        withAnimation(LabDesign.snappySpring) {
                            mapStyleOption = mapStyleOption.next
                        }
                    }
                }
            }
            .padding(.horizontal, 14)

            controlSheet
                .padding(.horizontal, 12)
                .padding(.bottom, 8)
        }
        .animation(LabDesign.spring, value: PlaybackPanel.shouldDisplay(for: model.state))
        .animation(LabDesign.spring, value: PlaybackPanel.ownsSheet(for: model.state))
        .animation(LabDesign.spring, value: isSheetCollapsed)
    }

    private var compactLandscapeBody: some View {
        HStack(spacing: 12) {
            fullBleedMap
                .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 18, style: .continuous)
                        .strokeBorder(.primary.opacity(0.09), lineWidth: 0.75)
                )
                .frame(maxWidth: .infinity, maxHeight: .infinity)

            ScrollView {
                VStack(spacing: 10) {
                    sheetContent
                        .padding(14)
                        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 18, style: .continuous)
                                .strokeBorder(.primary.opacity(0.08), lineWidth: 0.75)
                        )
                }
                .padding(.bottom, 8)
            }
            .scrollDismissesKeyboard(.immediately)
            .frame(maxWidth: .infinity)
        }
        .padding(.horizontal, 14)
        .padding(.top, 8)
    }

    private var topChrome: some View {
        VStack(spacing: 8) {
            HStack(spacing: 8) {
                segmentedModeBar
                Button {
                    showDiagnosticsSheet = true
                } label: {
                    Image(systemName: "info.circle")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.primary)
                        .frame(width: 40, height: 40)
                        .background(.ultraThinMaterial, in: Circle())
                        .overlay(Circle().strokeBorder(.primary.opacity(0.09), lineWidth: 0.75))
                        .shadow(color: .black.opacity(0.1), radius: 8, x: 0, y: 3)
                }
                .accessibilityLabel("Status and diagnostics")
                .accessibilityIdentifier("diagnostics-button")
            }

            statusStrip

            if model.state.recoveryRestoreRequired {
                HStack(spacing: 6) {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .foregroundStyle(.orange)
                    Text("Previous device session unresolved")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.orange)
                        .accessibilityIdentifier("recovery-warning")
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(.orange.opacity(0.35), lineWidth: 1))
            }

            if let error = model.state.errorMessage {
                alertPill(text: error, systemImage: "exclamationmark.circle.fill", tint: .red, identifier: "error-message")
            }
            if let notice = model.state.noticeMessage {
                alertPill(text: notice, systemImage: "bell.fill", tint: .orange, identifier: "notice-message")
            }
        }
    }

    private var segmentedModeBar: some View {
        HStack(spacing: 4) {
            modeSegment(title: "Hold", icon: "mappin.and.ellipse", mode: .hold, identifier: "mode-hold")
            modeSegment(title: "Drive", icon: "car.fill", mode: .drive, identifier: "mode-drive")
            modeSegment(title: "GPX", icon: "point.topleft.down.curvedto.point.bottomright.up", mode: .gpx, identifier: "mode-gpx")
        }
        .padding(4)
        .background(.ultraThinMaterial, in: Capsule())
        .overlay(Capsule().strokeBorder(.primary.opacity(0.09), lineWidth: 0.75))
        .shadow(color: .black.opacity(0.12), radius: 12, x: 0, y: 4)
    }

    private func modeSegment(title: String, icon: String, mode: AppMode, identifier: String) -> some View {
        let isSelected = model.state.mode == mode
        return Button {
            withAnimation(LabDesign.spring) {
                isSheetCollapsed = false
                model.selectMode(mode)
            }
        } label: {
            HStack(spacing: 5) {
                Image(systemName: icon)
                    .font(.caption.weight(.semibold))
                Text(title)
                    .font(.subheadline.weight(.semibold))
            }
            .foregroundStyle(isSelected ? .white : .primary)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 8)
            .background {
                if isSelected {
                    Capsule()
                        .fill(mode == .gpx ? Color.orange : Color.blue)
                        .matchedGeometryEffect(id: "active-mode-pill", in: modePillNamespace)
                }
            }
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(identifier)
    }

    private var statusStrip: some View {
        HStack(spacing: 6) {
            executionStatusPill
            Spacer(minLength: 4)
            LabStatusPill(
                text: DiagnosticsView.trafficStatusText(for: model.state.trafficPresentation),
                systemImage: trafficIcon,
                tint: trafficTint,
                identifier: "traffic-status"
            )
        }
    }

    @ViewBuilder
    private var executionStatusPill: some View {
        switch model.state.executionMode {
        case .preview:
            if model.state.hostRelayConnected {
                LabStatusPill(text: "Mac host relay", systemImage: "laptopcomputer.and.iphone", tint: .orange, identifier: "host-relay-label")
            } else {
                LabStatusPill(text: "Preview only", systemImage: "eye.fill", tint: .blue, identifier: "preview-label")
            }
        case .deviceUnavailable:
            LabStatusPill(text: "Device simulation unavailable", systemImage: "exclamationmark.triangle.fill", tint: .orange, identifier: "device-unavailable-label")
        case .deviceEnabled:
            LabStatusPill(text: "Device simulation enabled", systemImage: "iphone", tint: .green)
        case .deviceValidation(let consented):
            LabStatusPill(
                text: "Unverified device validation",
                systemImage: "exclamationmark.shield.fill",
                tint: consented ? .orange : .red,
                identifier: "device-validation-label"
            )
        }
    }

    private var trafficIcon: String {
        switch model.state.trafficPresentation {
        case .unavailable: return "antenna.radiowaves.left.and.right.slash"
        case .synthetic: return "waveform.path.ecg"
        case .estimated: return "car.2.fill"
        case .stale: return "clock.badge.exclamationmark"
        case .modeled: return "chart.line.uptrend.xyaxis"
        }
    }

    private var trafficTint: Color {
        switch model.state.trafficPresentation {
        case .unavailable: return .secondary
        case .synthetic, .modeled: return .blue
        case .estimated: return .green
        case .stale: return .orange
        }
    }

    private var controlSheet: some View {
        LabFloatingCard {
            VStack(spacing: 0) {
                Button {
                    withAnimation(LabDesign.spring) {
                        isSheetCollapsed.toggle()
                    }
                } label: {
                    VStack(spacing: 4) {
                        Capsule()
                            .fill(.secondary.opacity(0.35))
                            .frame(width: 36, height: 4)
                        if isSheetCollapsed {
                            Text(collapsedSheetLabel)
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.secondary)
                        }
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.top, 8)
                    .padding(.bottom, isSheetCollapsed ? 10 : 4)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(isSheetCollapsed ? "Expand controls" : "Collapse controls")

                if !isSheetCollapsed {
                    ViewThatFits(in: .vertical) {
                        sheetContent
                            .padding(.horizontal, 14)
                            .padding(.top, 2)
                            .padding(.bottom, 12)
                            .fixedSize(horizontal: false, vertical: true)

                        ScrollView(showsIndicators: false) {
                            sheetContent
                                .padding(.horizontal, 14)
                                .padding(.top, 2)
                                .padding(.bottom, 12)
                        }
                        .scrollDismissesKeyboard(.immediately)
                        .scrollBounceBehavior(.basedOnSize)
                        .frame(maxHeight: sheetMaxHeight)
                    }
                }
            }
        }
    }

    private var sheetMaxHeight: CGFloat {
        switch model.state.mode {
        case .hold: return 340
        case .drive: return 360
        case .gpx: return 400
        }
    }

    private var collapsedSheetLabel: String {
        if PlaybackPanel.ownsSheet(for: model.state) { return "Session Controls" }
        switch model.state.mode {
        case .hold: return "Hold Controls"
        case .drive: return "Route Controls"
        case .gpx: return "GPX Replay Controls"
        }
    }

    @ViewBuilder
    private var sheetContent: some View {
        if PlaybackPanel.shouldDisplay(for: model.state) {
            VStack(alignment: .leading, spacing: 10) {
                PlaybackPanel(model: model)
                if !PlaybackPanel.ownsSheet(for: model.state) {
                    Divider()
                    controlCardContent
                }
            }
        } else {
            controlCardContent
        }
    }

    @ViewBuilder
    private var controlCardContent: some View {
        switch model.state.mode {
        case .hold:
            HoldView(
                model: model,
                latitudeText: $holdLatitudeText,
                longitudeText: $holdLongitudeText
            )
        case .drive:
            DrivingView(
                model: model,
                originLatitude: $originLatitudeText,
                originLongitude: $originLongitudeText,
                destinationLatitude: $destinationLatitudeText,
                destinationLongitude: $destinationLongitudeText,
                activeTarget: $activeDriveTarget
            )
        case .gpx:
            GPXImportView(
                model: model,
                mapPreviewSimplified: gpxSimplified
            )
        }
    }

    private func floatingMapButton(systemImage: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(.primary)
                .frame(width: 40, height: 40)
                .background(.ultraThinMaterial, in: Circle())
                .overlay(Circle().strokeBorder(.primary.opacity(0.09), lineWidth: 0.75))
                .shadow(color: .black.opacity(0.12), radius: 8, x: 0, y: 3)
        }
        .accessibilityLabel(label)
    }

    private func alertPill(text: String, systemImage: String, tint: Color, identifier: String) -> some View {
        HStack(spacing: 6) {
            Image(systemName: systemImage)
                .font(.caption.weight(.semibold))
                .foregroundStyle(tint)
            Text(text)
                .font(.caption.weight(.medium))
                .foregroundStyle(tint)
                .multilineTextAlignment(.leading)
                .accessibilityIdentifier(identifier)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(tint.opacity(0.3), lineWidth: 1))
    }

    private func connectSavedHostRelayIfNeeded() {
        guard !attemptedAutomaticRelayConnect,
              !model.state.hostRelayConnected,
              !model.state.isConfiguringHostRelay else { return }
        attemptedAutomaticRelayConnect = true
        let settings = HostRelaySettingsStore.load()
        guard !settings.host.isEmpty, !settings.port.isEmpty, !settings.token.isEmpty else { return }
        Task {
            _ = await model.connectHostRelay(host: settings.host, portText: settings.port, token: settings.token)
        }
    }

    private func handleMapTap(_ coordinate: Coordinate) {
        let lat = String(format: "%.6f", coordinate.latitude)
        let lon = String(format: "%.6f", coordinate.longitude)
        switch model.state.mode {
        case .hold:
            holdLatitudeText = lat
            holdLongitudeText = lon
            try? model.setHoldCoordinate(latitudeText: lat, longitudeText: lon)
        case .drive:
            let originValid = (try? CoordinateTextParser.parse(latitudeText: originLatitudeText, longitudeText: originLongitudeText)) != nil
            if activeDriveTarget == .origin || !originValid {
                originLatitudeText = lat
                originLongitudeText = lon
                activeDriveTarget = .destination
            } else {
                destinationLatitudeText = lat
                destinationLongitudeText = lon
            }
            try? model.setRouteEndpoints(
                originLatitudeText: originLatitudeText,
                originLongitudeText: originLongitudeText,
                destinationLatitudeText: destinationLatitudeText,
                destinationLongitudeText: destinationLongitudeText
            )
        case .gpx:
            break
        }
    }

    private func syncDriveFromModel() {
        if let coordinate = model.state.originCoordinate {
            let current = try? CoordinateTextParser.parse(latitudeText: originLatitudeText, longitudeText: originLongitudeText)
            if current != coordinate {
                originLatitudeText = String(format: "%.6f", coordinate.latitude)
                originLongitudeText = String(format: "%.6f", coordinate.longitude)
            }
        }
        if let coordinate = model.state.destinationCoordinate {
            let current = try? CoordinateTextParser.parse(latitudeText: destinationLatitudeText, longitudeText: destinationLongitudeText)
            if current != coordinate {
                destinationLatitudeText = String(format: "%.6f", coordinate.latitude)
                destinationLongitudeText = String(format: "%.6f", coordinate.longitude)
            }
        }
    }

    private func syncHoldFromModel() {
        if let coordinate = model.state.holdCoordinate {
            let current = try? CoordinateTextParser.parse(latitudeText: holdLatitudeText, longitudeText: holdLongitudeText)
            if current != coordinate {
                holdLatitudeText = String(format: "%.6f", coordinate.latitude)
                holdLongitudeText = String(format: "%.6f", coordinate.longitude)
            }
        }
    }

    private func loadSelectedGPXSegments() async {
        guard let document = model.state.gpxDocument,
              let index = model.state.selectedGPXTrackIndex,
              document.tracks.indices.contains(index) else {
            gpxSegments = []
            gpxSimplified = false
            return
        }
        let track = document.tracks[index]
        gpxSegments = []
        gpxSimplified = false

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
        gpxSegments = loaded
        gpxSimplified = loaded.count > MapDisplayLimits.maximumRenderedGPXSegments ||
            loaded.reduce(0) { $0 + $1.count } > MapDisplayLimits.maximumRenderedGPXPoints
    }
}
