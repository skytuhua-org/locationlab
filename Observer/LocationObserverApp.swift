import SwiftUI

@main
struct LocationObserverApp: App {
    var body: some Scene {
        WindowGroup {
            ContentUnavailableView("Observer scaffold", systemImage: "location.circle",
                description: Text("No receiver samples are being collected. Agent 03 implements this target."))
        }
    }
}
