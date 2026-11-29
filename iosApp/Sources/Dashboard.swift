// SPDX-License-Identifier: GPL-3.0-only
import BedJetCore
import SwiftUI

@MainActor
struct Dashboard: View {
    @ObservedObject var client: BedJetClient
    @AppStorage("showCelsius") private var showCelsius = false
    @AppStorage("truncateFahrenheit") private var truncateFahrenheit = true
    @AppStorage("autoClockSync") private var autoClockSync = true
    @AppStorage("casinoUnlocked") private var casinoUnlocked = false
    @AppStorage("casinoMode") private var casinoMode = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var settings = false
    @State private var devices = false
    @State private var programs = false
    @State private var timer = false
    @State private var timerMinutes = 60
    @State private var fanDraft: Double?
    @State private var tapCount = 0
    @State private var versionTapCount = 0
    @State private var jackpotCount = 0
    @State private var showJackpot = false

    private var versionLabel: String {
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.1.0"
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "?"
        return "\(version) (\(build))"
    }

    private var casinoActive: Bool { casinoUnlocked && casinoMode }

    private func temperature(_ step: Int) -> String {
        if showCelsius {
            return Temperature.shared.celsius(step: Int32(step)).formatted(.number.precision(.fractionLength(0...1))) + "°"
        }
        return "\(Temperature.shared.displayFahrenheit(step: Int32(step), truncate: truncateFahrenheit))°"
    }

    private func run(_ action: @escaping @MainActor () async throws -> Void) {
        Task {
            client.errorMessage = nil
            do { try await action() }
            catch { client.errorMessage = error.localizedDescription }
        }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 12) {
                    if let error = client.errorMessage { errorBanner(error) }
                    if client.ready {
                        temperaturePanel
                        modePanel
                        if let r = client.reading {
                            VStack(spacing: 12) {
                                fanControl(r)
                                Divider()
                                timerControl(r)
                            }
                            .panel()
                        }
                        memoryPanel
                    } else {
                        welcomePanel
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
            }
            .background(Color.black)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .principal) { deviceSelector }
                ToolbarItem(placement: .topBarTrailing) {
                    Button { settings = true } label: { Image(systemName: "gearshape") }
                        .accessibilityLabel("Settings")
                }
            }
            .sheet(isPresented: $devices) { DevicePicker(client: client) }
            .sheet(isPresented: $settings) { settingsSheet }
            .sheet(isPresented: $timer) { timerSheet }
            .sheet(isPresented: $programs) { programsSheet }
            .sensoryFeedback(.selection, trigger: tapCount)
            .sensoryFeedback(.success, trigger: jackpotCount) { _, _ in
                casinoActive && !reduceMotion
            }
            .onChange(of: client.targetConfirmationCount) { _, _ in
                if casinoActive { jackpotCount += 1 }
            }
            .onChange(of: casinoMode) { _, enabled in
                if !enabled { showJackpot = false }
            }
            .task(id: jackpotCount) {
                guard jackpotCount > 0, casinoActive else { return }
                showJackpot = true
                do {
                    try await Task.sleep(for: .seconds(1.5))
                    showJackpot = false
                } catch { }
            }
            .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: client.ready)
        }
        .tint(.cyan)
    }

    private var deviceSelector: some View {
        Button { devices = true } label: {
            VStack(spacing: 3) {
                HStack(spacing: 5) {
                    Text(client.ready ? client.deviceName : "BetterJet")
                        .font(.headline).lineLimit(1)
                    Image(systemName: "chevron.down").font(.caption2.weight(.semibold))
                }
                HStack(spacing: 4) {
                    Circle().fill(client.ready ? Color.green : Color.orange).frame(width: 7, height: 7)
                    Text(client.connection).font(.caption2).lineLimit(1)
                }
                .foregroundStyle(.secondary)
            }
            .foregroundStyle(.primary)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Device picker, \(client.connection)")
    }

    private func errorBanner(_ message: String) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: "exclamationmark.circle.fill").foregroundStyle(.orange)
            Text(message).font(.footnote).frame(maxWidth: .infinity, alignment: .leading)
            Button { client.errorMessage = nil } label: {
                Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Dismiss message")
        }
        .padding(12)
        .background(Color.orange.opacity(0.13), in: RoundedRectangle(cornerRadius: 14))
    }

    private var welcomePanel: some View {
        VStack(spacing: 16) {
            Image(systemName: "bed.double.fill")
                .font(.system(size: 54, weight: .light))
                .foregroundStyle(.cyan)
                .padding(.top, 12)
            Text("Your bed, your comfort.").font(.title2.bold())
            Text("Connect to your BedJet 3 over Bluetooth to get started.")
                .multilineTextAlignment(.center).foregroundStyle(.secondary)
            if client.activeDeviceID != nil {
                ProgressView(client.connection).font(.footnote)
            }
            Button { devices = true } label: {
                Label(client.rememberedDevices.isEmpty ? "Add a BedJet" : "Choose a BedJet", systemImage: "plus")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.large)
            Button("Explore demo mode") { client.startDemo() }
                .buttonStyle(.bordered)
        }
        .padding(22)
        .frame(maxWidth: .infinity)
        .background(Color(white: 0.09), in: RoundedRectangle(cornerRadius: 26))
    }

    private var temperaturePanel: some View {
        let r = client.reading
        let mode = r?.mode ?? .off
        let step = mode == .off || mode == .wait ? nil : client.pendingTarget ?? r?.target
        let display = step.map { temperature($0) } ?? "--°"
        let casino = casinoActive && step != nil
        return VStack(spacing: 10) {
            HStack {
                Label(r == nil ? "Awaiting status" : mode.title, systemImage: r == nil ? "antenna.radiowaves.left.and.right" : mode.icon)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(mode.tint)
                Spacer()
                if client.pendingTarget != nil {
                    HStack(spacing: 5) {
                        ProgressView().controlSize(.mini)
                        Text("Applying").font(.caption)
                    }
                    .foregroundStyle(.secondary)
                    .accessibilityLabel("Applying target temperature")
                    .transition(.opacity)
                } else if client.controlsBusy {
                    ProgressView().controlSize(.small)
                } else if casino, showJackpot {
                    Label("JACKPOT!", systemImage: "sparkles")
                        .font(.caption.weight(.heavy))
                        .foregroundStyle(.yellow)
                        .transition(.scale.combined(with: .opacity))
                        .accessibilityLabel("Target temperature confirmed")
                } else if casino {
                    Image(systemName: "sparkles")
                        .foregroundStyle(.yellow.opacity(0.75))
                        .accessibilityHidden(true)
                }
            }
            HStack(spacing: 12) {
                adjustment("minus", direction: -1, tint: mode.tint)
                VStack(spacing: 2) {
                    Text(display)
                        .font(.system(size: 72, weight: casino ? .heavy : .light,
                                      design: casino ? .monospaced : .rounded))
                        .monospacedDigit()
                        .minimumScaleFactor(0.55)
                        .foregroundStyle(casino ? Color.yellow : Color.primary)
                        .shadow(color: casino ? .orange.opacity(0.45) : .clear, radius: casino ? 8 : 0)
                        .contentTransition(.numericText())
                        .animation(reduceMotion ? nil : (casino ? .spring(duration: 0.45, bounce: 0.35) : .easeInOut(duration: 0.18)),
                                   value: display)
                        .accessibilityLabel("Target temperature")
                        .accessibilityValue(step == nil ? "Not active" : display)
                    Text("TARGET · °\(showCelsius ? "C" : "F")")
                        .font(.caption2.weight(.semibold)).tracking(1.7).foregroundStyle(.secondary)
                    if let pending = client.pendingTarget, let r, pending != r.target {
                        Text("Device: \(temperature(r.target))")
                            .font(.caption2).foregroundStyle(.secondary)
                    }
                }
                .frame(maxWidth: .infinity)
                adjustment("plus", direction: 1, tint: mode.tint)
            }
            Divider()
            HStack {
                telemetry("Room", icon: "thermometer", step: r?.ambient)
                Spacer()
                telemetry("Outlet", icon: "wind", step: r?.outlet)
            }
            if !client.demo, let last = client.lastStatus {
                TimelineView(.periodic(from: .now, by: 5)) { context in
                    if context.date.timeIntervalSince(last) >= 15 {
                        Label("Last known readings", systemImage: "clock")
                            .font(.caption2).foregroundStyle(.orange)
                    }
                }
            }
        }
        .padding(16)
        .background {
            RoundedRectangle(cornerRadius: 24)
                .fill(Color(white: 0.095))
                .overlay(alignment: .top) {
                    RoundedRectangle(cornerRadius: 24)
                        .fill(LinearGradient(colors: [mode.tint.opacity(mode == .off ? 0 : 0.09), .clear],
                                             startPoint: .top, endPoint: .bottom))
                }
                .overlay {
                    if casino {
                        RoundedRectangle(cornerRadius: 24)
                            .strokeBorder(Color.yellow.opacity(showJackpot ? 0.95 : 0.3), lineWidth: showJackpot ? 2 : 1)
                            .shadow(color: .orange.opacity(showJackpot ? 0.7 : 0), radius: 8)
                    }
                }
        }
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: mode)
        .animation(reduceMotion ? nil : .spring(duration: 0.35, bounce: 0.25), value: showJackpot)
    }

    private func telemetry(_ title: String, icon: String, step: Int?) -> some View {
        Label {
            VStack(alignment: .leading, spacing: 1) {
                Text(title).font(.caption2).foregroundStyle(.secondary)
                Text(step.map { temperature($0) } ?? "—")
                    .font(.subheadline.monospacedDigit().weight(.medium))
            }
        } icon: {
            Image(systemName: icon).font(.subheadline).foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
    }

    private func adjustment(_ icon: String, direction: Int, tint: Color) -> some View {
        Button {
            tapCount += 1
            client.adjustTarget(direction: direction, celsius: showCelsius, truncate: truncateFahrenheit)
        } label: {
            Image(systemName: icon)
                .font(.title2.weight(.semibold))
                .foregroundStyle(tint)
                .frame(width: 58, height: 58)
                .contentShape(Circle())
                .temperatureControlBackground()
        }
        .buttonStyle(.plain)
        .disabled(client.adjacentTarget(direction: direction, celsius: showCelsius,
                                        truncate: truncateFahrenheit) == nil)
        .accessibilityLabel(direction < 0 ? "Decrease target temperature" : "Increase target temperature")
    }

    private var modePanel: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Mode").font(.subheadline.weight(.semibold)).foregroundStyle(.secondary)
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 7), count: 3), spacing: 7) {
                ForEach([Mode.off, .cool, .heat, .extendedHeat, .dry, .turbo]) { mode in
                    let selected = client.reading?.mode == mode
                    Button {
                        tapCount += 1
                        run { try await client.setMode(mode) }
                    } label: {
                        HStack(spacing: 5) {
                            Image(systemName: mode.icon).font(.subheadline)
                            Text(mode.title).font(.caption.weight(.semibold)).lineLimit(1)
                        }
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .foregroundStyle(selected ? (mode == .off ? Color.white : mode.tint) : .secondary)
                        .background(selected ? mode.tint.opacity(0.2) : .white.opacity(0.055),
                                    in: RoundedRectangle(cornerRadius: 13))
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
            .disabled(client.controlsBusy)
            .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: client.reading?.mode)
        }
        .panel()
    }

    private func fanControl(_ reading: Reading) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                fanLabel(reading)
                Spacer()
                Text(reading.mode == .off ? "—" : "\(Int(fanDraft ?? Double(reading.fan)))%")
                    .monospacedDigit().font(.subheadline.weight(.medium))
            }
            Slider(value: Binding(
                get: { fanDraft ?? Double(reading.fan) },
                set: { fanDraft = $0 }
            ), in: 5...100, step: 5) { editing in
                if !editing, let draft = fanDraft {
                    run {
                        defer { fanDraft = nil }
                        try await client.setFan(Int(draft))
                    }
                }
            }
            .accessibilityLabel("Fan speed")
            .disabled(!reading.adjustable || client.sending)
        }
    }

    @ViewBuilder
    private func fanLabel(_ reading: Reading) -> some View {
        if #available(iOS 18.0, *) {
            Label("Fan speed", systemImage: "fan")
                .font(.subheadline.weight(.semibold))
                .symbolEffect(.rotate, options: .repeating.speed(max(0.25, Double(reading.fan) / 100)),
                              isActive: reading.mode != .off && reading.mode != .wait && !reduceMotion)
        } else {
            Label("Fan speed", systemImage: "fan").font(.subheadline.weight(.semibold))
        }
    }

    private func timerControl(_ reading: Reading) -> some View {
        HStack {
            TimelineView(.periodic(from: .now, by: 1)) { context in
                let last = client.lastStatus ?? context.date
                let elapsed = client.demo ? 0 : Int(max(0, context.date.timeIntervalSince(last)))
                let remaining = max(0, reading.seconds - elapsed)
                VStack(alignment: .leading, spacing: 3) {
                    Label("Timer", systemImage: "timer").font(.subheadline.weight(.semibold))
                    if reading.mode != .off, remaining > 0 {
                        Text(Duration.seconds(remaining).formatted(.time(pattern: .hourMinuteSecond)))
                            .font(.title3.monospacedDigit()).contentTransition(.numericText())
                        Text("\(elapsed >= 15 ? "Estimated end" : "Ends at") \(last.addingTimeInterval(Double(reading.seconds)), style: .time)")
                            .font(.caption2).foregroundStyle(.secondary)
                    } else {
                        Text("Not running").font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
            Spacer()
            Button("Change") {
                timerMinutes = min(max(1, (reading.seconds + 59) / 60), reading.maxMinutes)
                timer = true
            }
            .buttonStyle(.bordered)
            .disabled(reading.maxMinutes < 1 || reading.mode == .off || reading.mode == .wait || client.sending)
        }
    }

    private var memoryPanel: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("Memories").font(.subheadline.weight(.semibold)).foregroundStyle(.secondary)
                Spacer()
                Button { programs = true } label: {
                    Label("Programs", systemImage: "list.bullet.rectangle").font(.caption)
                }
            }
            HStack(spacing: 8) {
                ForEach(1...3, id: \.self) { slot in
                    let selected = client.selectedMemory == slot
                    Button {
                        tapCount += 1
                        run { try await client.recall(slot) }
                    } label: {
                        VStack(spacing: 2) {
                            Text("M\(slot)").font(.subheadline.weight(.semibold))
                            if let name = client.memoryNames[slot - 1] {
                                Text(name).font(.caption2).lineLimit(1)
                            }
                        }
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(selected ? Color.cyan.opacity(0.2) : .white.opacity(0.055),
                                    in: RoundedRectangle(cornerRadius: 13))
                        .foregroundStyle(selected ? Color.cyan : .primary)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
            .disabled(client.controlsBusy)
            .animation(reduceMotion ? nil : .easeInOut(duration: 0.2), value: client.selectedMemory)
        }
        .panel()
    }

    private func durationLabel(_ minutes: Int) -> String {
        let hours = minutes / 60, mins = minutes % 60
        if hours == 0 { return "\(mins) min" }
        if mins == 0 { return "\(hours) \(hours == 1 ? "hour" : "hours")" }
        return "\(hours) h \(mins) min"
    }

    private var timerSheet: some View {
        NavigationStack {
            Group {
              if let r = client.reading, r.maxMinutes > 0, r.mode != .off, r.mode != .wait {
                let maxMinutes = r.maxMinutes
                let hours = min(timerMinutes / 60, maxMinutes / 60)
                let minMinute = hours == 0 ? 1 : 0
                let maxMinute = min(59, maxMinutes - hours * 60)
                VStack(spacing: 16) {
                    Text(durationLabel(min(timerMinutes, maxMinutes)))
                        .font(.largeTitle.monospacedDigit().weight(.light))
                        .contentTransition(.numericText())
                    Text("Up to \(durationLabel(maxMinutes)) in \(r.mode.title.lowercased()) mode")
                        .font(.subheadline).foregroundStyle(.secondary)
                    HStack(spacing: 0) {
                        Picker("Hours", selection: Binding(
                            get: { hours },
                            set: { timerMinutes = max(1, min(maxMinutes, $0 * 60 + timerMinutes % 60)) }
                        )) {
                            ForEach(0...(maxMinutes / 60), id: \.self) { Text("\($0) h").tag($0) }
                        }
                        .pickerStyle(.wheel)
                        Picker("Minutes", selection: Binding(
                            get: { max(minMinute, min(maxMinute, timerMinutes % 60)) },
                            set: { timerMinutes = hours * 60 + $0 }
                        )) {
                            ForEach(minMinute...maxMinute, id: \.self) { Text("\($0) min").tag($0) }
                        }
                        .pickerStyle(.wheel)
                    }
                    .frame(height: 130)
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 90))], spacing: 8) {
                        ForEach([15, 30, 60, 120, 240, 480].filter { $0 <= maxMinutes }, id: \.self) { value in
                            Button(durationLabel(value)) { timerMinutes = value }
                                .buttonStyle(.bordered)
                        }
                    }
                    Text("Ends at \(Date().addingTimeInterval(Double(min(timerMinutes, maxMinutes) * 60)), style: .time)")
                        .font(.footnote).foregroundStyle(.secondary)
                    Button {
                        timer = false
                        run { try await client.setTimer(min(timerMinutes, maxMinutes)) }
                    } label: { Text("Set timer").frame(maxWidth: .infinity) }
                        .buttonStyle(.borderedProminent).controlSize(.large)
                }
                .padding()
              } else {
                  ContentUnavailableView("Timer unavailable", systemImage: "timer")
              }
            }
            .navigationTitle("Set timer")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { timer = false } }
            }
        }
        .presentationDetents([.large])
    }

    private var programsSheet: some View {
        NavigationStack {
            List {
                Section("Device memories") {
                    ForEach(1...3, id: \.self) { slot in
                        Button {
                            programs = false
                            run { try await client.recall(slot) }
                        } label: {
                            HStack {
                                Text("M\(slot)")
                                Spacer()
                                Text(client.memoryNames[slot - 1] ?? "").foregroundStyle(.secondary)
                                if client.selectedMemory == slot { Image(systemName: "checkmark") }
                            }
                        }
                    }
                }
                Section("Device Biorhythms") {
                    ForEach(1...3, id: \.self) { slot in
                        Button {
                            programs = false
                            run { try await client.startBiorhythm(slot) }
                        } label: {
                            HStack {
                                Text(client.biorhythmNames[slot - 1] ?? "Program \(slot)")
                                Spacer()
                                if client.selectedBiorhythm == slot { Image(systemName: "checkmark") }
                            }
                        }
                    }
                }
                Section {
                    Text("These programs run on your BedJet. Editing device memories and Biorhythms is not yet supported.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }
            .disabled(!client.ready || client.controlsBusy)
            .navigationTitle("Programs")
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { programs = false } }
            }
        }
    }

    private var settingsSheet: some View {
        NavigationStack {
            Form {
                if let error = client.errorMessage { errorBanner(error) }
                Section("Temperature") {
                    Toggle("Use Celsius", isOn: $showCelsius)
                    Toggle("Match remote Fahrenheit rounding", isOn: $truncateFahrenheit)
                        .disabled(showCelsius)
                }
                if casinoUnlocked {
                    Section("Extremely unnecessary features") {
                        Toggle("Casino Mode", isOn: $casinoMode)
                        Text("The house always heats. Cosmetic only — no changes to how your BedJet is controlled.")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                }
                Section("Device clock") {
                    Toggle("Sync automatically", isOn: $autoClockSync)
                    Button("Sync clock now") { run { try await client.syncClock() } }
                        .disabled(!client.ready || client.sending)
                    if let date = client.lastClockSync {
                        LabeledContent("Last update sent", value: date.formatted(date: .omitted, time: .shortened))
                    }
                    if let message = client.clockSyncMessage { Text(message).font(.caption).foregroundStyle(.secondary) }
                    Text("Uses your phone’s local time after connecting or returning to the app.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                Section("Device") {
                    if let r = client.reading, let enabled = r.ledEnabled {
                        Toggle("Device LEDs", isOn: Binding(get: { enabled }, set: { value in
                            run { try await client.setLed(value) }
                        }))
                        .disabled(client.sending)
                    }
                    if let r = client.reading, let muted = r.beepsMuted {
                        Toggle("Mute beeps", isOn: Binding(get: { muted }, set: { value in
                            run { try await client.setMuted(value) }
                        }))
                        .disabled(client.sending)
                    }
                    LabeledContent("Firmware", value: client.firmwareVersion ?? "Unavailable")
                    Button("Refresh device information") { run { try await client.refreshMetadata() } }
                        .disabled(!client.ready || client.sending)
                    Button("Manage BedJets") { settings = false; devices = true }
                    Button("Demo mode") { client.startDemo(); settings = false }
                }
                Section("Diagnostics") {
                    if !client.bluetoothDiagnostics.isEmpty {
                        Text(client.bluetoothDiagnostics).font(.caption.monospaced()).textSelection(.enabled)
                        ShareLink(item: client.bluetoothDiagnostics) { Label("Share Bluetooth diagnostics", systemImage: "square.and.arrow.up") }
                    }
                    if let r = client.reading {
                        LabeledContent("Raw target step", value: "\(r.target)")
                        LabeledContent("Exact °F", value: Temperature.shared.fahrenheit(step: Int32(r.target)).formatted())
                        LabeledContent("Raw temperature limits", value: "\(r.minTarget)–\(r.maxTarget)")
                    }
                    if !client.packetHex.isEmpty {
                        Text(client.packetHex).font(.caption.monospaced()).textSelection(.enabled)
                        ShareLink(item: client.packetHex) { Label("Share status packet", systemImage: "square.and.arrow.up") }
                    }
                }
                Section("About") {
                    Button {
                        guard !casinoUnlocked else { return }
                        versionTapCount += 1
                        if versionTapCount == 7 {
                            casinoUnlocked = true
                            versionTapCount = 0
                        }
                    } label: {
                        LabeledContent("Version", value: versionLabel)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    Text("BetterJet is an independent, unofficial app designed for compatibility with BedJet 3. We are not BedJet. Not affiliated with, endorsed by, or supported by BedJet.")
                    Text("GPL-3.0-only · Provided without warranty.")
                    Text("Copyright © 2026 BetterJet contributors")
                    Link("Source code and license", destination: URL(string: "https://github.com/Sidpatchy/BetterJet")!)
                }
            }
            .navigationTitle("Settings")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { settings = false } } }
        }
    }
}

private extension View {
    @ViewBuilder
    func temperatureControlBackground() -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            glassEffect(.regular.interactive(), in: .circle)
        } else {
            background(.white.opacity(0.08), in: Circle())
        }
        #else
        background(.white.opacity(0.08), in: Circle())
        #endif
    }

    func panel() -> some View {
        padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Color(white: 0.095), in: RoundedRectangle(cornerRadius: 20))
    }
}
