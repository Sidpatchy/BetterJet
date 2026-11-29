// SPDX-License-Identifier: GPL-3.0-only
import SwiftUI

@main
@MainActor
struct BetterJetApp: App {
    @StateObject private var client = BedJetClient.shared
    var body: some Scene {
        WindowGroup {
            Dashboard(client: client)
                .task { client.start() }
                .preferredColorScheme(.dark)
        }
    }
}
