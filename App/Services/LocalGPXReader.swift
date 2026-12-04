import Foundation

enum LocalGPXReaderError: Error, Equatable {
    case tooLarge
    case cancelled
    case unreadable
}

/// Bounded local-only GPX byte reader. It never follows network URLs or exposes file paths in errors.
struct LocalGPXReader: Sendable {
    static let maximumBytes = 25 * 1024 * 1024

    func read(url: URL) async throws -> Data {
        do {
            return try await Task.detached(priority: .userInitiated) {
                try Task.checkCancellation()
                let accessingScope = url.startAccessingSecurityScopedResource()
                defer {
                    if accessingScope { url.stopAccessingSecurityScopedResource() }
                }

                let handle: FileHandle
                do {
                    handle = try FileHandle(forReadingFrom: url)
                } catch {
                    throw LocalGPXReaderError.unreadable
                }
                defer { try? handle.close() }

                var bytes = Data()
                while true {
                    try Task.checkCancellation()
                    let chunk = handle.readData(ofLength: 64 * 1024)
                    if chunk.isEmpty { break }
                    if bytes.count + chunk.count > Self.maximumBytes {
                        throw LocalGPXReaderError.tooLarge
                    }
                    bytes.append(chunk)
                }
                return bytes
            }.value
        } catch is CancellationError {
            throw LocalGPXReaderError.cancelled
        }
    }
}
