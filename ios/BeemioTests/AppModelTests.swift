import BeemioKit
import BeemioTesting
import Foundation
import XCTest
@testable import Beemio

@MainActor
final class AppModelTests: XCTestCase {
    func testCreateLockAndUnlock() async throws {
        let phone = Phone(nil)
        await phone.model.open()
        XCTAssertEqual(phone.model.stage, .onboarding)
        await phone.model.create(label: "Test phone", pin: phone.pin)
        XCTAssertEqual(phone.model.stage, .unlocked)
        XCTAssertEqual(phone.model.snapshot.label, "Test phone")
        phone.model.lockNow()
        XCTAssertEqual(phone.model.snapshot, NodeSnapshot())
        try await phone.wait("lock screen") { phone.model.stage == .locked }
        await phone.model.unlock(pin: phone.pin + "1")
        XCTAssertEqual(phone.model.stage, .locked)
        XCTAssertEqual(phone.model.unlockProblem, .pinWrong)
        await phone.model.unlock(pin: phone.pin)
        XCTAssertEqual(phone.model.stage, .unlocked)
        await phone.cleanUp()
        XCTAssertEqual(phone.model.stage, .onboarding)
    }

    func testRepeatedMistakesShowTheWait() async throws {
        let phone = Phone(nil)
        await phone.create("Test phone")
        phone.model.lockNow()
        try await phone.wait("lock screen") { phone.model.stage == .locked }
        for _ in 0..<3 { await phone.model.unlock(pin: phone.pin + "1") }
        XCTAssertNotNil(phone.model.lockoutUntil)
        await phone.model.unlock(pin: phone.pin)
        XCTAssertEqual(phone.model.stage, .locked)
        phone.clock.advance(seconds: 6)
        await phone.model.unlock(pin: phone.pin)
        XCTAssertEqual(phone.model.stage, .unlocked)
        await phone.cleanUp()
    }

    func testLeavingTheAppLocksAfterFiveMinutesByDefault() async throws {
        let phone = Phone(nil)
        await phone.create("Test phone")
        XCTAssertEqual(phone.model.autoLockSeconds, 300)
        phone.model.enterBackground()
        phone.clock.advance(seconds: 299)
        phone.model.enterForeground()
        XCTAssertEqual(phone.model.stage, .unlocked)
        phone.model.enterBackground()
        phone.clock.advance(seconds: 301)
        phone.model.enterForeground()
        XCTAssertNotEqual(phone.model.stage, .unlocked)
        try await phone.wait("lock screen") { phone.model.stage == .locked }
        await phone.cleanUp()
    }

    func testAnUnknownAutoLockValueLocksImmediately() {
        let defaults = UserDefaults(suiteName: "beemio-tests-" + UUID().uuidString)!
        defaults.set(12345, forKey: "security.autoLock")
        XCTAssertEqual(Preferences(defaults: defaults).autoLockSeconds, 0)
    }

    func testLeavingDuringATransferLocksWhenItEnds() async throws {
        let (phone, other) = try await pair()
        phone.model.autoLockSeconds = 0
        try await phone.add("a.txt", Data("a".utf8))
        await phone.model.send(to: phone.model.snapshot.devices[0].id)
        try await phone.wait("offer") { other.model.snapshot.offerQuestion != nil }
        phone.model.enterBackground()
        XCTAssertEqual(phone.model.stage, .unlocked)
        await other.model.perform { await $0.answerOffer(accept: true) }
        try await phone.wait("received") { other.model.received.count == 1 }
        try await phone.wait("lock screen") { phone.model.stage == .locked }
        await phone.cleanUp()
        await other.cleanUp()
    }

    func testLosingBackgroundTimeLocksDuringATransfer() async throws {
        let (phone, other) = try await pair()
        phone.model.autoLockSeconds = 0
        try await phone.add("a.txt", Data("a".utf8))
        await phone.model.send(to: phone.model.snapshot.devices[0].id)
        try await phone.wait("offer") { other.model.snapshot.offerQuestion != nil }
        phone.model.enterBackground()
        phone.model.stopLingering()
        XCTAssertNotEqual(phone.model.stage, .unlocked)
        try await phone.wait("lock screen") { phone.model.stage == .locked }
        await phone.cleanUp()
        await other.cleanUp()
    }

    func testArrivalsAreAnnouncedOnlyAwayFromTheApp() async throws {
        let (phone, other) = try await pair()
        XCTAssertTrue(other.announcer.isPrepared)
        let target = phone.model.snapshot.devices[0].id
        try await phone.add("a.txt", Data("a".utf8))
        await phone.model.send(to: target)
        try await phone.wait("offer") { other.model.snapshot.offerQuestion != nil }
        XCTAssertTrue(other.announcer.shown.isEmpty)
        await other.model.perform { await $0.answerOffer(accept: false) }
        try await phone.wait("answer") { other.model.snapshot.offerQuestion == nil }
        other.model.enterBackground()
        try await phone.add("b.txt", Data("b".utf8))
        await phone.model.send(to: target)
        try await phone.wait("announcement") { other.announcer.shown.map(\.kind) == [.offer] }
        XCTAssertEqual(other.announcer.shown[0].body, "You received files from Test phone. Download them?")
        XCTAssertFalse(other.announcer.shown[0].hidden.contains("Test phone"))
        other.announcer.onAnswer?(true)
        try await phone.wait("answer from the notification") { other.model.received.count == 1 }
        XCTAssertTrue(other.announcer.shown.isEmpty)
        other.model.enterForeground()
        await phone.cleanUp()
        await other.cleanUp()
    }

    func testFilesInAChosenFolderSurviveAReset() async throws {
        let (phone, other) = try await pair()
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("chosen-" + UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        await other.model.saveFiles(to: folder)
        XCTAssertEqual(other.model.savingFolder?.lastPathComponent, folder.lastPathComponent)
        try await phone.add("a.txt", Data("a".utf8))
        await phone.model.send(to: phone.model.snapshot.devices[0].id)
        try await phone.wait("offer") { other.model.snapshot.offerQuestion != nil }
        await other.model.perform { await $0.answerOffer(accept: true) }
        let saved = folder.appendingPathComponent("a.txt")
        try await phone.wait("saved file") { FileManager.default.fileExists(atPath: saved.path) }
        await other.cleanUp()
        XCTAssertNil(other.model.savingFolder)
        XCTAssertEqual(try Data(contentsOf: saved), Data("a".utf8))
        try FileManager.default.removeItem(at: folder)
        await phone.cleanUp()
    }

    func testADraftIsLimitedAndForgottenWhenLocking() async throws {
        let phone = Phone(nil)
        await phone.create("Test phone")
        phone.model.setDraft(String(repeating: "a", count: BeemioNode.textLimit - 1) + "👋")
        XCTAssertEqual(phone.model.draft?.utf16.count, BeemioNode.textLimit - 1)
        phone.model.lockNow()
        XCTAssertNil(phone.model.draft)
        try await phone.wait("lock screen") { phone.model.stage == .locked }
        await phone.cleanUp()
    }

    private func pair() async throws -> (Phone, Phone) {
        let network = LoopbackNetwork()
        let phone = Phone(network)
        let other = Phone(network)
        await phone.create("Test phone")
        await other.create("Test tablet")
        let made = await phone.model.perform { try await $0.createInvite(.contact) }
        let invite = try XCTUnwrap(made)
        await other.model.perform { try await $0.pair(code: invite.code) }
        try await phone.wait("question") { phone.model.snapshot.pairingQuestion != nil && other.model.snapshot.pairingQuestion != nil }
        await phone.model.perform { await $0.answerPairing(matches: true) }
        await other.model.perform { await $0.answerPairing(matches: true) }
        try await phone.wait("devices") { phone.model.snapshot.devices.count == 1 && other.model.snapshot.devices.count == 1 }
        await phone.model.perform { await $0.dropInvite() }
        return (phone, other)
    }

    func testLeavingTheAppLocksImmediatelyWhenChosen() async throws {
        let phone = Phone(nil)
        await phone.create("Test phone")
        phone.model.autoLockSeconds = 0
        try await phone.add("a.txt", Data("a".utf8))
        XCTAssertEqual(phone.model.selection.count, 1)
        phone.model.enterBackground()
        XCTAssertNotEqual(phone.model.stage, .unlocked)
        XCTAssertTrue(phone.model.selection.isEmpty)
        try await phone.wait("lock screen") { phone.model.stage == .locked }
        phone.model.enterForeground()
        await phone.model.unlock(pin: phone.pin)
        let leftovers = try FileManager.default.contentsOfDirectory(atPath: phone.root.appendingPathComponent("outbox").path)
        XCTAssertTrue(leftovers.isEmpty)
        await phone.cleanUp()
    }

    func testAutoLockDelay() async throws {
        let phone = Phone(nil)
        await phone.create("Test phone")
        phone.model.autoLockSeconds = 60
        phone.model.enterBackground()
        phone.clock.advance(seconds: 30)
        phone.model.enterForeground()
        XCTAssertEqual(phone.model.stage, .unlocked)
        phone.model.enterBackground()
        phone.clock.advance(seconds: 61)
        phone.model.enterForeground()
        XCTAssertNotEqual(phone.model.stage, .unlocked)
        try await phone.wait("lock screen") { phone.model.stage == .locked }
        await phone.cleanUp()
    }

    func testBiometricUnlock() async throws {
        let phone = Phone(nil)
        await phone.create("Test phone")
        await phone.model.setBiometrics(true)
        XCTAssertTrue(phone.model.hasBiometric)
        phone.model.lockNow()
        try await phone.wait("lock screen") { phone.model.stage == .locked }
        await phone.model.unlockWithBiometrics()
        XCTAssertEqual(phone.model.stage, .unlocked)
        phone.model.lockNow()
        try await phone.wait("lock screen") { phone.model.stage == .locked }
        phone.clock.advance(seconds: 73 * 3600)
        await phone.model.unlockWithBiometrics()
        XCTAssertEqual(phone.model.unlockProblem, .biometricPinRequired)
        await phone.model.unlock(pin: phone.pin)
        await phone.model.setBiometrics(false)
        XCTAssertFalse(phone.biometrics.holdsSecret())
        await phone.cleanUp()
    }

    func testDuressPinLeadsToAnEmptyApp() async throws {
        let phone = Phone(nil)
        await phone.create("Test phone")
        let pin = phone.pin
        let duress = pin + "7"
        let problem = await phone.model.perform { try await $0.setDuressPin(current: pin, duress: duress) }
        XCTAssertEqual(problem, .some(nil))
        phone.model.lockNow()
        try await phone.wait("lock screen") { phone.model.stage == .locked }
        await phone.model.unlock(pin: duress)
        XCTAssertEqual(phone.model.stage, .onboarding)
        await phone.cleanUp()
    }

    func testMissingTransportIsStatedAndNothingPretendsToWork() async throws {
        let network = LoopbackNetwork()
        let phone = Phone(nil)
        let other = Phone(network)
        await phone.create("Test phone")
        await other.create("Other")
        XCTAssertFalse(phone.model.isOnline)
        let made = await other.model.perform { try await $0.createInvite(.contact) }
        let invite = try XCTUnwrap(made)
        await phone.model.perform { try await $0.pair(code: invite.code) }
        try await phone.wait("explanation") { phone.model.snapshot.pairing == .failed(.transportMissing) }
        try await phone.add("a.txt", Data("a".utf8))
        XCTAssertFalse(phone.model.canSend)
        await phone.model.send(to: Data(count: 32))
        XCTAssertEqual(phone.model.selection.count, 1)
        XCTAssertTrue(phone.model.snapshot.transfers.isEmpty)
        await phone.cleanUp()
        await other.cleanUp()
    }

    func testDamagedDataOffersReset() async throws {
        let phone = Phone(nil)
        await phone.create("Test phone")
        phone.model.lockNow()
        try await phone.wait("lock screen") { phone.model.stage == .locked }
        try Data("{}".utf8).write(to: phone.root.appendingPathComponent("vault/vault.meta"))
        await phone.model.open()
        XCTAssertEqual(phone.model.stage, .damaged)
        await phone.model.reset()
        XCTAssertEqual(phone.model.stage, .onboarding)
        await phone.cleanUp()
    }

    func testResetDestroysTheVaultBeforeWaitingForTransfers() async throws {
        let gate = Gate()
        let phone = Phone(LoopbackNetwork(), stopGate: gate)
        await phone.create("Test phone")
        let resetting = Task { await phone.model.reset() }
        while await gate.arrivals == 0 { try await Task.sleep(for: .milliseconds(5)) }
        try await Task.sleep(for: .milliseconds(200))
        let vault = phone.root.appendingPathComponent("vault/vault.meta").path
        XCTAssertFalse(FileManager.default.fileExists(atPath: vault))
        await gate.open()
        await resetting.value
        XCTAssertEqual(phone.model.stage, .onboarding)
        await phone.cleanUp()
    }

    func testBackgroundSuspendsTheTransportAndReturningResumesIt() async throws {
        let transport = StagedTransport(LoopbackNetwork())
        let phone = Phone(nil, transport: transport)
        await phone.create("Test phone")
        await transport.show(.starting(percent: 40))
        try await phone.wait("progress") { phone.model.snapshot.connection == .starting(percent: 40) }
        XCTAssertEqual(phone.model.torStatus, "Connecting to Tor · 40%")
        await transport.show(.online)
        try await phone.wait("ready") { phone.model.torStatus == "Ready over Tor" }
        phone.model.autoLockSeconds = 60
        phone.model.enterBackground()
        try await phone.wait("suspension") { phone.model.snapshot.connection == .suspended }
        phone.model.enterForeground()
        try await phone.wait("return") { phone.model.snapshot.connection == .online }
        await transport.show(.failed(.noNetwork))
        try await phone.wait("failure") { phone.model.torStatus == "Tor could not start" }
        XCTAssertTrue(phone.model.isOnline)
        await phone.cleanUp()
        let calls = await transport.calls
        XCTAssertEqual(calls.prefix(3), ["listen", "suspend", "resume"])
        XCTAssertEqual(calls.last, "stop")
    }
}
