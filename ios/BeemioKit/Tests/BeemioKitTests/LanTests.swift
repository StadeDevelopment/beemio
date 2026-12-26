import BeemioTesting
import Foundation
import StadeCrypto
import XCTest
@testable import BeemioKit

final class LanTests: NodeTestCase {
    private let home = Data([192, 168, 1, 20])
    private let office = Data([10, 0, 0, 5])
    private let unique = Data([0xfd, 0x12, 0x34, 0x56]) + Data(count: 11) + Data([1])

    func testOffersRoundTripInTheSharedFormat() throws {
        let offer = LanOffer(port: 40_123, addresses: [home, office, unique])
        XCTAssertEqual(offer.encoded.prefix(9), Data([0x41, 0x9c, 0xbb, 3, 4, 192, 168, 1, 20]))
        XCTAssertEqual(LanOffer(decoding: offer.encoded), offer)
    }

    func testPublicAddressesAreNeverDialled() async throws {
        for address in [Data([8, 8, 8, 8]), Data([127, 0, 0, 1]), Data([172, 32, 0, 1]), Data([0x20, 1]) + Data(count: 14), Data(count: 3)] {
            XCTAssertFalse(LanAddress.isPrivate(address))
        }
        XCTAssertTrue(LanAddress.isPrivate(Data([172, 16, 4, 4])))
        XCTAssertNil(LanOffer(decoding: LanOffer(port: 40_123, addresses: [Data([8, 8, 8, 8])]).encoded))
        XCTAssertEqual(LanOffer(decoding: LanOffer(port: 40_123, addresses: [Data([8, 8, 8, 8]), home]).encoded)?.addresses, [home])
        do {
            _ = try await WifiNetwork().connect(to: Data([127, 0, 0, 1]), port: 40_123)
            XCTFail("a loopback address must be refused")
        } catch {
            XCTAssertEqual(error as? TransportFailure, .unreachable)
        }
    }

    func testMalformedOffersAreIgnored() {
        let good = LanOffer(port: 40_123, addresses: [home]).encoded
        XCTAssertNil(LanOffer(decoding: good + Data([0])))
        XCTAssertNil(LanOffer(decoding: good.dropLast()))
        XCTAssertNil(LanOffer(decoding: LanOffer(port: 80, addresses: [home]).encoded))
        XCTAssertNil(LanOffer(decoding: Data([0x41, 0x9c, 0, 0])))
        XCTAssertNil(LanOffer(decoding: LanMessage.unavailable))
        XCTAssertNil(LanOffer(decoding: Data()))
    }

    func testARealSocketCarriesFramesAndStopsWhenClosed() async throws {
        let listener = try await WifiNetwork().listen()
        let client = try await LanConnection.open(Data([127, 0, 0, 1]), listener.port)
        var arrivals = listener.connections.makeAsyncIterator()
        let arrived = await arrivals.next()
        let server = try XCTUnwrap(arrived)
        let large = try CoreCrypto.randomBytes(1_500_000)
        async let sending: Void = client.send(large)
        let received = try await server.receive()
        try await sending
        XCTAssertEqual(received, large)
        try await server.send(Data([7]))
        let answer = try await client.receive()
        XCTAssertEqual(answer, Data([7]))
        await client.close()
        let end = try await server.receive()
        XCTAssertNil(end)
        listener.close()
    }

    private func transfer(sender: Bool, receiver: Bool, isReachable: Bool = true) async throws -> (route: TransferRoute, direct: Int) {
        let network = LoopbackNetwork()
        let air = LoopbackAir()
        let all = [
            try Device(network, wifi: LoopbackWifi(air, isReachable: isReachable)), try Device(network, wifi: LoopbackWifi(air))
        ]
        for device in all { try await device.node.create(label: "Device", pin: device.pin) }
        try await pair(all[0], all[1], .contact)
        await all[0].node.setLocalNetwork(enabled: sender)
        await all[1].node.setLocalNetwork(enabled: receiver)
        let contents = try CoreCrypto.randomBytes(3_000_000)
        let peer = try await XCTUnwrapAsync(all[0].node.current.devices.first)
        try await all[0].node.send([try await all[0].file("a.bin", contents)], to: peer.id)
        _ = try await all[1].wait("offer") { $0.offerQuestion != nil }
        await all[1].node.answerOffer(accept: true)
        let sent = try await all[0].wait("sent") { $0.transfers.first?.status == .done }
        let received = try await all[1].wait("received") { $0.transfers.first?.status == .done }
        XCTAssertEqual(sent.transfers[0].route, received.transfers[0].route)
        let files = await all[1].node.receivedFiles()
        XCTAssertEqual(try files.map { try Data(contentsOf: $0.url) }, [contents])
        await close(all)
        return (sent.transfers[0].route, await air.connected)
    }

    func testFilesTakeTheLocalNetworkOnlyWhenBothSidesAllowIt() async throws {
        let both = try await transfer(sender: true, receiver: true)
        XCTAssertEqual(both.route, .local)
        XCTAssertEqual(both.direct, 1)
        for (sender, receiver) in [(true, false), (false, true), (false, false)] {
            let result = try await transfer(sender: sender, receiver: receiver)
            XCTAssertEqual(result.route, .tor)
            XCTAssertEqual(result.direct, 0)
        }
    }

    func testAnUnreachableLocalNetworkStaysOnTor() async throws {
        let result = try await transfer(sender: true, receiver: true, isReachable: false)
        XCTAssertEqual(result.route, .tor)
        XCTAssertEqual(result.direct, 0)
    }
}
