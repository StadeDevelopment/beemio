import BeemioKit
import BeemioTesting
import Foundation
import StadeCrypto
import XCTest
@testable import Beemio

@MainActor
final class LoopbackJourneyTests: XCTestCase {
    func testTwoAppsPairAndExchangeFilesOverTheTestTransport() async throws {
        let network = LoopbackNetwork()
        let phone = Phone(network)
        let other = Phone(network, language: .turkish)
        await phone.create("Test phone")
        await other.create("Deneme iPad")
        let made = await phone.model.perform { try await $0.createInvite(.ownDevice) }
        let invite = try XCTUnwrap(made)
        await other.model.perform { try await $0.pair(code: invite.code) }
        try await phone.wait("question") { phone.model.snapshot.pairingQuestion != nil && other.model.snapshot.pairingQuestion != nil }
        XCTAssertEqual(phone.model.snapshot.pairingQuestion?.code, other.model.snapshot.pairingQuestion?.code)
        try await capture("test-transport-en-compare", HomeView(), phone.model)
        await phone.model.perform { await $0.answerPairing(matches: true) }
        await other.model.perform { await $0.answerPairing(matches: true) }
        try await phone.wait("devices") { phone.model.snapshot.devices.count == 1 && other.model.snapshot.devices.count == 1 }

        let contents = try CoreCrypto.randomBytes(24_000_000)
        try await phone.add("holiday.mov", contents)
        try await phone.add("setup.sh", Data("synthetic".utf8))
        try await capture("test-transport-en-beam", BeamScreen(), phone.model)
        try await capture("test-transport-tr-devices", DevicesScreen(), other.model, style: .dark)
        await phone.model.send(to: phone.model.snapshot.devices[0].id)
        XCTAssertTrue(phone.model.selection.isEmpty)
        try await phone.wait("offer") { other.model.snapshot.offerQuestion != nil }
        try await capture("test-transport-tr-offer", HomeView(), other.model)
        await other.model.perform { await $0.answerOffer(accept: true) }
        try await phone.wait("progress") { (other.model.snapshot.transfers.first?.bytesDone ?? 0) > 0 }
        try await phone.wait("sent") { phone.model.snapshot.transfers.first?.status == .done }
        try await phone.wait("received") { other.model.received.count == 2 }
        try await capture("test-transport-tr-activity", ActivityScreen(), other.model, style: .dark)
        let movie = try XCTUnwrap(other.model.received.first { $0.path == "holiday.mov" })
        XCTAssertEqual(try Data(contentsOf: movie.url), contents)
        XCTAssertEqual(other.model.received.filter(\.isRisky).map(\.path), ["setup.sh"])
        await other.model.delete(movie)
        XCTAssertEqual(other.model.received.count, 1)
        await phone.cleanUp()
        await other.cleanUp()
    }
}
