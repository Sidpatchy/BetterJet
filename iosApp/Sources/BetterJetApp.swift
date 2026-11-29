// SPDX-License-Identifier: GPL-3.0-only
import SwiftUI

@main
@MainActor
struct BetterJetApp: App {
    @StateObject private var client = BedJetClient.shared
    @Environment(\.scenePhase) private var scenePhase
    var body: some Scene {
        WindowGroup {
            Dashboard(client: client)
                .task { client.start() }
                .onChange(of: scenePhase) { _, phase in
                    if phase == .active { client.foreground() }
                }
                .preferredColorScheme(.dark)
        }
    }
}
