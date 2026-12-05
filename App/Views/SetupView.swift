import Foundation
import SwiftUI
import LocationContracts
import AppModel
import HostRelay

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

    @State private var mapStyleOption: LabMapStyleOption = .standard
    @State private var recenterToken = 0
    @State private var showSettingsSheet = false
    @State private var isSheetCollapsed = false
    @State private var relayDiscovery = HostRelayDiscovery()
    @State private var isSearchingHostRelay = false
    @State private var originLocationService = CurrentLocationService()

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
        GeometryReader { geometry in
            ZStack {
                if !isCompactHeight {
                    fullBleedMap
                        .ignoresSafeArea()
                }

                VStack(spacing: 0) {
                    topChrome
                        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
                        .padding(.horizontal, 12)
                        .padding(.top, 6)

                    if isCompactHeight {
                        compactLandscapeBody
                    } else {
                        portraitOverlayBody(availableHeight: geometry.size.height)
                    }
                }
            }
        }
        .toolbar(.hidden, for: .navigationBar)
        .sheet(isPresented: $showSettingsSheet) {
            DiagnosticsView(model: model, isSearchingHostRelay: isSearchingHostRelay)
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
        .onAppear {
            syncHoldFromModel()
            syncDriveFromModel()
        }
        .onChange(of: model.state.holdCoordinate) { _, _ in
            syncHoldFromModel()
        }
        .task(id: activeGPXTrackIdentity) {
            await loadSelectedGPXSegments()
        }
        .task(id: scenePhase) {
            guard scenePhase == .active else {
                relayDiscovery.cancel()
                return
            }
            await model.sceneDidBecomeActive()
            importHostRelayProvision()
            Task { await captureTrueOriginIfAuthorized() }
            await connectHostRelayWhileActive()
        }
        .onChange(of: model.state.session.phase) { _, newPhase in
            if newPhase == .idle || newPhase == .stopped {
                Task { await captureTrueOriginIfAuthorized() }
            }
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
                break
            case .inactive, .background:
                relayDiscovery.cancel()
                model.sceneDidBecomeInactive()
            @unknown default:
                relayDiscovery.cancel()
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
            auxiliaryRoutes: [model.state.gpxApproachRoute, model.state.gpxReturnRoute].filter { $0.count > 1 },
            allowsSelection: model.state.mode != .gpx,
            accessibilityID: mapAccessibilityID,
            mapStyleOption: mapStyleOption,
            recenterToken: recenterToken
        ) { coordinate in
            handleMapTap(coordinate)
        }
    }

    private func portraitOverlayBody(availableHeight: CGFloat) -> some View {
        VStack(spacing: 0) {
            HStack {
                Spacer()
                mapActionButtons
            }
            .padding(.horizontal, 12)
            .padding(.top, 10)

            Spacer(minLength: 8)

            controlDock(availableHeight: availableHeight)
        }
        .animation(LabDesign.spring, value: PlaybackPanel.shouldDisplay(for: model.state))
        .animation(LabDesign.spring, value: PlaybackPanel.ownsSheet(for: model.state))
        .animation(LabDesign.spring, value: isSheetCollapsed)
    }

    private var compactLandscapeBody: some View {
        HStack(spacing: 12) {
            ZStack(alignment: .topTrailing) {
                fullBleedMap
                    .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .strokeBorder(.primary.opacity(0.09), lineWidth: 0.75)
                    )

                mapActionButtons
                    .padding(10)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            ScrollView(showsIndicators: false) {
                sheetContent
                    .padding(12)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .strokeBorder(.primary.opacity(0.08), lineWidth: 0.75)
                    )
                    .padding(.bottom, 8)
            }
            .scrollDismissesKeyboard(.immediately)
            .frame(minWidth: 270, maxWidth: 340)
        }
        .padding(.horizontal, 12)
        .padding(.top, 8)
    }

    private var mapActionButtons: some View {
        VStack(spacing: 8) {
            floatingMapButton(systemImage: mapStyleOption.systemImage, label: mapStyleOption.accessibilityLabel, identifier: "map-style-toggle") {
                withAnimation(LabDesign.snappySpring) {
                    mapStyleOption = mapStyleOption.next
                }
            }
            if hasMapTarget {
                floatingMapButton(systemImage: "scope", label: "Recenter map", identifier: "recenter-map") {
                    recenterToken &+= 1
                }
            }
        }
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }

    private var topChrome: some View {
        VStack(spacing: 6) {
            HStack(spacing: 8) {
                segmentedModeBar
                settingsButton
            }

            if case .deviceUnavailable = model.state.executionMode {
                alertPill(
                    text: "Device simulation unavailable",
                    systemImage: "exclamationmark.triangle.fill",
                    tint: .orange,
                    identifier: "device-unavailable-label"
                )
            }

            if case .stale = model.state.trafficPresentation {
                alertPill(
                    text: "Traffic estimate is stale",
                    systemImage: "clock.badge.exclamationmark",
                    tint: .orange,
                    identifier: "traffic-status"
                )
            }

            if model.state.recoveryRestoreRequired {
                alertPill(
                    text: "Previous device session unresolved",
                    systemImage: "exclamationmark.triangle.fill",
                    tint: .orange,
                    identifier: "recovery-warning"
                )
            }

            if let error = model.state.errorMessage {
                alertPill(text: error, systemImage: "exclamationmark.circle.fill", tint: .red, identifier: "error-message")
            }
            if let notice = model.state.noticeMessage {
                alertPill(text: notice, systemImage: "bell.fill", tint: .orange, identifier: "notice-message")
            }
        }
    }

    private var settingsButton: some View {
        Button {
            showSettingsSheet = true
        } label: {
            ZStack(alignment: .topTrailing) {
                Image(systemName: "gearshape.fill")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.primary)
                    .frame(width: 38, height: 38)
                    .background(.ultraThinMaterial, in: Circle())
                    .overlay(Circle().strokeBorder(.primary.opacity(0.09), lineWidth: 0.75))
                    .shadow(color: .black.opacity(0.1), radius: 8, x: 0, y: 3)

                if model.state.hostRelayConnected {
                    Circle()
                        .fill(.green)
                        .frame(width: 9, height: 9)
                        .overlay(Circle().strokeBorder(.white, lineWidth: 1.5))
                        .offset(x: -1, y: 1)
                        .accessibilityIdentifier("host-relay-connected-dot")
                }
            }
        }
        .accessibilityLabel(model.state.hostRelayConnected ? "Settings (Mac host relay connected)" : "Settings")
        .accessibilityIdentifier("diagnostics-button")
    }

    private var segmentedModeBar: some View {
        HStack(spacing: 3) {
            modeSegment(title: "Hold", icon: "mappin.and.ellipse", mode: .hold, identifier: "mode-hold")
            modeSegment(title: "Drive", icon: "car.fill", mode: .drive, identifier: "mode-drive")
            modeSegment(title: "GPX", icon: "point.topleft.down.curvedto.point.bottomright.up", mode: .gpx, identifier: "mode-gpx")
        }
        .padding(3)
        .background(.ultraThinMaterial, in: Capsule())
        .overlay(Capsule().strokeBorder(.primary.opacity(0.09), lineWidth: 0.75))
        .shadow(color: .black.opacity(0.1), radius: 10, x: 0, y: 3)
    }

    private func modeSegment(title: String, icon: String, mode: AppMode, identifier: String) -> some View {
        let isSelected = model.state.mode == mode
        return Button {
            LabDesign.dismissKeyboard()
            withAnimation(LabDesign.spring) {
                model.selectMode(mode)
            }
        } label: {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 4) {
                    Image(systemName: icon)
                        .font(.caption.weight(.semibold))
                    Text(title)
                        .font(.subheadline.weight(.semibold))
                        .fixedSize()
                }
                .fixedSize(horizontal: true, vertical: false)

                Image(systemName: icon)
                    .font(.caption.weight(.semibold))
            }
            .foregroundStyle(isSelected ? .white : .primary)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 7)
            .padding(.horizontal, 4)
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
        .accessibilityLabel(title)
        .accessibilityIdentifier(identifier)
    }

    private func controlDock(availableHeight: CGFloat) -> some View {
        let maxContentHeight = min(preferredSheetMaxHeight, max(150, availableHeight * 0.42))
        let dockShape = UnevenRoundedRectangle(
            topLeadingRadius: LabDesign.sheetCornerRadius,
            bottomLeadingRadius: 0,
            bottomTrailingRadius: 0,
            topTrailingRadius: LabDesign.sheetCornerRadius,
            style: .continuous
        )

        return VStack(spacing: 0) {
            dockHandle

            if isSheetCollapsed {
                collapsedBar
                    .padding(.horizontal, 16)
                    .padding(.bottom, 10)
            } else {
                ViewThatFits(in: .vertical) {
                    sheetContent
                        .padding(.horizontal, 16)
                        .padding(.top, 2)
                        .padding(.bottom, 12)
                        .fixedSize(horizontal: false, vertical: true)

                    ScrollView(showsIndicators: false) {
                        sheetContent
                            .padding(.horizontal, 16)
                            .padding(.top, 2)
                            .padding(.bottom, 12)
                    }
                    .scrollDismissesKeyboard(.immediately)
                    .scrollBounceBehavior(.basedOnSize)
                    .frame(maxHeight: maxContentHeight)
                }
            }
        }
        .background {
            dockShape
                .fill(.regularMaterial)
                .ignoresSafeArea(edges: .bottom)
                .shadow(color: .black.opacity(0.12), radius: 14, x: 0, y: -4)
        }
        .overlay(alignment: .top) {
            dockShape
                .strokeBorder(.primary.opacity(0.08), lineWidth: 0.75)
                .ignoresSafeArea(edges: .bottom)
                .allowsHitTesting(false)
        }
    }

    private var dockHandle: some View {
        Button {
            LabDesign.dismissKeyboard()
            withAnimation(LabDesign.spring) {
                isSheetCollapsed.toggle()
            }
        } label: {
            VStack(spacing: 0) {
                Capsule()
                    .fill(.secondary.opacity(0.38))
                    .frame(width: 36, height: 4)
            }
            .frame(maxWidth: .infinity)
            .padding(.top, 8)
            .padding(.bottom, 6)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(isSheetCollapsed ? "Expand controls" : "Collapse controls")
        .accessibilityIdentifier("sheet-collapse-handle")
        .gesture(
            DragGesture(minimumDistance: 12)
                .onEnded { value in
                    if value.translation.height > 24, !isSheetCollapsed {
                        LabDesign.dismissKeyboard()
                        withAnimation(LabDesign.spring) { isSheetCollapsed = true }
                    } else if value.translation.height < -24, isSheetCollapsed {
                        withAnimation(LabDesign.spring) { isSheetCollapsed = false }
                    }
                }
        )
    }

    private var collapsedBar: some View {
        HStack(spacing: 10) {
            Text(collapsedSummaryText)
                .font(.subheadline.weight(.medium))
                .foregroundStyle(.primary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)

            Spacer(minLength: 4)

            if PlaybackPanel.ownsSheet(for: model.state), model.state.canStopOrRecoverSession {
                Button {
                    Task { await model.stop() }
                } label: {
                    Label("Stop", systemImage: "stop.fill")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 7)
                        .background(model.state.hostRelayConnected ? Color.red : Color.blue, in: Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("collapsed-stop-session")
            } else {
                Button {
                    withAnimation(LabDesign.spring) { isSheetCollapsed = false }
                } label: {
                    Image(systemName: "chevron.up")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                        .frame(width: 28, height: 28)
                        .background(Color(.tertiarySystemFill), in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Expand controls")
            }
        }
    }

    private var collapsedSummaryText: String {
        if PlaybackPanel.ownsSheet(for: model.state) {
            return PlaybackPanel.phaseTitle(for: model.state)
        }
        switch model.state.mode {
        case .hold:
            if let coord = mapSelectedCoordinate {
                return String(format: "%.5f, %.5f", coord.latitude, coord.longitude)
            }
            return "Tap map to set pin"
        case .drive:
            if model.state.routePlan != nil { return "Route ready" }
            if mapSelectedCoordinate != nil && mapSecondaryCoordinate != nil { return "A → B selected" }
            if mapSelectedCoordinate != nil { return "Tap map for B" }
            return "Tap map for A & B"
        case .gpx:
            if let doc = model.state.gpxDocument,
               let idx = model.state.selectedGPXTrackIndex,
               doc.tracks.indices.contains(idx) {
                return doc.tracks[idx].name ?? "Track \(idx + 1)"
            }
            return "Import GPX"
        }
    }

    private var preferredSheetMaxHeight: CGFloat {
        switch model.state.mode {
        case .hold: return 260
        case .drive: return 290
        case .gpx: return 340
        }
    }

    private var sheetContent: some View {
        Group {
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
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }

    @ViewBuilder
    private var controlCardContent: some View {
        switch model.state.mode {
        case .hold:
            HoldView(
                model: model,
                latitudeText: $holdLatitudeText,
                longitudeText: $holdLongitudeText,
                onRequestRecenter: { recenterToken &+= 1 }
            )
        case .drive:
            DrivingView(
                model: model,
                originLatitude: $originLatitudeText,
                originLongitude: $originLongitudeText,
                destinationLatitude: $destinationLatitudeText,
                destinationLongitude: $destinationLongitudeText,
                activeTarget: $activeDriveTarget,
                onRequestRecenter: { recenterToken &+= 1 }
            )
        case .gpx:
            GPXImportView(model: model)
        }
    }

    private func floatingMapButton(systemImage: String, label: String, identifier: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(.primary)
                .frame(width: 38, height: 38)
                .background(.ultraThinMaterial, in: Circle())
                .overlay(Circle().strokeBorder(.primary.opacity(0.09), lineWidth: 0.75))
                .shadow(color: .black.opacity(0.12), radius: 8, x: 0, y: 3)
        }
        .accessibilityLabel(label)
        .accessibilityIdentifier(identifier)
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
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier(identifier)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(tint.opacity(0.3), lineWidth: 1))
    }

    private func importHostRelayProvision() {
        guard let applicationSupport = FileManager.default.urls(
            for: .applicationSupportDirectory,
            in: .userDomainMask
        ).first else { return }
        let directory = applicationSupport.appendingPathComponent("LocationLab", isDirectory: true)
        _ = try? HostRelayProvisioning.consume(in: directory) { provision in
            guard let port = UInt16(exactly: provision.port) else { return false }
            return HostRelaySettingsStore.saveProvisioning(token: provision.token, port: port)
        }
    }

    private func connectHostRelayWhileActive() async {
        guard !model.state.hostRelayConnected,
              !model.state.isConfiguringHostRelay else { return }
        let settings = HostRelaySettingsStore.load()
        guard !settings.token.isEmpty else { return }
        isSearchingHostRelay = true
        defer { isSearchingHostRelay = false }

        if !settings.host.isEmpty, !settings.port.isEmpty,
           await model.connectHostRelay(
                host: settings.host,
                portText: settings.port,
                token: settings.token,
                reportConnectionFeedback: false
           ) {
            return
        }

        var backoffNanoseconds: UInt64 = 1_000_000_000
        while !Task.isCancelled, scenePhase == .active, !model.state.hostRelayConnected {
            if let endpoint = await relayDiscovery.firstEndpoint() {
                let client = HostRelayClient(endpoint: endpoint, token: settings.token)
                if await model.connectHostRelay(client: client, reportConnectionFeedback: false) {
                    return
                }
            }
            do {
                try await Task.sleep(nanoseconds: backoffNanoseconds)
            } catch {
                return
            }
            backoffNanoseconds = min(backoffNanoseconds * 2, 30_000_000_000)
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
            return
        }
        let track = document.tracks[index]
        gpxSegments = []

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
    }

    private func captureTrueOriginIfAuthorized() async {
        guard model.state.session.phase == .idle || model.state.session.phase == .stopped else { return }
        if let coordinate = await originLocationService.coordinateIfAuthorized(allowSimulated: false) {
            model.recordOriginalTrueCoordinate(coordinate)
        }
    }
}
