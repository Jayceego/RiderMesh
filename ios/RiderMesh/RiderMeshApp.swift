import SwiftUI

@main
struct RiderMeshApp: App {
    @StateObject private var model = LabModel()
    var body: some Scene {
        WindowGroup { LabScreen(model: model) }
    }
}
