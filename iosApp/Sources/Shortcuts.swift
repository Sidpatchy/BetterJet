// SPDX-License-Identifier: GPL-3.0-only
import AppIntents
import BedJetCore
import Foundation

enum ShortcutMode: String, AppEnum {
    case off, heat, cool, dry, extendedHeat, turbo
    static var typeDisplayRepresentation: TypeDisplayRepresentation = "BedJet mode"
    static var caseDisplayRepresentations: [Self: DisplayRepresentation] = [
        .off: "Off", .heat: "Heat", .cool: "Cool", .dry: "Dry",
        .extendedHeat: "Extended Heat", .turbo: "Turbo"
    ]
    var mode: Mode {
        switch self {
        case .off: .off
        case .heat: .heat
        case .cool: .cool
        case .dry: .dry
        case .extendedHeat: .extendedHeat
        case .turbo: .turbo
        }
    }
}

struct TurnOffBedJet: AppIntent {
    static var title: LocalizedStringResource = "Turn Off BedJet"
    static var openAppWhenRun = false

    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        let client = BedJetClient.shared
        try await client.connectForShortcut()
        try await client.setMode(.off)
        return .result(dialog: "BedJet is off.")
    }
}

struct SetBedJetMode: AppIntent {
    static var title: LocalizedStringResource = "Set BedJet Mode"
    static var openAppWhenRun = false
    @Parameter(title: "Mode") var mode: ShortcutMode
    static var parameterSummary: some ParameterSummary {
        Summary("Set BedJet to \(\.$mode)")
    }

    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        let client = BedJetClient.shared
        try await client.connectForShortcut()
        try await client.setMode(mode.mode)
        return .result(dialog: "BedJet mode: \(mode.mode.title).")
    }
}

struct SetBedJetTemperature: AppIntent {
    static var title: LocalizedStringResource = "Set BedJet Temperature"
    static var openAppWhenRun = false
    @Parameter(title: "Temperature (°F)") var degrees: Int
    static var parameterSummary: some ParameterSummary {
        Summary("Set BedJet to \(\.$degrees) degrees Fahrenheit")
    }

    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        let client = BedJetClient.shared
        try await client.connectForShortcut()
        try await client.setFahrenheit(degrees)
        return .result(dialog: "BedJet temperature set to \(degrees) degrees Fahrenheit.")
    }
}

struct SetBedJetFan: AppIntent {
    static var title: LocalizedStringResource = "Set BedJet Fan Speed"
    static var openAppWhenRun = false
    @Parameter(title: "Fan speed (%)") var percent: Int
    static var parameterSummary: some ParameterSummary {
        Summary("Set BedJet fan to \(\.$percent) percent")
    }

    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        let client = BedJetClient.shared
        try await client.connectForShortcut()
        _ = try await client.recentReading()
        try await client.setFan(percent)
        return .result(dialog: "BedJet fan set to \(percent) percent.")
    }
}

struct SetBedJetTimer: AppIntent {
    static var title: LocalizedStringResource = "Set BedJet Timer"
    static var openAppWhenRun = false
    @Parameter(title: "Duration (minutes)") var minutes: Int
    static var parameterSummary: some ParameterSummary {
        Summary("Set BedJet timer to \(\.$minutes) minutes")
    }

    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        let client = BedJetClient.shared
        try await client.connectForShortcut()
        _ = try await client.recentReading()
        try await client.setTimer(minutes)
        return .result(dialog: "BedJet timer set to \(minutes) minutes.")
    }
}

struct RecallBedJetMemory: AppIntent {
    static var title: LocalizedStringResource = "Recall BedJet Memory"
    static var openAppWhenRun = false
    @Parameter(title: "Memory slot (1–3)") var slot: Int
    static var parameterSummary: some ParameterSummary {
        Summary("Recall BedJet memory \(\.$slot)")
    }

    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        let client = BedJetClient.shared
        try await client.connectForShortcut()
        try await client.recall(slot)
        return .result(dialog: "Memory command sent. Check the device to confirm the program started.")
    }
}

struct GetBedJetStatus: AppIntent {
    static var title: LocalizedStringResource = "Get BedJet Status"
    static var openAppWhenRun = false

    @MainActor func perform() async throws -> some IntentResult & ReturnsValue<String> & ProvidesDialog {
        let client = BedJetClient.shared
        try await client.connectForShortcut()
        let r = try await client.recentReading()
        let truncate = UserDefaults.standard.object(forKey: "truncateFahrenheit") as? Bool ?? true
        let f = Temperature.shared.displayFahrenheit(step: Int32(r.target), truncate: truncate)
        let text = r.mode == .off
            ? "BedJet is off. Room \(Temperature.shared.displayFahrenheit(step: Int32(r.ambient), truncate: truncate))°F."
            : "\(r.mode.title), target \(f)°F, fan \(r.fan)%, \(r.seconds / 60) minutes remaining."
        return .result(value: text, dialog: "\(text)")
    }
}

struct ConfigureBedJet: AppIntent {
    static var title: LocalizedStringResource = "Configure BedJet"
    static var description = IntentDescription("Applies mode, temperature, fan and timer sequentially. A failed step does not undo earlier changes.")
    static var openAppWhenRun = false
    @Parameter(title: "Mode") var mode: ShortcutMode
    @Parameter(title: "Temperature (°F)") var degrees: Int
    @Parameter(title: "Fan speed (%)") var percent: Int
    @Parameter(title: "Duration (minutes)") var minutes: Int
    static var parameterSummary: some ParameterSummary {
        Summary("Set BedJet to \(\.$mode), \(\.$degrees)°F, \(\.$percent)% for \(\.$minutes) minutes")
    }

    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        guard [.heat, .cool, .dry, .extendedHeat].contains(mode.mode),
              (66...110).contains(degrees), (5...100).contains(percent),
              percent % 5 == 0, minutes > 0 else { throw ControlError.invalid }
        let client = BedJetClient.shared
        try await client.connectForShortcut()
        try await client.setMode(mode.mode)
        try await client.setFahrenheit(degrees)
        try await client.setFan(percent)
        try await client.setTimer(minutes)
        return .result(dialog: "BedJet settings confirmed.")
    }
}

struct SyncBedJetClock: AppIntent {
    static var title: LocalizedStringResource = "Sync BedJet Clock"
    static var openAppWhenRun = false
    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        let client = BedJetClient.shared
        try await client.connectForShortcut()
        try await client.syncClock()
        return .result(dialog: "BedJet clock update sent.")
    }
}

struct StartBedJetBiorhythm: AppIntent {
    static var title: LocalizedStringResource = "Start BedJet Biorhythm"
    static var openAppWhenRun = false
    @Parameter(title: "Program (1–3)") var slot: Int
    static var parameterSummary: some ParameterSummary {
        Summary("Start BedJet Biorhythm \(\.$slot)")
    }
    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        let client = BedJetClient.shared
        try await client.connectForShortcut()
        try await client.startBiorhythm(slot)
        return .result(dialog: "Biorhythm command sent.")
    }
}

struct SetBedJetLED: AppIntent {
    static var title: LocalizedStringResource = "Set BedJet LEDs"
    static var openAppWhenRun = false
    @Parameter(title: "Enabled") var enabled: Bool
    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        let client = BedJetClient.shared
        try await client.connectForShortcut()
        try await client.setLed(enabled)
        return .result(dialog: "BedJet LED setting confirmed.")
    }
}

struct SetBedJetMute: AppIntent {
    static var title: LocalizedStringResource = "Mute BedJet Beeps"
    static var openAppWhenRun = false
    @Parameter(title: "Muted") var muted: Bool
    @MainActor func perform() async throws -> some IntentResult & ProvidesDialog {
        let client = BedJetClient.shared
        try await client.connectForShortcut()
        try await client.setMuted(muted)
        return .result(dialog: "BedJet beep setting confirmed.")
    }
}

struct BetterJetShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: TurnOffBedJet(), phrases: [
            "Turn off my bed with \(.applicationName)"
        ], shortTitle: "Turn Off", systemImageName: "power")
        AppShortcut(intent: SetBedJetMode(), phrases: [
            "Set bed mode with \(.applicationName)"
        ], shortTitle: "Set Mode", systemImageName: "thermometer")
        AppShortcut(intent: SetBedJetTemperature(), phrases: [
            "Set bed temperature with \(.applicationName)"
        ], shortTitle: "Set Temperature", systemImageName: "thermometer.medium")
        AppShortcut(intent: GetBedJetStatus(), phrases: [
            "Check my bed with \(.applicationName)"
        ], shortTitle: "Bed Status", systemImageName: "info.circle")
    }
}
