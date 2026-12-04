import Foundation

enum LocalGPXReaderError: Error, Equatable {
    case tooLarge
    case cancelled
    case unreadable
}

protocol SecurityScopedResourceAccessing: Sendable {
    func startAccessing(_ url: URL) -> Bool
    func stopAccessing(_ url: URL)
}

struct SystemSecurityScopedResourceAccessing: SecurityScopedResourceAccessing {
    func startAccessing(_ url: URL) -> Bool { url.startAccessingSecurityScopedResource() }
    func stopAccessing(_ url: URL) { url.stopAccessingSecurityScopedResource() }
}

/// Bounded local-only GPX byte reader. It never follows network URLs or exposes file paths in errors.
struct LocalGPXReader: Sendable {
    static let maximumBytes = 25 * 1024 * 1024
    private let securityScope: any SecurityScopedResourceAccessing

    init(securityScope: any SecurityScopedResourceAccessing = SystemSecurityScopedResourceAccessing()) {
        self.securityScope = securityScope
    }

    func read(url: URL) async throws -> Data {
        guard url.isFileURL else { throw LocalGPXReaderError.unreadable }
        let worker = Task.detached(priority: .userInitiated) {
                try Task.checkCancellation()
                let accessingScope = self.securityScope.startAccessing(url)
                defer {
                    if accessingScope { self.securityScope.stopAccessing(url) }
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
                    guard let chunk = try handle.read(upToCount: 64 * 1024), !chunk.isEmpty else { break }
                    if bytes.count + chunk.count > Self.maximumBytes {
                        throw LocalGPXReaderError.tooLarge
                    }
                    bytes.append(chunk)
                }
                return bytes
        }
        do {
            return try await withTaskCancellationHandler { try await worker.value } onCancel: { worker.cancel() }
        } catch is CancellationError {
            throw LocalGPXReaderError.cancelled
        } catch let error as LocalGPXReaderError {
            throw error
        } catch {
            throw LocalGPXReaderError.unreadable
        }
    }
}
