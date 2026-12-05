import SwiftUI
import LocationContracts

struct PlaceSearchField: View {
    let placeholder: String
    let inputIdentifier: String
    let submitIdentifier: String
    let onSelect: @MainActor @Sendable (Coordinate) -> Void

    init(
        placeholder: String = "Search place",
        inputIdentifier: String,
        submitIdentifier: String,
        onSelect: @escaping @MainActor @Sendable (Coordinate) -> Void
    ) {
        self.placeholder = placeholder
        self.inputIdentifier = inputIdentifier
        self.submitIdentifier = submitIdentifier
        self.onSelect = onSelect
    }

    @State private var searchText = ""
    @State private var searchResults: [PlaceSearchResult] = []
    @State private var searchMessage: String?
    @State private var isSearching = false
    @State private var searchService = PlaceSearchService()

    private var searchIsDisabled: Bool {
        searchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || isSearching
    }

    private var searchResultRows: [PlaceSearchResultRowData] {
        searchResults.prefix(3).map { result in
            PlaceSearchResultRowData(
                result: result,
                onSelect: { @MainActor @Sendable in
                    LabDesign.dismissKeyboard()
                    onSelect(result.coordinate)
                    searchResults = []
                    searchMessage = nil
                }
            )
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                HStack(spacing: 6) {
                    Image(systemName: "magnifyingglass")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    TextField(placeholder, text: $searchText)
                        .font(.subheadline)
                        .submitLabel(.search)
                        .accessibilityIdentifier(inputIdentifier)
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
                        .accessibilityLabel("Clear search")
                    }
                }
                .padding(.horizontal, 10)
                .frame(minHeight: 40)
                .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: LabDesign.controlCornerRadius, style: .continuous))

                Button {
                    runSearch()
                } label: {
                    Group {
                        if isSearching {
                            ProgressView()
                                .controlSize(.small)
                                .tint(.white)
                        } else {
                            Image(systemName: "arrow.right")
                                .font(.subheadline.weight(.semibold))
                        }
                    }
                    .foregroundStyle(searchIsDisabled ? Color.secondary : Color.white)
                    .frame(width: 40, height: 40)
                    .background(
                        searchIsDisabled ? Color(.tertiarySystemFill) : Color.blue,
                        in: RoundedRectangle(cornerRadius: LabDesign.controlCornerRadius, style: .continuous)
                    )
                }
                .buttonStyle(.plain)
                .disabled(searchIsDisabled)
                .accessibilityLabel("Search")
                .accessibilityIdentifier(submitIdentifier)
            }

            if let searchMessage {
                Text(searchMessage)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if !searchResults.isEmpty {
                VStack(spacing: 4) {
                    ForEach(searchResultRows) { @Sendable row in
                        PlaceSearchResultButton(row: row)
                    }
                }
            }
        }
    }

    private func runSearch() {
        LabDesign.dismissKeyboard()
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
                    searchMessage = "Search unavailable."
                }
            } catch {
                searchResults = []
                searchMessage = "Search unavailable."
            }
        }
    }
}

private struct PlaceSearchResultRowData: Identifiable, Sendable {
    let result: PlaceSearchResult
    let onSelect: @MainActor @Sendable () -> Void

    var id: UUID { result.id }
}

private struct PlaceSearchResultButton: View {
    let row: PlaceSearchResultRowData

    nonisolated init(row: PlaceSearchResultRowData) {
        self.row = row
    }

    var body: some View {
        Button(action: row.onSelect) {
            HStack(spacing: 8) {
                Image(systemName: "mappin.circle.fill")
                    .foregroundStyle(.blue)
                VStack(alignment: .leading, spacing: 1) {
                    Text(row.result.name)
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                    Text(String(format: "%.5f, %.5f", row.result.coordinate.latitude, row.result.coordinate.longitude))
                        .font(.caption2.monospacedDigit())
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 7)
            .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        }
        .buttonStyle(.plain)
    }
}
