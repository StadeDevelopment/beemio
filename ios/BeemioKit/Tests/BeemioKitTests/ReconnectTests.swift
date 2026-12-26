import BeemioTesting
import Foundation
import StadeCrypto
import XCTest
@testable import BeemioKit

final class ReconnectTests: NodeTestCase {
    private func offered(_ network: LoopbackNetwork, bytes: Int = 200_000) async throws -> [Device] {
        let all = try await devices(["Phone", "Laptop"], network)
        try await pair(all[0], all[1], .contact)
        let peer = try await XCTUnwrapAsync(all[0].node.current.devices.first)
        try await all[0].node.send([try await all[0].file("big.bin", Data(count: bytes))], to: peer.id)
        _ = try await all[1].wait("offer") { $0.offerQuestion != nil }
        return all
    }

    private func interrupted(_ network: LoopbackNetwork) async throws -> [Device] {
        await network.cutNextConnections(afterFrames: [1_000_000, 12])
        let all = try await offered(network, bytes: 2_000_000)
        await network.setReachable(false)
        await all[1].node.answerOffer(accept: true)
        for device in all { _ = try await device.wait("resuming") { $0.transfers.first?.status == .resuming } }
        return all
    }

    func testAnOfferWithdrawnBeforeTheAnswerDisappears() async throws {
        let all = try await offered(LoopbackNetwork())
        let row = try await XCTUnwrapAsync(all[0].node.current.transfers.first)
        await all[0].node.cancel(transfer: row.id)
        for device in all { _ = try await device.wait("cancelled") { $0.transfers.first?.status == .cancelled } }
        _ = try await all[1].wait("closed question") { $0.offerQuestion == nil }
        await close(all)
    }

    func testAnOfferFromASenderWhoLeftDisappears() async throws {
        let all = try await offered(LoopbackNetwork())
        await all[0].node.lock()
        let end = try await all[1].wait("closed question") { $0.offerQuestion == nil }
        XCTAssertNotEqual(end.transfers.first?.status, .waiting)
        await close(all)
    }

    func testCancellingWhileDisconnectedReachesTheOtherSide() async throws {
        for canceller in 0...1 {
            let network = LoopbackNetwork()
            let all = try await interrupted(network)
            let row = try await XCTUnwrapAsync(all[canceller].node.current.transfers.first)
            await all[canceller].node.cancel(transfer: row.id)
            _ = try await all[canceller].wait("cancelled here") { $0.transfers.first?.status == .cancelled }
            await network.setReachable(true)
            _ = try await all[1 - canceller].wait("cancelled there") { $0.transfers.first?.status == .cancelled }
            let receiver = await all[1].node.current
            XCTAssertNil(receiver.offerQuestion)
            XCTAssertEqual(receiver.transfers.count, 1)
            await close(all)
        }
    }

    func testACancelSurvivesARestartUntilItIsDelivered() async throws {
        let network = LoopbackNetwork()
        let all = try await interrupted(network)
        let row = try await XCTUnwrapAsync(all[0].node.current.transfers.first)
        await all[0].node.cancel(transfer: row.id)
        _ = try await all[0].wait("cancelled here") { $0.transfers.first?.status == .cancelled }
        try await all[0].restart()
        await network.setReachable(true)
        _ = try await all[1].wait("cancelled there") { $0.transfers.first?.status == .cancelled }
        let sender = await all[0].node.current
        XCTAssertTrue(sender.transfers.isEmpty)
        await close(all)
    }
}
