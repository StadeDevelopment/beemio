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

    func testLeavingTheAppLocksImmediatelyByDefault() async throws {
        let phone = Phone(nil)
        await phone.create("Test phone")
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
        XCTAssertEqual(phone.model.torStatus, "Connecting to Tor… 40%")
        await transport.show(.online)
        try await phone.wait("ready") { phone.model.torStatus == "Ready" }
        phone.model.autoLockSeconds = 60
        phone.model.enterBackground()
        try await phone.wait("suspension") { phone.model.snapshot.connection == .suspended }
        phone.model.enterForeground()
        try await phone.wait("return") { phone.model.snapshot.connection == .online }
        await transport.show(.failed(.noNetwork))
        try await phone.wait("failure") { phone.model.torStatus == "Tor could not connect" }
        XCTAssertTrue(phone.model.isOnline)
        await phone.cleanUp()
        let calls = await transport.calls
        XCTAssertEqual(calls.prefix(3), ["listen", "suspend", "resume"])
        XCTAssertEqual(calls.last, "stop")
    }
}
