import SwiftUI
import LocationContracts
import AppModel

struct HoldView: View {
    let model: LocationLabModel
    @Binding var latitudeText: String
    @Binding var longitudeText: String

    @State private var searchText = ""
    @State private var searchResults: [PlaceSearchResult] = []
    @State private var searchMessage: String?
    @State private var isSearching = false
    @State private var searchService = PlaceSearchService()

    private var coordinateIsValid: Bool {
        (try? CoordinateTextParser.parse(latitudeText: latitudeText, longitudeText: longitudeText)) != nil
    }

    private var searchIsDisabled: Bool {
        searchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || isSearching
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                Label("Hold Location", systemImage: "mappin.and.ellipse")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.primary)
                Spacer(minLength: 8)
                if !latitudeText.isEmpty || !longitudeText.isEmpty {
                    Button {
                        latitudeText = ""
                        longitudeText = ""
                    } label: {
                        Text("Clear")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.secondary)
                            .padding(.horizontal, 9)
                            .padding(.vertical, 4)
                            .background(Color(.tertiarySystemFill), in: Capsule())
                    }
                    .buttonStyle(.plain)
                } else {
                    Text("Tap map to drop pin")
                        .font(.caption.weight(.medium))
                        .foregroundStyle(.secondary)
                }
            }

            HStack(spacing: 8) {
                HStack(spacing: 6) {
                    Image(systemName: "magnifyingglass")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    TextField("Search for a place", text: $searchText)
                        .font(.subheadline)
                        .submitLabel(.search)
                        .accessibilityIdentifier("place-search-input")
                        .onSubmit { runSearch() }
                    if !searchText.isEmpty {
                        Button {
                            searchText = ""
                            searchResults = []
                            searchMessage = nil
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 9)
                .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: LabDesign.controlCornerRadius, style: .continuous))

                Button {
                    runSearch()
                } label: {
                    Text("Search")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(searchIsDisabled ? Color.secondary : Color.white)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 9)
                        .background(
                            searchIsDisabled ? Color(.tertiarySystemFill) : Color.blue,
                            in: RoundedRectangle(cornerRadius: LabDesign.controlCornerRadius, style: .continuous)
                        )
                }
                .buttonStyle(.plain)
                .disabled(searchIsDisabled)
                .accessibilityIdentifier("place-search-submit")
            }

            if let searchMessage {
                Text(searchMessage)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            if !searchResults.isEmpty {
                VStack(spacing: 4) {
                    ForEach(searchResults.prefix(4)) { result in
                        Button {
                            latitudeText = String(format: "%.6f", result.coordinate.latitude)
                            longitudeText = String(format: "%.6f", result.coordinate.longitude)
                            try? model.setHoldCoordinate(latitudeText: latitudeText, longitudeText: longitudeText)
                            searchResults = []
                            searchMessage = nil
                        } label: {
                            HStack(spacing: 8) {
                                Image(systemName: "mappin.circle.fill")
                                    .foregroundStyle(.blue)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(result.name)
                                        .font(.subheadline.weight(.medium))
                                        .foregroundStyle(.primary)
                                        .lineLimit(1)
                                    Text(String(format: "%.5f, %.5f", result.coordinate.latitude, result.coordinate.longitude))
                                        .font(.caption2.monospacedDigit())
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                            }
                            .padding(.horizontal, 10)
                            .padding(.vertical, 7)
                            .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                        }
                        .buttonStyle(.plain)
                    }
                }
            }

            LabCoordinateInputRow(
                latitude: $latitudeText,
                longitude: $longitudeText,
                latitudeID: "latitude-input",
                longitudeID: "longitude-input"
            )

            if !latitudeText.isEmpty && !longitudeText.isEmpty && !coordinateIsValid {
                Label(AppErrorPresentation.invalidCoordinate, systemImage: "exclamationmark.circle")
                    .font(.caption)
                    .foregroundStyle(.red)
            }

            LabPrimaryActionButton(
                title: "Start Hold",
                systemImage: "play.fill",
                tint: .blue,
                isLoading: model.state.isStarting,
                isDisabled: !coordinateIsValid || model.state.isStarting || !model.state.canRequestNewSession,
                identifier: "start-hold"
            ) {
                try? model.setHoldCoordinate(latitudeText: latitudeText, longitudeText: longitudeText)
                Task { await model.startHold() }
            }
        }
    }

    private func runSearch() {
        isSearching = true
        Task {
            defer { isSearching = false }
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
