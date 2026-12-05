import Foundation
@preconcurrency import Network

@MainActor
final class HostRelayDiscovery {
    private var browser: NWBrowser?
    private var continuation: CheckedContinuation<NWEndpoint?, Never>?
    private var generation: UInt64 = 0

    func firstEndpoint(timeout: Duration = .seconds(5)) async -> NWEndpoint? {
        generation &+= 1
        let currentGeneration = generation
        return await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                self.continuation = continuation
                let browser = NWBrowser(
                    for: .bonjour(type: "_locationlab._tcp", domain: nil),
                    using: .tcp
                )
                browser.browseResultsChangedHandler = { [weak self] results, _ in
                    guard let endpoint = results.first(where: {
                        if case .service = $0.endpoint { return true }
                        return false
                    })?.endpoint else { return }
                    Task { @MainActor [weak self] in
                        self?.finish(endpoint, generation: currentGeneration)
                    }
                }
                browser.stateUpdateHandler = { [weak self] state in
                    if case .failed = state {
                        Task { @MainActor [weak self] in
                            self?.finish(nil, generation: currentGeneration)
                        }
                    }
                }
                self.browser = browser
                browser.start(queue: .main)
                Task { @MainActor [weak self] in
                    try? await Task.sleep(for: timeout)
                    self?.finish(nil, generation: currentGeneration)
                }
            }
        } onCancel: {
            Task { @MainActor [weak self] in
                self?.finish(nil, generation: currentGeneration)
            }
        }
    }

    func cancel() {
        finish(nil, generation: generation)
    }

    private func finish(_ endpoint: NWEndpoint?, generation expectedGeneration: UInt64) {
        guard generation == expectedGeneration else { return }
        browser?.cancel()
        browser = nil
        let continuation = self.continuation
        self.continuation = nil
        continuation?.resume(returning: endpoint)
    }
}
