import Foundation
import LocationContracts
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct HTTPResponse: Equatable, Sendable {
    public let statusCode: Int
    public let data: Data

    public init(statusCode: Int, data: Data) {
        self.statusCode = statusCode
        self.data = data
    }
}

public protocol HTTPClient: Sendable {
    func get(_ request: URLRequest) async throws -> HTTPResponse
}

/// Bounded HTTPS transport adapter. It uses an ephemeral session, does not retry,
/// rejects redirects, and maps cancellation without exposing transport internals.
public struct URLSessionHTTPClient: HTTPClient {
    public let maximumResponseBytes: Int
    private let session: URLSession

    public init(timeoutSeconds: TimeInterval = 15, maximumResponseBytes: Int = RouteNormalizer.maximumResponseBytes) {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = timeoutSeconds
        configuration.timeoutIntervalForResource = timeoutSeconds
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.urlCache = nil
        self.session = URLSession(configuration: configuration, delegate: NoRedirectDelegate(), delegateQueue: nil)
        self.maximumResponseBytes = maximumResponseBytes
    }

    public func get(_ request: URLRequest) async throws -> HTTPResponse {
        do {
            guard request.url?.scheme == "https" else { throw DrivingError.invalidRequest }
            try Task.checkCancellation()
            let (bytes, response) = try await session.bytes(for: request)
            guard let http = response as? HTTPURLResponse else {
                bytes.task.cancel()
                throw DrivingError.transportFailure
            }
            do {
                let data = try await collectBoundedBytes(bytes, maximumResponseBytes: maximumResponseBytes)
                return HTTPResponse(statusCode: http.statusCode, data: data)
            } catch {
                bytes.task.cancel()
                throw error
            }
        } catch let error as DrivingError {
            throw error
        } catch is CancellationError {
            throw ContractError.cancelled
        } catch let error as URLError {
            if error.code == .cancelled || Task.isCancelled { throw ContractError.cancelled }
            if error.code == .timedOut { throw ContractError.timedOut }
            throw DrivingError.transportFailure
        } catch {
            if Task.isCancelled { throw ContractError.cancelled }
            throw DrivingError.transportFailure
        }
    }
}

/// Accumulates an asynchronous byte stream only until the configured response cap.
/// Throwing at cap+1 abandons the stream before the remainder is consumed.
func collectBoundedBytes<Bytes: AsyncSequence>(
    _ bytes: Bytes,
    maximumResponseBytes: Int
) async throws -> Data where Bytes.Element == UInt8 {
    var data = Data()
    data.reserveCapacity(min(maximumResponseBytes, 1024 * 1024))
    for try await byte in bytes {
        if data.count >= maximumResponseBytes { throw DrivingError.responseLimitExceeded }
        data.append(byte)
        try Task.checkCancellation()
    }
    return data
}

/// Immutable delegate; unchecked Sendable is scoped to Foundation's delegate callback
/// requirements and no mutable state exists.
final class NoRedirectDelegate: NSObject, URLSessionDelegate, @unchecked Sendable {
    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}
