import SwiftUI
import AppModel

@main
@MainActor struct LocationLabApp: App {
    @State private var model = PreviewComposition.makeModel()

    var body: some Scene {
        WindowGroup {
            NavigationStack {
                SetupView(model: model)
            }
        }
    }
}
