// SPDX-License-Identifier: GPL-3.0-only
import BedJetCore
import SwiftUI

@MainActor
struct Dashboard: View {
    @ObservedObject var client: BedJetClient
    @AppStorage("showCelsius") private var showCelsius = false
    @AppStorage("truncateFahrenheit") private var truncateFahrenheit = true
    @State private var settings = false
    @State private var timer = false
    @State private var timerMinutes = 60
    @State private var fanDraft: Double?

    private func temperature(_ step: Int) -> String {
        if showCelsius {
            return Temperature.shared.celsius(step: Int32(step)).formatted(.number.precision(.fractionLength(0...1))) + "°"
        }
        return "\(Temperature.shared.displayFahrenheit(step: Int32(step), truncate: truncateFahrenheit))°"
    }

    private func run(_ action: @escaping @MainActor () async throws -> Void) {
        Task {
            do { try await action() }
            catch { client.errorMessage = error.localizedDescription }
        }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 18) {
                    connectionCard
                    if client.ready {
                        temperatureCard
                        modeCard
                        if let reading = client.reading {
                            fanCard(reading)
                            timerCard(reading)
                            if !client.demo { memoryCard }
                        }
                    } else {
                        discoveryCard
                    }
                }
                .padding()
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
            }
            .background(Color.black)
            .navigationTitle("BetterJet")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { settings = true } label: { Image(systemName: "gearshape") }
                        .accessibilityLabel("Settings")
                }
            }
            .sheet(isPresented: $settings) { settingsSheet }
            .sheet(isPresented: $timer) { timerSheet }
            .alert("BedJet", isPresented: Binding(
                get: { client.errorMessage != nil },
                set: { if !$0 { client.errorMessage = nil } }
            )) {
                Button("OK", role: .cancel) { client.errorMessage = nil }
            } message: {
                Text(client.errorMessage ?? "")
            }
        }
        .tint(.cyan)
    }

    private var connectionCard: some View {
        HStack {
            Circle().fill(client.ready ? Color.green : Color.orange).frame(width: 9, height: 9)
            VStack(alignment: .leading, spacing: 4) {
                Text(client.deviceName).font(.headline)
                Text(client.connection).font(.caption).foregroundStyle(.secondary)
                if client.ready, !client.demo, let last = client.lastStatus {
                    TimelineView(.periodic(from: last, by: 5)) { context in
                        if context.date.timeIntervalSince(last) >= 15 {
                            Text("Last known device status")
                                .font(.caption2).foregroundStyle(.orange)
                        }
                    }
                }
            }
            Spacer()
            if client.sending { ProgressView().accessibilityLabel("Waiting for device confirmation") }
            if client.ready {
                Button("Disconnect") { client.disconnect() }
                    .font(.caption)
                    .disabled(client.sending)
            }
        }
        .panel()
    }

    private var discoveryCard: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Connect to your BedJet").font(.title2.bold())
            Text("Nearby BedJet 3 units connect directly over Bluetooth. Disconnect the official app if it is already connected.")
                .foregroundStyle(.secondary)
            ForEach(client.devices) { device in
                Button {
                    client.select(device.id)
                } label: {
                    HStack {
                        Label(device.name, systemImage: "sensor")
                        Spacer()
                        Image(systemName: "chevron.right")
                    }
                }
                .buttonStyle(.bordered)
            }
            Button("Scan for devices") { client.scan() }
                .buttonStyle(.borderedProminent)
            Button("Try demo mode") { client.startDemo() }
                .buttonStyle(.bordered)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .panel()
    }

    private var temperatureCard: some View {
        let r = client.reading
        return VStack(spacing: 12) {
            Label(r?.mode.title ?? "Awaiting status", systemImage: r?.mode.icon ?? "antenna.radiowaves.left.and.right")
                .font(.headline)
                .foregroundStyle(r?.mode.tint ?? .secondary)
            HStack(spacing: 16) {
                adjustment("minus", label: "Decrease target temperature") {
                    guard let r else { return }
                    run { try await client.setTarget(r.target - 1) }
                }
                .disabled(client.sending || r?.adjustable != true || (r?.target ?? 0) <= (r?.minTarget ?? 0))
                VStack(spacing: 4) {
                    Text(r.map { temperature($0.target) } ?? "—")
                        .font(.system(size: 68, weight: .light, design: .rounded))
                        .monospacedDigit()
                        .minimumScaleFactor(0.6)
                        .accessibilityLabel("Target temperature")
                        .accessibilityValue(r.map { temperature($0.target) } ?? "Unknown")
                    Text("TARGET · °\(showCelsius ? "C" : "F")")
                        .font(.caption.weight(.semibold)).tracking(1.6).foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity)
                adjustment("plus", label: "Increase target temperature") {
                    guard let r else { return }
                    run { try await client.setTarget(r.target + 1) }
                }
                .disabled(client.sending || r?.adjustable != true || (r?.target ?? 0) >= (r?.maxTarget ?? 0))
            }
            if let r {
                HStack {
                    Label("Room \(temperature(r.ambient))", systemImage: "thermometer")
                    Spacer()
                    Label("Outlet \(temperature(r.outlet))", systemImage: "wind")
                }
                .font(.subheadline)
                .foregroundStyle(.secondary)
            } else {
                Text("The device may be idle. Select a mode to start it.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }
        .panel()
    }

    private func adjustment(_ icon: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.title2.weight(.semibold))
                .frame(width: 56, height: 56)
                .temperatureControlBackground()
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }

    private var modeCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Mode").font(.headline)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 95), spacing: 8)], spacing: 8) {
                ForEach([Mode.off, .cool, .heat, .extendedHeat, .dry, .turbo]) { mode in
                    let selected = client.reading?.mode == mode
                    Button {
                        run { try await client.setMode(mode) }
                    } label: {
                        VStack(spacing: 8) {
                            Image(systemName: mode.icon).font(.title2)
                            Text(mode.title).font(.caption.weight(.medium))
                        }
                        .frame(maxWidth: .infinity, minHeight: 68)
                        .foregroundStyle(selected ? mode.tint : .primary)
                        .background(selected ? mode.tint.opacity(0.18) : .white.opacity(0.06),
                                    in: RoundedRectangle(cornerRadius: 12))
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }
            .disabled(client.sending)
        }
        .panel()
    }

    private func fanCard(_ reading: Reading) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Label("Fan speed", systemImage: "fan").font(.headline)
                Spacer()
                Text("\(Int(fanDraft ?? Double(reading.fan)))%").monospacedDigit()
            }
            Slider(value: Binding(
                get: { fanDraft ?? Double(reading.fan) },
                set: { fanDraft = $0 }
            ), in: 5...100, step: 5) { editing in
                if !editing, let draft = fanDraft {
                    fanDraft = nil
                    run { try await client.setFan(Int(draft)) }
                }
            }
            .accessibilityLabel("Fan speed")
            .disabled(!reading.adjustable || client.sending)
        }
        .panel()
    }

    private func timerCard(_ reading: Reading) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 6) {
                Label("Time remaining", systemImage: "timer").font(.headline)
                Text(Duration.seconds(reading.seconds).formatted(.time(pattern: .hourMinuteSecond)))
                    .font(.title2.monospacedDigit())
            }
            Spacer()
            Button("Change") {
                timerMinutes = min(max(1, (reading.seconds + 59) / 60), reading.maxMinutes)
                timer = true
            }
            .buttonStyle(.bordered)
            .disabled(reading.maxMinutes < 1 || reading.mode == .off || reading.mode == .wait || client.sending)
        }
        .panel()
    }

    private var memoryCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Device memories").font(.headline)
            HStack {
                ForEach(1...3, id: \.self) { slot in
                    Button("M\(slot)") {
                        run {
                            try await client.recall(slot)
                            client.errorMessage = "Memory \(slot) command sent. Check the BedJet to confirm its program."
                        }
                    }
                    .buttonStyle(.bordered)
                    .frame(maxWidth: .infinity)
                }
            }
            .disabled(client.sending)
        }
        .panel()
    }

    private var timerSheet: some View {
        NavigationStack {
            Form {
                if let r = client.reading, r.maxMinutes > 0 {
                    Stepper(value: $timerMinutes, in: 1...r.maxMinutes) {
                        Text("\(timerMinutes / 60) h \(timerMinutes % 60) min")
                    }
                    Text("Maximum for this mode: \(r.maxMinutes) minutes.")
                        .foregroundStyle(.secondary)
                    Button("Set timer") {
                        timer = false
                        run { try await client.setTimer(timerMinutes) }
                    }
                }
            }
            .navigationTitle("Runtime")
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { timer = false } } }
            .presentationDetents([.medium])
        }
    }

    private var settingsSheet: some View {
        NavigationStack {
            Form {
                Section("Temperature") {
                    Toggle("Use Celsius", isOn: $showCelsius)
                    Toggle("Truncate Fahrenheit", isOn: $truncateFahrenheit)
                        .disabled(showCelsius)
                    Text("Truncation is a provisional remote-matching setting. Compare with your physical remote.")
                        .font(.footnote)
                }
                Section("Device") {
                    Button("Find another BedJet") { client.scan(); settings = false }
                    Button("Demo mode") { client.startDemo(); settings = false }
                }
                .disabled(client.sending)
                Section("Diagnostics") {
                    if !client.bluetoothDiagnostics.isEmpty {
                        Text(client.bluetoothDiagnostics)
                            .font(.caption.monospaced())
                            .textSelection(.enabled)
                        ShareLink(item: client.bluetoothDiagnostics) {
                            Label("Share Bluetooth diagnostics", systemImage: "square.and.arrow.up")
                        }
                    }
                    if let r = client.reading {
                        LabeledContent("Raw target step", value: "\(r.target)")
                        LabeledContent("Exact °F", value: Temperature.shared.fahrenheit(step: Int32(r.target)).formatted())
                    }
                    if !client.packetHex.isEmpty {
                        Text(client.packetHex).font(.caption.monospaced()).textSelection(.enabled)
                        ShareLink(item: client.packetHex) { Label("Share status packet", systemImage: "square.and.arrow.up") }
                    }
                }
                Section("About") {
                    Text("BetterJet is an independent, unofficial app designed for compatibility with BedJet 3. We are not BedJet. Not affiliated with, endorsed by, or supported by BedJet.")
                    Text("GPL-3.0-only · Provided without warranty.")
                    Text("Copyright © 2026 BetterJet contributors")
                    Link("Source code and license", destination: URL(string: "https://github.com/Sidpatchy/BedJetAppThatDoesn-tSuck")!)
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
        padding(18)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Color(white: 0.095), in: RoundedRectangle(cornerRadius: 22))
    }
}
