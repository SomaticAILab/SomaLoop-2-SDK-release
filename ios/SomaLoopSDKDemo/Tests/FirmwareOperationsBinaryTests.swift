import Foundation
import SomaLoopSDK
import XCTest

final class FirmwareOperationsBinaryTests: XCTestCase {
    private func hex(_ bytes: [UInt8]) -> String {
        bytes.map { String(format: "%02x", $0) }.joined()
    }

    private func control(_ prefix: [UInt8]) -> String {
        precondition(prefix.count <= 15)
        let bytes = prefix + Array(repeating: UInt8(0), count: 15 - prefix.count)
        return hex(bytes + [bytes.reduce(0, &+)])
    }

    func testPublicBinaryReadsOpaqueHistoryOnlyOnExplicitOptIn() async throws {
        let device = DiscoveredDevice(id: "firmware-replay", name: "Test", rssi: -50)
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }

        let record = hex([0x60] + Array(1...68).map(UInt8.init))
        let historyRequest = control([0x60] + Array(repeating: 0, count: 13) + [1])
        let exchanges = try [
            ReplayExchange(commandHex: control([0x22]), notificationHex: [control([0x22, 1, 2, 3, 4, 5, 6])]),
            ReplayExchange(commandHex: control([0x27]), notificationHex: [control([0x27, 0, 1, 3, 4, 0x26, 0x11, 0x13])]),
            ReplayExchange(commandHex: control([0x41]), notificationHex: [control([0x41, 0x26, 0x12, 9, 0x10, 0x15, 0x25])]),
            ReplayExchange(commandHex: historyRequest, notificationHex: [record + "60ff"])
        ]
        let replay = try ReplayBLETransport(device: device, exchanges: exchanges)
        let client = SomaLoopClient(replay: replay, storageRoot: root)
        do {
            try await client.connect(device)
            do {
                _ = try await client.readExperimentalRawHistory(.singleSpO2)
                XCTFail("Expected the default opt-in gate to reject the read")
            } catch let error as SDKError {
                XCTAssertEqual(error, .unverifiedCapability)
            }
            let page = try await client.readExperimentalRawHistory(.singleSpO2, allowExperimental: true)
            XCTAssertEqual(page.rawHexRecords, [record])
            XCTAssertEqual(page.firmwareHex, "00010304")
            XCTAssertEqual(page.dateHex, "261113")
            XCTAssertTrue(page.complete)
            XCTAssertFalse(page.continuationAvailable)
            XCTAssertNil(page.interruption)
            XCTAssertFalse(HistoryKind.allCases.contains { $0.rawValue == 0x60 || $0.rawValue == 0x65 })
            try await replay.assertComplete()
            await client.shutdown()
        } catch {
            await client.shutdown()
            throw error
        }
    }

    func testPublicBinaryRoundTripsFirmwareSettingsAndDeviceHRV() async throws {
        let device = DiscoveredDevice(id: "firmware-replay", name: "Test", rssi: -50)
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        // Settings responses were observed during firmware execution with synthetic configuration RAM.
        let off = "0401000101000101000000000101000b"
        let on = "0401000101000101000000000101010c"
        let insufficientData = "8d" + String(repeating: "00", count: 46) + "8d"
        let exchanges = try [
            ReplayExchange(commandHex: control([0x22]), notificationHex: [control([0x22, 1, 2, 3, 4, 5, 6])]),
            ReplayExchange(commandHex: control([0x27]), notificationHex: [control([0x27, 0, 1, 2, 8, 0x26, 0x10, 0x16])]),
            ReplayExchange(commandHex: control([0x41]), notificationHex: [control([0x41, 0x26, 0x12, 9, 0x10, 0x15, 0x25])]),
            ReplayExchange(commandHex: control([4]), notificationHex: [off]),
            ReplayExchange(commandHex: control([3] + Array(repeating: 0, count: 13) + [0x81]), notificationHex: [control([3])]),
            ReplayExchange(commandHex: control([4]), notificationHex: [on]),
            ReplayExchange(commandHex: control([0x8a, 1, 30]), notificationHex: [control([0x8a, 1])]),
            ReplayExchange(commandHex: control([0x28, 11, 1, 0, 30]), notificationHex: [insufficientData, control([0x28, 11])]),
            ReplayExchange(commandHex: control([0x28, 11, 0, 0, 30]), notificationHex: [control([0x28, 11])]),
            ReplayExchange(commandHex: control([0x8a]), notificationHex: [control([0x8a])])
        ]
        let replay = try ReplayBLETransport(device: device, exchanges: exchanges)
        let client = SomaLoopClient(replay: replay, storageRoot: root)
        do {
            try await client.connect(device)
            let setting = try await client.setExperimentalAllDayHeartRate(true, allowExperimental: true)
            XCTAssertTrue(setting.settingMatched)
            XCTAssertEqual(setting.beforeRawHex, off)
            XCTAssertEqual(setting.afterRawHex, on)
            let observation = try await client.measureExperimentalDeviceHRV(seconds: 30, allowExperimental: true)
            XCTAssertFalse(observation.timedOut)
            XCTAssertEqual(observation.firmwareHex, "00010208")
            XCTAssertEqual(observation.result?.quality, "insufficientData")
            XCTAssertEqual(observation.association, "observationWindowOnly")
            try await replay.assertComplete()
            await client.shutdown()
        } catch {
            await client.shutdown()
            throw error
        }
    }
}
