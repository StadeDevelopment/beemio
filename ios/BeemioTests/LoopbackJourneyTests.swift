import BeemioKit
import BeemioTesting
import Foundation
import StadeCrypto
import SwiftUI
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

    func testTextTravelsBetweenTwoApps() async throws {
        let network = LoopbackNetwork()
        let phone = Phone(network)
        let other = Phone(network, language: .turkish)
        try await pair(phone, other)
        let target = phone.model.snapshot.devices[0].id
        phone.model.setDraft("Merhaba")
        try await capture("test-transport-en-text", BeamScreen(), phone.model)
        phone.model.setDraft(nil)
        let sent = await phone.model.send(text: "Merhaba 👋\nhttps://example.invalid", to: target)
        XCTAssertTrue(sent)
        try await phone.wait("text") { !other.model.snapshot.texts.isEmpty && phone.model.snapshot.transfers.first?.status == .done }
        XCTAssertEqual(other.model.snapshot.texts[0].text, "Merhaba 👋\nhttps://example.invalid")
        try await capture("test-transport-tr-text-received", HomeView(), other.model, style: .dark)
        let id = other.model.snapshot.texts[0].id
        await other.model.perform { await $0.dismissText(id) }
        try await phone.wait("closed text") { other.model.snapshot.texts.isEmpty }
        await phone.cleanUp()
        await other.cleanUp()
    }

    func testABeamLinkCarriesFilesToAStranger() async throws {
        let network = LoopbackNetwork()
        let phone = Phone(network)
        let other = Phone(network, language: .turkish)
        await phone.create("Test phone")
        await other.create("Deneme iPad")
        try await phone.add("holiday.txt", Data("synthetic".utf8))
        await phone.model.createBeam(.tenMinutes)
        XCTAssertTrue(phone.model.selection.isEmpty)
        try await phone.wait("link") { phone.model.snapshot.beam?.code != nil }
        let code = try XCTUnwrap(phone.model.snapshot.beam?.code)
        try await capture("test-transport-en-beam-link", BeamScreen(), phone.model)
        try await capture("test-transport-tr-open-link", OpenBeamDialog {}, other.model)
        await other.model.perform { try await $0.openBeam(code: code) }
        try await phone.wait("offer") { other.model.snapshot.offerQuestion != nil }
        XCTAssertTrue(other.model.received.isEmpty)
        try await capture("test-transport-tr-beam-offer", HomeView(), other.model)
        await other.model.perform { await $0.answerOffer(accept: true) }
        try await phone.wait("received") { other.model.received.count == 1 && phone.model.snapshot.beam?.phase == .done }
        XCTAssertEqual(try Data(contentsOf: other.model.received[0].url), Data("synthetic".utf8))
        XCTAssertNil(phone.model.snapshot.beam?.code)
        await phone.cleanUp()
        await other.cleanUp()
    }

    func testScreensAtTabletSizes() async throws {
        let network = LoopbackNetwork()
        let phone = Phone(network, language: .turkish)
        let other = Phone(network)
        try await pair(phone, other)
        try await phone.add("tatil.mov", Data(count: 4096))
        for (name, size) in [("portrait", CGSize(width: 1032, height: 1376)), ("landscape", CGSize(width: 1376, height: 1032)), ("split", CGSize(width: 507, height: 1032))] {
            try await capture("tablet-size-\(name)-beam", BeamScreen(), phone.model, size: size)
            try await capture("tablet-size-\(name)-devices", DevicesScreen(), phone.model, style: .dark, size: size)
            try await capture("tablet-size-\(name)-settings", SettingsScreen(), phone.model, size: size)
        }
        try await capture("tablet-size-portrait-lock", LockScreen(), phone.model, size: CGSize(width: 1032, height: 1376))
        await phone.cleanUp()
        await other.cleanUp()
    }

    private func pair(_ phone: Phone, _ other: Phone) async throws {
        await phone.create("Test phone")
        await other.create("Deneme iPad")
        let made = await phone.model.perform { try await $0.createInvite(.contact) }
        let invite = try XCTUnwrap(made)
        await other.model.perform { try await $0.pair(code: invite.code) }
        try await phone.wait("question") { phone.model.snapshot.pairingQuestion != nil && other.model.snapshot.pairingQuestion != nil }
        await phone.model.perform { await $0.answerPairing(matches: true) }
        await other.model.perform { await $0.answerPairing(matches: true) }
        try await phone.wait("devices") { phone.model.snapshot.devices.count == 1 && other.model.snapshot.devices.count == 1 }
        try await phone.wait("closed question") { phone.model.snapshot.pairingQuestion == nil && other.model.snapshot.pairingQuestion == nil }
    }
}
