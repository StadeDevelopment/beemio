import BeemioTesting
import Foundation
import XCTest
@testable import BeemioKit

final class TextTests: NodeTestCase {
    func testTextArrivesAndIsReceipted() async throws {
        let all = try await devices(["Phone", "Laptop"])
        try await pair(all[0], all[1], .contact)
        let peer = try await XCTUnwrapAsync(all[0].node.current.devices.first)
        let text = "\n  Merhaba 👋\nhttps://example.invalid/x"
        try await all[0].node.sendText(text, to: peer.id)
        let sent = try await all[0].wait("sent") { $0.transfers.first?.status == .done }
        XCTAssertEqual(sent.transfers[0].firstName, "“Merhaba 👋”")
        XCTAssertEqual(sent.transfers[0].bytesDone, Int64(text.utf8.count))
        let got = await all[1].node.current
        XCTAssertEqual(got.texts.map(\.text), [text])
        XCTAssertEqual(got.texts.map(\.peerLabel), ["Phone"])
        XCTAssertEqual(got.transfers.first?.status, .done)
        XCTAssertEqual(got.transfers.first?.totalBytes, Int64(text.utf8.count))
        XCTAssertEqual(got.transfers.first?.bytesDone, Int64(text.utf8.count))
        await all[1].node.dismissText(got.texts[0].id)
        let left = await all[1].node.current.texts
        XCTAssertTrue(left.isEmpty)
        await close(all)
    }

    func testTextIsLimitedLikeTheOtherApps() async throws {
        let all = try await devices(["Phone", "Laptop"])
        try await pair(all[0], all[1], .contact)
        let peer = try await XCTUnwrapAsync(all[0].node.current.devices.first)
        try await all[0].node.sendText(String(repeating: "a", count: 15_999) + "👋b", to: peer.id)
        let got = try await all[1].wait("text") { !$0.texts.isEmpty }
        XCTAssertEqual(got.texts[0].text, String(repeating: "a", count: 15_999))
        for index in 0..<6 {
            try await all[0].node.sendText("\(index)", to: peer.id)
            _ = try await all[0].wait("sent") { $0.transfers.first?.status == .done }
        }
        let kept = await all[1].node.current.texts.map(\.text)
        XCTAssertEqual(kept, ["1", "2", "3", "4", "5"])
        await close(all)
    }

    func testBlankTextAndUnreachablePeersAreNotReportedAsSent() async throws {
        let all = try await devices(["Phone", "Laptop"])
        try await pair(all[0], all[1], .contact)
        let peer = try await XCTUnwrapAsync(all[0].node.current.devices.first)
        do {
            try await all[0].node.sendText(" \n\t", to: peer.id)
            XCTFail("blank text must be refused")
        } catch {}
        await all[1].node.lock()
        try await all[0].node.sendText("hello", to: peer.id)
        _ = try await all[0].wait("failure") { $0.transfers.first?.status == .failed }
        await close(all)
    }

    func testLockingForgetsReceivedTexts() async throws {
        let all = try await devices(["Phone", "Laptop"])
        try await pair(all[0], all[1], .contact)
        let peer = try await XCTUnwrapAsync(all[0].node.current.devices.first)
        try await all[0].node.sendText("secret", to: peer.id)
        _ = try await all[1].wait("text") { !$0.texts.isEmpty }
        try await all[1].restart()
        let texts = await all[1].node.current.texts
        XCTAssertTrue(texts.isEmpty)
        await close(all)
    }
}
