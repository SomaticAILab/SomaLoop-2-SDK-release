import Foundation
import SomaLoopSDK
import XCTest

final class CalendarAudit: XCTestCase {
    func control(_ p:[UInt8])->String {
        let v=p+Array(repeating:UInt8(0),count:15-p.count)
        return (v+[v.reduce(0,&+)]).map{String(format:"%02x",$0)}.joined()
    }
    func testCalendarBoundary() async throws {
        let d=DiscoveredDevice(id:"synthetic",name:nil,rssi:-45)
        let root=FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer {try? FileManager.default.removeItem(at:root)}
        let clock=try ReplayExchange(commandHex:control([0x41]), notificationHex:[control([0x41,0x26,0x12,0x13,0x08,0,0,1,244])])
        let full=control([0x62,0,0,0,0,0,0,0,0,0,0,0,0,0,1])
        let newest="6203003312211359006501",second="6202003312211358006501",prior="6201002612122200006501"
        let exchanges=try [
          ReplayExchange(commandHex:control([0x22]),notificationHex:[control([0x22,0,1,2,3,4,5])]),
          ReplayExchange(commandHex:control([0x27]),notificationHex:[control([0x27,0,0,8,8,0x26,6,4])]),
          clock,clock,ReplayExchange(commandHex:full,notificationHex:[newest,second,prior,"62ff"]),
          clock,ReplayExchange(commandHex:full,notificationHex:[newest,second,"62ff"]),
          clock,ReplayExchange(commandHex:full,notificationHex:[newest,second,prior,"62ff"])]
        let r=try ReplayBLETransport(device:d,exchanges:exchanges)
        let c=SomaLoopClient(replay:r,storageRoot:root)
        try await c.connect(d)
        let a=try await c.synchronizeHistory(.temperature,options:HistorySyncOptions(utcOffsetMinutes:480))
        XCTAssertTrue(a.complete)
        XCTAssertEqual(a.clock?.deviceCalendar.year,2026)
        XCTAssertEqual(a.records.compactMap{$0.deviceCalendar?.year},[2033,2033,2026])
        XCTAssertNil(a.checkpoint.deviceAnchor)
        XCTAssertEqual(a.calendarReview?.futureFingerprints,Array(a.records.prefix(2)).map(\.fingerprint))
        XCTAssertEqual(a.recordsForCalendarAggregation?.map(\.rawHex),[prior])
        guard a.records.count == 3 else { await c.shutdown(); return XCTFail("Missing fixture records") }
        var old=a.checkpoint
        old.deviceAnchor=a.records[1].deviceCalendar
        old.anchorSource="completeReadSecondNewestCalendar"
        let b=try await c.synchronizeHistory(.temperature,options:HistorySyncOptions(checkpoint:old,useDeviceAnchor:true,utcOffsetMinutes:480)) { page in
            XCTAssertEqual(page.calendarReview?.futureFingerprints.count,2)
            XCTAssertNil(page.checkpoint.deviceAnchor)
        }
        XCTAssertTrue(b.complete);XCTAssertEqual(b.wireReadMode,"fullReadLocalFilter")
        XCTAssertEqual(b.calendarReview?.discardedAnchor,true)
        XCTAssertEqual(b.calendarReview?.anchorUpdateBlocked,true)
        XCTAssertNil(b.checkpoint.deviceAnchor)
        XCTAssertNil(b.checkpoint.anchorSource)
        XCTAssertEqual(b.duplicateRecords,2)
        XCTAssertEqual(b.calendarReview?.futureFingerprints.count,2)
        let f=try await c.synchronizeHistory(.temperature,options:HistorySyncOptions(checkpoint:a.checkpoint,utcOffsetMinutes:480))
        XCTAssertTrue(f.complete);XCTAssertEqual(f.wireReadMode,"fullReadLocalFilter")
        try await r.assertComplete()
        await c.shutdown()
    }
}
