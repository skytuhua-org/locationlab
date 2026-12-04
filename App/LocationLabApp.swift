import SwiftUI
import AppModel

private struct UITestDynamicTypeModifier: ViewModifier {
    @ViewBuilder func body(content: Content) -> some View {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-uitest-large-type") {
            content.dynamicTypeSize(.xxxLarge)
        } else {
            content
        }
        #else
        content
        #endif
    }
}

@main
@MainActor struct LocationLabApp: App {
    @State private var model = PreviewComposition.makeModel()

    var body: some Scene {
        WindowGroup {
            NavigationStack {
                SetupView(model: model)
            }
            .modifier(UITestDynamicTypeModifier())
        }
    }
}
