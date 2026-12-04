import SwiftUI
import LocationContracts
import AppModel

struct HoldView: View {
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    let model: LocationLabModel

    @State private var latitudeText = ""
    @State private var longitudeText = ""
    @State private var searchText = ""
    @State private var searchResults: [PlaceSearchResult] = []
    @State private var searchMessage: String?
    @State private var searchService = PlaceSearchService()

    private var coordinateIsValid: Bool {
        (try? CoordinateTextParser.parse(latitudeText: latitudeText, longitudeText: longitudeText)) != nil
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            if verticalSizeClass != .compact {
                Text("Choose a coordinate explicitly. The pin is a draft preview, not the phone's actual location.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)

                MapScreen(
                    selectedCoordinate: model.state.holdCoordinate,
                    secondaryCoordinate: nil,
                    routeCoordinates: [],
                    gpxSegments: []
                ) { coordinate in
                    latitudeText = String(format: "%.7f", coordinate.latitude)
                    longitudeText = String(format: "%.7f", coordinate.longitude)
                    try? model.setHoldCoordinate(latitudeText: latitudeText, longitudeText: longitudeText)
                }
            }

            VStack(alignment: .leading, spacing: 8) {
                if verticalSizeClass != .compact {
                    Text("Manual coordinate")
                        .font(.headline)
                }
                HStack {
                    TextField("Latitude", text: $latitudeText)
                        .keyboardType(.numbersAndPunctuation)
                        .textFieldStyle(.roundedBorder)
                        .accessibilityIdentifier("latitude-input")
                    TextField("Longitude", text: $longitudeText)
                        .keyboardType(.numbersAndPunctuation)
                        .textFieldStyle(.roundedBorder)
                        .accessibilityIdentifier("longitude-input")
                }
                if !latitudeText.isEmpty && !longitudeText.isEmpty && !coordinateIsValid {
                    Text(AppErrorPresentation.invalidCoordinate)
                        .font(.footnote)
                        .foregroundStyle(.red)
                }
            }

            Button {
                try? model.setHoldCoordinate(latitudeText: latitudeText, longitudeText: longitudeText)
                Task { await model.startHold() }
            } label: {
                Label("Start Hold", systemImage: "play.fill")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .disabled(!coordinateIsValid || model.state.isStarting || !model.state.canRequestNewSession)
            .accessibilityIdentifier("start-hold")

            VStack(alignment: .leading, spacing: 8) {
                Text("Place search")
                    .font(.headline)
                HStack {
                    TextField("Search for a place", text: $searchText)
                        .textFieldStyle(.roundedBorder)
                        .submitLabel(.search)
                        .accessibilityIdentifier("place-search-input")
                        .onSubmit { runSearch() }
                    Button("Search") { runSearch() }
                        .disabled(searchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        .accessibilityIdentifier("place-search-submit")
                }
                if let searchMessage {
                    Text(searchMessage)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
                ForEach(searchResults) { result in
                    Button {
                        latitudeText = String(format: "%.7f", result.coordinate.latitude)
                        longitudeText = String(format: "%.7f", result.coordinate.longitude)
                        try? model.setHoldCoordinate(latitudeText: latitudeText, longitudeText: longitudeText)
                    } label: {
                        Label(result.name, systemImage: "mappin")
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .buttonStyle(.borderless)
                }
            }

            if model.state.executionMode == .preview {
                Text("Preview only: no device location is changed and service acknowledgement is not expected.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .accessibilityIdentifier("preview-label")
            }
        }
        .onAppear {
            if latitudeText.isEmpty, longitudeText.isEmpty, let coordinate = model.state.holdCoordinate {
                latitudeText = String(format: "%.7f", coordinate.latitude)
                longitudeText = String(format: "%.7f", coordinate.longitude)
            }
        }
    }

    private func runSearch() {
        Task {
            do {
                searchResults = try await searchService.search(query: searchText)
                searchMessage = nil
            } catch let error as PlaceSearchError {
                switch error {
                case .emptyQuery:
                    searchResults = []
                    searchMessage = "Enter a search query."
                case .noResults:
                    searchResults = []
                    searchMessage = "No places found."
                case .cancelled:
                    searchMessage = nil
                case .unavailable:
                    searchResults = []
                    searchMessage = "Place search is unavailable."
                }
            } catch {
                searchResults = []
                searchMessage = "Place search is unavailable."
            }
        }
    }
}
