// SPDX-License-Identifier: GPL-3.0-only
import SwiftUI

@MainActor
struct DevicePicker: View {
    @ObservedObject var client: BedJetClient
    @Environment(\.dismiss) private var dismiss
    @State private var selected: UUID?
    @State private var renameID: UUID?
    @State private var rename = false
    @State private var name = ""

    var body: some View {
        NavigationStack {
            List {
                if !client.rememberedDevices.isEmpty {
                    Section("My BedJets") {
                        ForEach(client.rememberedDevices) { device in
                            row(device.id, name: device.name, remembered: true)
                                .swipeActions {
                                    Button("Forget", role: .destructive) { client.forgetDevice(device.id) }
                                    Button("Rename") {
                                        name = device.name
                                        renameID = device.id
                                        rename = true
                                    }
                                    .tint(.gray)
                                }
                        }
                    }
                }
                Section {
                    let nearby = client.devices.filter { device in
                        !client.rememberedDevices.contains { $0.id == device.id }
                    }
                    ForEach(nearby) { device in
                        row(device.id, name: device.name, remembered: false)
                    }
                    if nearby.isEmpty {
                        HStack(spacing: 12) {
                            if client.scanning { ProgressView() }
                            else { Image(systemName: "magnifyingglass") }
                            Text(client.scanning ? "Looking for nearby BedJets…" : "No new devices found")
                                .font(.subheadline).foregroundStyle(.secondary)
                        }
                    }
                    Button("Scan again") { client.beginPickerScan() }
                } header: {
                    Text("Nearby")
                } footer: {
                    Text("Keep your BedJet powered on and close to your phone. Close the official app if it is connected.")
                }
                if let selected, !client.ready, client.activeDeviceID == nil {
                    Section {
                        Label(client.connection, systemImage: "exclamationmark.circle")
                            .foregroundStyle(.orange)
                        Button("Try again") { client.select(selected) }
                    }
                }
                Section {
                    if client.ready {
                        Button("Disconnect", role: .destructive) { client.disconnect() }
                    }
                    Button("Explore demo mode") { client.startDemo(); dismiss() }
                }
            }
            .navigationTitle("BedJets")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .task { client.beginPickerScan() }
            .onDisappear { client.endPickerScan() }
            .onChange(of: client.ready) { _, ready in
                if ready, selected == client.activeDeviceID { dismiss() }
            }
            .alert("Rename BedJet", isPresented: $rename) {
                TextField("Device name", text: $name)
                Button("Save") {
                    if let id = renameID { client.renameDevice(id, name: name) }
                }
                Button("Cancel", role: .cancel) {}
            }
        }
    }

    private func row(_ id: UUID, name: String, remembered: Bool) -> some View {
        Button {
            if client.ready, client.activeDeviceID == id { dismiss(); return }
            selected = id
            client.select(id)
        } label: {
            HStack(spacing: 12) {
                Image(systemName: "bed.double.fill")
                    .font(.title3).foregroundStyle(.cyan)
                    .frame(width: 38, height: 38)
                    .background(Color.cyan.opacity(0.12), in: RoundedRectangle(cornerRadius: 10))
                VStack(alignment: .leading, spacing: 2) {
                    Text(name).foregroundStyle(.primary)
                    Text(client.activeDeviceID == id ? client.connection : (remembered ? "Saved device" : "Nearby BedJet"))
                        .font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                if client.activeDeviceID == id {
                    if client.ready { Image(systemName: "checkmark.circle.fill").foregroundStyle(.green) }
                    else { ProgressView() }
                } else { Image(systemName: "chevron.right").font(.caption).foregroundStyle(.tertiary) }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(client.sending || (client.activeDeviceID != nil && !client.ready))
    }
}
