import SwiftUI
import UIKit
import InkFlowShared

/// Hosts the Compose Multiplatform UI built in `:shared` (`IosApp.kt`).
///
/// `MainViewControllerKt.MainViewController()` returns a `UIViewController`
/// that owns the Compose scene. SwiftUI wraps it so the status bar, safe area
/// and keyboard handling stay native while all drawing is Compose.
struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {
    }
}

struct ContentView: View {
    var body: some View {
        ComposeView()
            .ignoresSafeArea(.all)
    }
}
