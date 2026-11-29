// SPDX-License-Identifier: GPL-3.0-only
import BedJetCore
import CoreBluetooth
import SwiftUI

enum Mode: Int32, CaseIterable, Identifiable {
    case off = 0, heat, turbo, extendedHeat, cool, dry, wait
    var id: Int32 { rawValue }
    var title: String {
        switch self {
        case .off: "Off"
        case .heat: "Heat"
        case .turbo: "Turbo"
        case .extendedHeat: "Extended"
        case .cool: "Cool"
        case .dry: "Dry"
        case .wait: "Waiting"
        }
    }
    var icon: String {
        switch self {
        case .off: "power"
        case .heat: "flame"
        case .turbo: "bolt.fill"
        case .extendedHeat: "moon.stars"
        case .cool: "snowflake"
        case .dry: "wind"
        case .wait: "clock"
        }
    }
    var tint: Color {
        switch self {
        case .heat, .extendedHeat: .orange
        case .turbo: .red
        case .cool, .dry: .cyan
        default: .secondary
        }
    }
}

struct Reading: Equatable {
    var mode: Mode
    var target: Int
    var outlet: Int
    var ambient: Int
    var fan: Int
    var seconds: Int
    var maxMinutes: Int
    var minTarget: Int
    var maxTarget: Int
    var ledEnabled: Bool?
    var beepsMuted: Bool?
    var bioStep: Int?
    var notification: Int?

    init(status: BedJetStatus) {
        mode = Mode(rawValue: status.modeCode) ?? .off
        target = Int(status.targetStep)
        outlet = Int(status.outletStep)
        ambient = Int(status.ambientStep)
        fan = Int(status.fanPercent)
        seconds = Int(status.remainingSeconds)
        maxMinutes = Int(status.maxRuntimeMinutes)
        minTarget = Int(status.minTargetStep)
        maxTarget = Int(status.maxTargetStep)
        ledEnabled = status.ledEnabled?.boolValue
        beepsMuted = status.beepsMuted?.boolValue
        bioStep = status.bioSequenceStep.map { Int($0.intValue) }
        notification = status.notificationCode.map { Int($0.intValue) }
    }

    var adjustable: Bool { [.heat, .extendedHeat, .cool, .dry].contains(mode) }
}

struct NearbyDevice: Identifiable {
    let id: UUID
    let name: String
}

struct SavedDevice: Identifiable, Codable {
    let id: UUID
    var name: String
}

enum ControlError: LocalizedError {
    case unavailable, invalid, busy, unconfirmed, noSavedDevice
    var errorDescription: String? {
        switch self {
        case .unavailable: "BedJet is not connected or Bluetooth is unavailable."
        case .invalid: "That setting is not available in the current mode."
        case .busy: "Another command is in progress."
        case .unconfirmed: "BedJet did not confirm the change. Check the device before trying again."
        case .noSavedDevice: "Connect to a BedJet in BetterJet first."
        }
    }
}

private extension Data {
    var kotlinBytes: KotlinByteArray {
        let result = KotlinByteArray(size: Int32(count))
        for (index, byte) in enumerated() {
            result.set(index: Int32(index), value: Int8(bitPattern: byte))
        }
        return result
    }
    init(kotlinBytes: KotlinByteArray) {
        self.init((0..<kotlinBytes.size).map { UInt8(bitPattern: kotlinBytes.get(index: $0)) })
    }
}

@MainActor
final class BedJetClient: NSObject, ObservableObject {
    static let shared = BedJetClient()
    private let session = BedJetSession()
    private let wire = BedJetProtocol.shared
    private let temperatureQueue = TemperatureQueue()
    private var targetTask: Task<Void, Never>?
    private var cancellingTargets = false
    private var setupTask: Task<Void, Never>?
    private var metadataFailedIDs = Set<UUID>()
    private var manualDiscovery = false
    private lazy var central = CBCentralManager(delegate: self, queue: nil)
    private var peripheral: CBPeripheral?
    private var command: CBCharacteristic?
    private var statusCharacteristic: CBCharacteristic?
    private var biodataCharacteristic: CBCharacteristic?
    private var metadataResponse: Data?
    private var awaitingMetadata = false
    private var awaitingWriteResponse = false
    private var writeResponse: Result<Void, Error>?
    private var candidates: [UUID: CBPeripheral] = [:]
    private var continuationDeadline: Date?
    private var connectTimeout: Task<Void, Never>?
    private var reconnectTask: Task<Void, Never>?
    private var revision = 0
    private var connectionGeneration = 0
    @Published private(set) var lastStatus: Date?
    private let preferenceKey = "savedBedJetID"

    @Published private(set) var devices: [NearbyDevice] = []
    @Published private(set) var rememberedDevices: [SavedDevice] =
        UserDefaults.standard.data(forKey: "rememberedBedJets")
            .flatMap { try? JSONDecoder().decode([SavedDevice].self, from: $0) } ?? []
    @Published private(set) var activeDeviceID: UUID?
    @Published private(set) var scanning = false
    @Published private(set) var reading: Reading?
    @Published private(set) var ready = false
    @Published private(set) var connection = "Not connected"
    @Published private(set) var deviceName = "BedJet"
    @Published private(set) var sending = false
    @Published private(set) var demo = false
    @Published private(set) var packetHex = ""
    @Published private(set) var bluetoothDiagnostics = ""
    @Published private(set) var pendingTarget: Int?
    @Published private(set) var targetConfirmationCount = 0
    @Published private(set) var selectedMemory: Int?
    @Published private(set) var selectedBiorhythm: Int?
    @Published private(set) var memoryNames: [String?] = [nil, nil, nil]
    @Published private(set) var biorhythmNames: [String?] = [nil, nil, nil]
    @Published private(set) var firmwareVersion: String?
    @Published private(set) var lastClockSync: Date?
    @Published private(set) var clockSyncMessage: String?
    @Published var errorMessage: String?

    private var savedID: UUID? {
        UserDefaults.standard.string(forKey: preferenceKey).flatMap(UUID.init(uuidString:))
    }

    var temperatureControlsEnabled: Bool {
        ready && reading?.adjustable == true && !cancellingTargets && (!sending || targetTask != nil)
    }
    var controlsBusy: Bool { sending && targetTask == nil }

    func start() {
        guard !demo else { return }
        _ = central
        if central.state == .poweredOn, peripheral == nil, !central.isScanning { discoverSavedOrScan() }
    }

    func foreground() {
        guard !demo else { return }
        if !ready { start() }
        else if UserDefaults.standard.object(forKey: "autoClockSync") as? Bool ?? true,
                lastClockSync.map({ Date().timeIntervalSince($0) > 300 }) ?? true {
            scheduleSetup(includeMetadata: false)
        }
    }

    private func discoverSavedOrScan() {
        if let id = savedID, let known = central.retrievePeripherals(withIdentifiers: [id]).first {
            connect(known)
        } else {
            scan()
        }
    }

    func scan() {
        startDiscovery()
    }

    func beginPickerScan() {
        manualDiscovery = true
        startDiscovery()
    }

    func endPickerScan() {
        manualDiscovery = false
        central.stopScan()
        scanning = false
    }

    private func startDiscovery() {
        guard central.state == .poweredOn else {
            if !ready { connection = "Bluetooth unavailable" }
            return
        }
        devices = []
        candidates = [:]
        if !ready, peripheral == nil { connection = "Looking for BedJets…" }
        scanning = true
        // Some firmware versions may advertise the name but not the service UUID.
        central.scanForPeripherals(withServices: nil)
    }

    func select(_ id: UUID) {
        if activeDeviceID == id, ready { endPickerScan(); return }
        guard let candidate = candidates[id] ?? central.retrievePeripherals(withIdentifiers: [id]).first else {
            connection = "Device not found"
            return
        }
        demo = false
        manualDiscovery = false
        connect(candidate)
    }

    private func storeDevices() {
        if let data = try? JSONEncoder().encode(rememberedDevices) {
            UserDefaults.standard.set(data, forKey: "rememberedBedJets")
        }
    }

    func renameDevice(_ id: UUID, name: String) {
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, let index = rememberedDevices.firstIndex(where: { $0.id == id }) else { return }
        rememberedDevices[index].name = name
        if activeDeviceID == id { deviceName = name }
        storeDevices()
    }

    func forgetDevice(_ id: UUID) {
        if activeDeviceID == id { disconnect() }
        rememberedDevices.removeAll { $0.id == id }
        if savedID == id { UserDefaults.standard.removeObject(forKey: preferenceKey) }
        storeDevices()
    }

    private func connect(_ candidate: CBPeripheral) {
        central.stopScan()
        scanning = false
        if peripheral != nil { stopConnection() }
        peripheral = candidate
        activeDeviceID = candidate.identifier
        bluetoothDiagnostics = ""
        deviceName = rememberedDevices.first(where: { $0.id == candidate.identifier })?.name ?? candidate.name ?? "BedJet"
        connection = "Connecting…"
        candidate.delegate = self
        central.connect(candidate)
        connectTimeout = Task { [weak self, weak candidate] in
            try? await Task.sleep(for: .seconds(12))
            guard !Task.isCancelled, let self, let candidate,
                  self.peripheral === candidate, !self.ready else { return }
            self.stopConnection()
            self.connection = "Connection timed out"
        }
    }

    private func clearSession() {
        connectionGeneration += 1
        cancelTargetQueue()
        targetTask?.cancel()
        setupTask?.cancel()
        ready = false
        activeDeviceID = nil
        command = nil
        statusCharacteristic = nil
        biodataCharacteristic = nil
        awaitingMetadata = false
        metadataResponse = nil
        awaitingWriteResponse = false
        writeResponse = nil
        continuationDeadline = nil
        lastStatus = nil
        session.reset()
        reading = nil
        packetHex = ""
        selectedMemory = nil
        selectedBiorhythm = nil
        memoryNames = [nil, nil, nil]
        biorhythmNames = [nil, nil, nil]
        firmwareVersion = nil
        lastClockSync = nil
        clockSyncMessage = nil
    }

    private func stopConnection() {
        reconnectTask?.cancel()
        connectTimeout?.cancel()
        central.stopScan()
        scanning = false
        if let peripheral { central.cancelPeripheralConnection(peripheral) }
        peripheral = nil
        clearSession()
    }

    func disconnect() {
        stopConnection()
        demo = false
        connection = "Disconnected"
    }

    func startDemo() {
        stopConnection()
        demo = true
        deviceName = "Demo BedJet"
        connection = "Simulation · no hardware"
        ready = true
        simulate(mode: .heat, target: 52, fan: 35, seconds: 7200)
        memoryNames = ["Sleep", "Warm up", "Cool down"]
        biorhythmNames = ["Night", nil, nil]
        firmwareVersion = "Demo"
    }

    private func simulate(mode: Mode, target: Int, fan: Int, seconds: Int,
                          led: Bool? = nil, muted: Bool? = nil) {
        let maximum = mode == .turbo ? 10 : mode == .heat ? 240 : 600
        let seconds = mode == .off ? 0 : min(seconds, maximum * 60)
        var packet: [UInt8] = [
            0, 0x56, 32, 1, UInt8(seconds / 3600), UInt8(seconds / 60 % 60),
            UInt8(seconds % 60), 51, UInt8(target), UInt8(mode.rawValue),
            UInt8(fan / 5 - 1), UInt8(maximum / 60), UInt8(maximum % 60),
            38, 86, 0, 0, 44, 0, 0
        ] + Array(repeating: 0, count: 12)
        packet[27] = ((led ?? reading?.ledEnabled ?? true) ? 0x10 : 0) |
            ((muted ?? reading?.beepsMuted ?? false) ? 1 : 0)
        _ = session.receive(bytes: Data(packet).kotlinBytes)
        publishStatus()
    }

    private func publishStatus() {
        guard let status = session.status else { return }
        let next = Reading(status: status)
        if let previous = reading, previous.mode != next.mode {
            cancelTargetQueue()
            if next.mode == .off {
                selectedMemory = nil
                selectedBiorhythm = nil
            }
        }
        reading = next
        lastStatus = Date()
        revision += 1
    }

    private func write(_ packet: KotlinByteArray?, requireResponse: Bool = false) async throws {
        guard let packet else { throw ControlError.invalid }
        guard ready else { throw ControlError.unavailable }
        if demo { return }
        guard let peripheral, let command else { throw ControlError.unavailable }
        let data = Data(kotlinBytes: packet)
        let deadline = Date().addingTimeInterval(3)
        if command.properties.contains(.writeWithoutResponse), !requireResponse {
            while !peripheral.canSendWriteWithoutResponse {
                guard ready, self.peripheral === peripheral, Date() < deadline else {
                    throw ControlError.unavailable
                }
                try await Task.sleep(for: .milliseconds(50))
            }
            try Task.checkCancellation()
            guard ready, self.peripheral === peripheral else { throw ControlError.unavailable }
            peripheral.writeValue(data, for: command, type: .withoutResponse)
        } else if command.properties.contains(.write) {
            try Task.checkCancellation()
            guard !awaitingWriteResponse else { throw ControlError.busy }
            awaitingWriteResponse = true
            writeResponse = nil
            defer {
                awaitingWriteResponse = false
                writeResponse = nil
            }
            peripheral.writeValue(data, for: command, type: .withResponse)
            do {
                while writeResponse == nil {
                    guard ready, self.peripheral === peripheral, Date() < deadline else {
                        throw ControlError.unconfirmed
                    }
                    try await Task.sleep(for: .milliseconds(50))
                }
                try writeResponse?.get()
            } catch {
                // If the acknowledgement never arrived, disconnect so a late
                // callback cannot be mistaken for a subsequent command's result.
                if writeResponse == nil, self.peripheral === peripheral {
                    stopConnection()
                    connection = "Command acknowledgement interrupted"
                }
                throw error
            }
        } else {
            throw ControlError.unavailable
        }
    }

    private func perform(_ packet: KotlinByteArray?, matches: (Reading) -> Bool,
                         simulateChange: () -> Void) async throws {
        guard !sending else { throw ControlError.busy }
        sending = true
        defer { sending = false }
        let before = revision
        let generation = connectionGeneration
        try await write(packet)
        if demo { simulateChange(); return }
        let deadline = Date().addingTimeInterval(6)
        while ready && connectionGeneration == generation && Date() < deadline {
            if revision > before, let reading, matches(reading) { return }
            try await Task.sleep(for: .milliseconds(100))
        }
        throw ControlError.unconfirmed
    }

    func adjacentTarget(direction: Int, celsius: Bool, truncate: Bool) -> Int? {
        guard temperatureControlsEnabled, let r = reading else { return nil }
        return Temperature.shared.adjacentStep(
            step: Int32(pendingTarget ?? r.target), direction: Int32(direction),
            minimum: Int32(r.minTarget), maximum: Int32(r.maxTarget),
            celsius: celsius, truncate: truncate
        ).map { Int($0.intValue) }
    }

    func adjustTarget(direction: Int, celsius: Bool, truncate: Bool) {
        guard let step = adjacentTarget(direction: direction, celsius: celsius, truncate: truncate),
              let mode = reading?.mode else { return }
        if !demo, (try? requireRecentStatus()) == nil {
            errorMessage = ControlError.unavailable.localizedDescription
            return
        }
        selectedMemory = nil
        selectedBiorhythm = nil
        temperatureQueue.request(step: Int32(step))
        pendingTarget = step
        guard targetTask == nil else { return }
        let generation = connectionGeneration
        targetTask = Task { [weak self] in
            await self?.drainTargets(mode: mode, generation: generation)
        }
    }

    private func cancelTargetQueue() {
        temperatureQueue.cancel()
        pendingTarget = nil
    }

    private func finishTargetQueue() async {
        cancellingTargets = true
        defer { cancellingTargets = false }
        cancelTargetQueue()
        if let task = targetTask { await task.value }
    }

    private func drainTargets(mode: Mode, generation: Int) async {
        guard !sending else {
            cancelTargetQueue()
            targetTask = nil
            return
        }
        sending = true
        defer {
            cancelTargetQueue()
            targetTask = nil
            sending = false
        }
        do {
            while ready, connectionGeneration == generation, reading?.mode == mode,
                  temperatureQueue.desiredStep != nil {
                // Coalesce rapid taps into the newest absolute target.
                try await Task.sleep(for: .milliseconds(120))
                guard connectionGeneration == generation, reading?.mode == mode,
                      temperatureQueue.desiredStep != nil else { return }
                guard let step = temperatureQueue.takeAttempt().map({ Int($0.intValue) }) else {
                    throw ControlError.unconfirmed
                }
                if !demo { try requireRecentStatus() }
                let before = revision
                try await write(session.targetCommand(step: Int32(step)))
                if demo, let r = reading {
                    simulate(mode: r.mode, target: step, fan: r.fan, seconds: r.seconds)
                }
                let until = Date().addingTimeInterval(1.5)
                while ready, connectionGeneration == generation, reading?.mode == mode,
                      temperatureQueue.desiredStep != nil, Date() < until {
                    if revision > before, reading?.target == step {
                        if temperatureQueue.confirm(step: Int32(step)) {
                            pendingTarget = nil
                            targetConfirmationCount += 1
                        }
                        break
                    }
                    try await Task.sleep(for: .milliseconds(50))
                }
                // On timeout only the latest requested target is retried,
                // and the shared queue limits attempts for that target.
            }
        } catch is CancellationError {
            // Disconnect or device switch; never replay pending heat commands.
        } catch {
            if connectionGeneration == generation, temperatureQueue.desiredStep != nil {
                errorMessage = error.localizedDescription
            }
        }
    }

    func setMode(_ mode: Mode) async throws {
        await finishTargetQueue()
        selectedMemory = nil
        selectedBiorhythm = nil
        try await perform(wire.modeCommand(modeCode: mode.rawValue), matches: { $0.mode == mode }) {
            simulate(mode: mode, target: reading?.target ?? 52, fan: reading?.fan ?? 35,
                     seconds: 7200)
        }
    }

    private func requireRecentStatus() throws {
        guard let lastStatus, Date().timeIntervalSince(lastStatus) < 15 else {
            throw ControlError.unavailable
        }
    }

    func setTarget(_ step: Int) async throws {
        await finishTargetQueue()
        if !demo { try requireRecentStatus() }
        selectedMemory = nil
        selectedBiorhythm = nil
        try await perform(session.targetCommand(step: Int32(clamping: step)), matches: { $0.target == step }) {
            if let r = reading { simulate(mode: r.mode, target: step, fan: r.fan, seconds: r.seconds) }
        }
    }

    func setFahrenheit(_ degrees: Int) async throws {
        _ = try await recentReading()
        let truncate = UserDefaults.standard.object(forKey: "truncateFahrenheit") as? Bool ?? true
        guard let step = session.stepForFahrenheit(degrees: Int32(clamping: degrees), truncate: truncate) else {
            throw ControlError.invalid
        }
        try await setTarget(Int(step.intValue))
    }

    func setFan(_ percent: Int) async throws {
        if !demo { try requireRecentStatus() }
        selectedMemory = nil
        selectedBiorhythm = nil
        try await perform(session.fanCommand(percent: Int32(clamping: percent)), matches: { $0.fan == percent }) {
            if let r = reading { simulate(mode: r.mode, target: r.target, fan: percent, seconds: r.seconds) }
        }
    }

    func setTimer(_ minutes: Int) async throws {
        if !demo { try requireRecentStatus() }
        selectedMemory = nil
        selectedBiorhythm = nil
        try await perform(session.timerCommand(minutes: Int32(clamping: minutes)), matches: {
            abs($0.seconds - minutes * 60) <= 10
        }) {
            if let r = reading { simulate(mode: r.mode, target: r.target, fan: r.fan, seconds: minutes * 60) }
        }
    }

    func recall(_ slot: Int) async throws {
        guard let packet = wire.memoryCommand(slot: Int32(clamping: slot)) else { throw ControlError.invalid }
        try await activatePreset(slot: slot, packet: packet, biorhythm: false)
    }

    func startBiorhythm(_ slot: Int) async throws {
        guard let packet = wire.biorhythmCommand(slot: Int32(clamping: slot)) else { throw ControlError.invalid }
        try await activatePreset(slot: slot, packet: packet, biorhythm: true)
    }

    private func activatePreset(slot: Int, packet: KotlinByteArray, biorhythm: Bool) async throws {
        await finishTargetQueue()
        guard !sending else { throw ControlError.busy }
        sending = true
        defer { sending = false }
        try await sendClock()
        try await write(packet)
        if demo { simulate(mode: .heat, target: 50 + slot, fan: 25 + 5 * slot, seconds: 3600) }
        selectedMemory = biorhythm ? nil : slot
        selectedBiorhythm = biorhythm ? slot : nil
    }

    private func sendClock() async throws {
        let now = Calendar.current.dateComponents([.hour, .minute], from: Date())
        try await write(session.clockCommand(hour: Int32(now.hour ?? 0), minute: Int32(now.minute ?? 0)),
                        requireResponse: command?.properties.contains(.write) == true)
        lastClockSync = Date()
        clockSyncMessage = "Clock update sent"
    }

    func syncClock() async throws {
        guard !sending else { throw ControlError.busy }
        sending = true
        defer { sending = false }
        do { try await sendClock() }
        catch {
            clockSyncMessage = "Clock update failed"
            throw error
        }
    }

    func setLed(_ enabled: Bool) async throws {
        try await perform(wire.ledCommand(enabled: enabled), matches: { $0.ledEnabled == enabled }) {
            if let r = reading {
                simulate(mode: r.mode, target: r.target, fan: r.fan, seconds: r.seconds, led: enabled)
            }
        }
    }

    func setMuted(_ muted: Bool) async throws {
        try await perform(wire.muteCommand(muted: muted), matches: { $0.beepsMuted == muted }) {
            if let r = reading {
                simulate(mode: r.mode, target: r.target, fan: r.fan, seconds: r.seconds, muted: muted)
            }
        }
    }

    private func scheduleSetup(includeMetadata: Bool) {
        guard setupTask == nil, ready, !demo else { return }
        let generation = connectionGeneration
        setupTask = Task { [weak self] in
            guard let self else { return }
            defer { self.setupTask = nil }
            let until = Date().addingTimeInterval(5)
            while (self.sending || self.targetTask != nil), !Task.isCancelled, Date() < until {
                try? await Task.sleep(for: .milliseconds(100))
            }
            guard !Task.isCancelled, self.ready, self.connectionGeneration == generation,
                  !self.sending, self.targetTask == nil else { return }
            if UserDefaults.standard.object(forKey: "autoClockSync") as? Bool ?? true {
                try? await self.syncClock()
            }
            if includeMetadata, !Task.isCancelled, self.connectionGeneration == generation,
               let id = self.activeDeviceID, !self.metadataFailedIDs.contains(id) {
                do { try await self.refreshMetadata() }
                catch { self.metadataFailedIDs.insert(id) }
            }
        }
    }

    func refreshMetadata() async throws {
        if demo {
            firmwareVersion = "Demo"
            memoryNames = ["Sleep", "Warm up", "Cool down"]
            biorhythmNames = ["Night", nil, nil]
            return
        }
        guard ready, command?.properties.contains(.write) == true,
              let biodataCharacteristic, biodataCharacteristic.properties.contains(.read) else {
            throw ControlError.unavailable
        }
        let generation = connectionGeneration
        // Release the command lane between metadata requests so controls can
        // take precedence; each request is bounded and never changes settings.
        for type: Int32 in [0x20, 1, 4] {
            guard !sending, targetTask == nil, ready, connectionGeneration == generation else { return }
            sending = true
            do {
                let slots = try await readMetadata(type: type, characteristic: biodataCharacteristic)
                if let slots {
                    switch type {
                    case 0x20: firmwareVersion = slots.first ?? nil
                    case 1: memoryNames = slots
                    case 4: biorhythmNames = slots
                    default: break
                    }
                }
            } catch {
                sending = false
                throw error
            }
            sending = false
            try await Task.sleep(for: .milliseconds(100))
        }
    }

    private func readMetadata(type: Int32, characteristic: CBCharacteristic) async throws -> [String?]? {
        guard let peripheral else { throw ControlError.unavailable }
        for tag: Int32 in [0, 1] {
            try await write(wire.metadataCommand(type: type, tag: tag), requireResponse: true)
            metadataResponse = nil
            awaitingMetadata = true
            defer { awaitingMetadata = false; metadataResponse = nil }
            peripheral.readValue(for: characteristic)
            let until = Date().addingTimeInterval(1.2)
            while ready, self.peripheral === peripheral, Date() < until {
                if let data = metadataResponse {
                    let slots = (1...3).map { slot in
                        wire.metadataSlot(bytes: data.kotlinBytes, type: type, tag: tag, slot: Int32(slot))
                    }
                    if slots.contains(where: { $0 != nil }) { return slots }
                    break
                }
                try await Task.sleep(for: .milliseconds(50))
            }
        }
        return nil
    }

    func connectForShortcut() async throws {
        guard savedID != nil else { throw ControlError.noSavedDevice }
        guard !demo else { throw ControlError.unavailable }
        start()
        let deadline = Date().addingTimeInterval(12)
        while !ready && Date() < deadline {
            try await Task.sleep(for: .milliseconds(100))
        }
        guard ready else { throw ControlError.unavailable }
        let setupDeadline = Date().addingTimeInterval(8)
        while setupTask != nil, Date() < setupDeadline {
            try await Task.sleep(for: .milliseconds(100))
        }
    }

    func recentReading() async throws -> Reading {
        let deadline = Date().addingTimeInterval(4)
        while ready, Date() < deadline {
            if let reading, let lastStatus, Date().timeIntervalSince(lastStatus) < 15 {
                return reading
            }
            try await Task.sleep(for: .milliseconds(100))
        }
        throw ControlError.unavailable
    }
}

// The central manager was created with queue:nil, so Bluetooth callbacks run on the main queue.
extension BedJetClient: @preconcurrency CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        guard !demo || manualDiscovery else { return }
        switch central.state {
        case .poweredOn:
            if manualDiscovery { startDiscovery() }
            else if peripheral == nil { discoverSavedOrScan() }
        case .unknown, .resetting:
            connection = "Starting Bluetooth…"
        default:
            stopConnection()
            connection = central.state == .unauthorized ? "Bluetooth permission required" : "Bluetooth unavailable"
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let name = advertisementData[CBAdvertisementDataLocalNameKey] as? String ?? peripheral.name ?? ""
        let services = advertisementData[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID] ?? []
        guard name.localizedCaseInsensitiveContains("bedjet") ||
                services.contains(CBUUID(string: wire.serviceUuid)) else { return }
        candidates[peripheral.identifier] = peripheral
        if !devices.contains(where: { $0.id == peripheral.identifier }) {
            devices.append(NearbyDevice(id: peripheral.identifier, name: name.isEmpty ? "BedJet" : name))
        }
        if peripheral.identifier == savedID, self.peripheral == nil, !manualDiscovery, !demo { connect(peripheral) }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard self.peripheral === peripheral else { return }
        connection = "Discovering controls…"
        peripheral.discoverServices([CBUUID(string: wire.serviceUuid)])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        guard self.peripheral === peripheral else { return }
        stopConnection()
        connection = "Unable to connect"
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        guard self.peripheral === peripheral else { return }
        self.peripheral = nil
        connectTimeout?.cancel()
        clearSession()
        connection = "Connection lost"
        if savedID == peripheral.identifier {
            reconnectTask = Task { [weak self] in
                try? await Task.sleep(for: .seconds(2))
                guard !Task.isCancelled, let self, self.peripheral == nil,
                      self.central.state == .poweredOn, !self.demo else { return }
                self.discoverSavedOrScan()
            }
        }
    }
}

extension BedJetClient: @preconcurrency CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard self.peripheral === peripheral else { return }
        guard error == nil, let service = peripheral.services?.first(where: {
            $0.uuid == CBUUID(string: wire.serviceUuid)
        }) else {
            bluetoothDiagnostics = "BedJet service discovery: \(error?.localizedDescription ?? "Expected service not found")"
            stopConnection()
            connection = "Not a supported BedJet"
            return
        }
        // Discover all characteristics of the known BedJet service so an
        // unsupported firmware can be diagnosed without guessing UUIDs.
        peripheral.discoverCharacteristics(nil, for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard self.peripheral === peripheral else { return }
        command = service.characteristics?.first { $0.uuid == CBUUID(string: wire.commandUuid) }
        statusCharacteristic = service.characteristics?.first { $0.uuid == CBUUID(string: wire.statusUuid) }
        biodataCharacteristic = service.characteristics?.first { $0.uuid == CBUUID(string: wire.biodataFullUuid) }
        let details = (service.characteristics ?? []).map {
            "\($0.uuid.uuidString): \($0.properties.diagnosticDescription)"
        }
        bluetoothDiagnostics = (["Service: \(service.uuid.uuidString)"] + details.sorted()).joined(separator: "\n")
        let issue: String?
        if let error {
            issue = "Characteristic discovery failed: \(error.localizedDescription)"
        } else if let command, let statusCharacteristic {
            if command.properties.intersection([.write, .writeWithoutResponse]).isEmpty {
                issue = "Command characteristic is not writable"
            } else if statusCharacteristic.properties.intersection([.notify, .indicate]).isEmpty {
                issue = "Status characteristic has no notifications or indications"
            } else {
                issue = nil
            }
        } else {
            issue = "Expected command or status characteristic missing"
        }
        if let issue {
            bluetoothDiagnostics += "\n\(issue)"
            stopConnection()
            connection = issue
            return
        }
        guard let statusCharacteristic else {
            stopConnection()
            connection = "Unsupported Bluetooth controls"
            return
        }
        peripheral.setNotifyValue(true, for: statusCharacteristic)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        guard self.peripheral === peripheral, characteristic === statusCharacteristic else { return }
        guard error == nil, characteristic.isNotifying else {
            bluetoothDiagnostics += "\nStatus subscription: \(error?.localizedDescription ?? "Not subscribed")"
            stopConnection()
            connection = "Status subscription failed"
            return
        }
        connectTimeout?.cancel()
        UserDefaults.standard.set(peripheral.identifier.uuidString, forKey: preferenceKey)
        if !rememberedDevices.contains(where: { $0.id == peripheral.identifier }) {
            rememberedDevices.append(SavedDevice(id: peripheral.identifier, name: deviceName))
            storeDevices()
        }
        ready = true
        connection = "Connected"
        if characteristic.properties.contains(.read) { peripheral.readValue(for: characteristic) }
        scheduleSetup(includeMetadata: true)
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        guard self.peripheral === peripheral, characteristic === command, awaitingWriteResponse else { return }
        if let error {
            writeResponse = .failure(error)
        } else {
            writeResponse = .success(())
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard self.peripheral === peripheral else { return }
        if characteristic === biodataCharacteristic {
            if awaitingMetadata, error == nil { metadataResponse = characteristic.value }
            return
        }
        guard characteristic === statusCharacteristic else { return }
        guard error == nil, let data = characteristic.value else {
            continuationDeadline = nil
            return
        }
        let bytes = data.kotlinBytes
        if wire.isStatusHeader(bytes: bytes) {
            if let deadline = continuationDeadline, Date() < deadline { return }
            continuationDeadline = nil
            let needsMore = session.receive(bytes: bytes)
            guard wire.decodeStatus(bytes: bytes) != nil else { return }
            packetHex = data.map { String(format: "%02X", $0) }.joined(separator: " ")
            publishStatus()
            if needsMore, characteristic.properties.contains(.read) {
                continuationDeadline = Date().addingTimeInterval(1)
                peripheral.readValue(for: characteristic)
            }
        } else if let deadline = continuationDeadline {
            continuationDeadline = nil
            guard Date() < deadline else { return }
            if session.receiveContinuation(bytes: bytes) { publishStatus() }
        }
    }
}

private extension CBCharacteristicProperties {
    var diagnosticDescription: String {
        let flags: [(CBCharacteristicProperties, String)] = [
            (.read, "read"), (.write, "write"), (.writeWithoutResponse, "write without response"),
            (.notify, "notify"), (.indicate, "indicate"), (.broadcast, "broadcast"),
            (.authenticatedSignedWrites, "signed writes"),
            (.extendedProperties, "extended"), (.notifyEncryptionRequired, "notify encryption required"),
            (.indicateEncryptionRequired, "indicate encryption required")
        ]
        let names = flags.filter { contains($0.0) }.map(\.1).joined(separator: ", ")
        return String(format: "0x%02X", rawValue) + " [\(names)]"
    }
}
