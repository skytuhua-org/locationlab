import Foundation
import Observation

struct SavedGPXRoute: Identifiable, Codable, Equatable, Sendable {
    let id: UUID
    var name: String
    let fileName: String
    let savedAt: Date
    let distanceMeters: Double?
    let trackCount: Int
}

@MainActor
@Observable
final class GPXLibraryStore {
    private(set) var items: [SavedGPXRoute] = []
    private let directoryURL: URL
    private let indexURL: URL

    init(directoryURL: URL? = nil) {
        let base = directoryURL ?? (
            FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? FileManager.default.temporaryDirectory
        ).appendingPathComponent("LocationLab/GPXLibrary", isDirectory: true)
        self.directoryURL = base
        self.indexURL = base.appendingPathComponent("index.json")
        reload()
    }

    func reload() {
        guard let data = try? Data(contentsOf: indexURL),
              let decoded = try? JSONDecoder().decode([SavedGPXRoute].self, from: data) else {
            items = []
            return
        }
        items = decoded.filter { FileManager.default.fileExists(atPath: fileURL(for: $0).path) }
            .sorted { $0.savedAt > $1.savedAt }
    }

    @discardableResult
    func save(name: String, data: Data, distanceMeters: Double? = nil, trackCount: Int = 1) -> SavedGPXRoute? {
        do {
            try FileManager.default.createDirectory(at: directoryURL, withIntermediateDirectories: true)
            let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
            let displayName = trimmed.isEmpty ? "GPX Route" : trimmed

            if let existing = items.first(where: { $0.name.caseInsensitiveCompare(displayName) == .orderedSame }),
               let existingData = try? Data(contentsOf: fileURL(for: existing)),
               existingData == data {
                return existing
            }

            let id = UUID()
            let fileName = "\(id.uuidString).gpx"
            let destination = directoryURL.appendingPathComponent(fileName)
            try data.write(to: destination, options: .atomic)

            let entry = SavedGPXRoute(
                id: id,
                name: displayName,
                fileName: fileName,
                savedAt: Date(),
                distanceMeters: distanceMeters,
                trackCount: trackCount
            )
            items.insert(entry, at: 0)
            persistIndex()
            return entry
        } catch {
            return nil
        }
    }

    func loadData(for item: SavedGPXRoute) -> Data? {
        try? Data(contentsOf: fileURL(for: item))
    }

    func delete(_ item: SavedGPXRoute) {
        try? FileManager.default.removeItem(at: fileURL(for: item))
        items.removeAll { $0.id == item.id }
        persistIndex()
    }

    private func fileURL(for item: SavedGPXRoute) -> URL {
        directoryURL.appendingPathComponent(item.fileName)
    }

    private func persistIndex() {
        guard let data = try? JSONEncoder().encode(items) else { return }
        try? data.write(to: indexURL, options: .atomic)
    }
}
