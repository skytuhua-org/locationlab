import SwiftUI
import LocationContracts
import AppModel

@main
struct LocationLabApp: App {
    var body: some Scene {
        WindowGroup {
            NavigationStack {
                ContentUnavailableView("Implementation scaffold", systemImage: "location.slash",
                    description: Text("No location simulation is active. Device and traffic backends are not implemented."))
                    .navigationTitle("LocationLab")
                    .accessibilityIdentifier("starter-status")
            }
        }
    }
}
