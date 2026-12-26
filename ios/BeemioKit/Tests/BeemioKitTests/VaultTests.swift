import BeemioTesting
import Foundation
import StadeCrypto
import StadeStorage
import XCTest
@testable import BeemioKit

final class VaultTests: XCTestCase {
    private let folder = temporaryFolder()
    private let clock = TestClock()
    private let keys = MemoryDeviceKeys()
    private let pins = Pins()

    override func tearDown() {
        try? FileManager.default.removeItem(at: folder)
    }

    private func vault() throws -> DeviceVault {
        let clock = clock
        return DeviceVault(
            directory: try ProtectedDirectory(url: folder), deviceKeys: keys,
            parameters: Argon2Parameters(memoryKib: 1024, iterations: 1, parallelism: 1)
        ) { clock.now }
    }

    func testRoundTripAcrossInstances() throws {
        let first = try vault()
        XCTAssertEqual(first.presence, .absent)
        XCTAssertEqual(try first.unlock(pin: pins.main), .notSetUp)
        try first.setUp(pin: pins.main)
        try first.writeState(Data("state".utf8))
        let second = try vault()
        XCTAssertEqual(second.presence, .present)
        XCTAssertThrowsError(try second.readState())
        XCTAssertEqual(try second.unlock(pin: pins.main), .success)
        XCTAssertEqual(try second.readState(), Data("state".utf8))
        XCTAssertThrowsError(try second.setUp(pin: pins.other))
        XCTAssertFalse(try Data(contentsOf: folder.appendingPathComponent("vault.bin")).contains(Data("state".utf8)))
    }

    func testAttemptsAreCountedBeforeVerificationAndLockOut() throws {
        let vault = try vault()
        try vault.setUp(pin: pins.main)
        vault.lock()
        XCTAssertEqual(try vault.unlock(pin: pins.other), .wrong(lockoutUntil: 0))
        XCTAssertEqual(try vault.unlock(pin: pins.other), .wrong(lockoutUntil: 0))
        let until = clock.now + 5000
        XCTAssertEqual(try vault.unlock(pin: pins.other), .wrong(lockoutUntil: until))
        XCTAssertEqual(try vault.unlock(pin: pins.main), .lockedOut(until: until))
        clock.advance(5000)
        XCTAssertEqual(try vault.unlock(pin: pins.main), .success)
        vault.lock()
        XCTAssertEqual(try vault.unlock(pin: pins.other), .wrong(lockoutUntil: 0))
    }

    func testPinRulesAndChange() throws {
        let vault = try vault()
        XCTAssertThrowsError(try vault.setUp(pin: String(pins.main.prefix(5))))
        XCTAssertEqual(PinRules.problem(with: String(repeating: "x", count: 8)), .notDigits)
        XCTAssertEqual(PinRules.problem(with: String(repeating: "\u{0661}", count: 8)), .notDigits)
        try vault.setUp(pin: pins.main)
        XCTAssertEqual(try vault.changePin(current: pins.other, new: pins.other), .wrongPin)
        XCTAssertNil(try vault.changePin(current: pins.main, new: pins.other))
        vault.lock()
        XCTAssertEqual(try vault.unlock(pin: pins.other), .success)
    }

    func testDuressPinDestroysTheVault() throws {
        let vault = try vault()
        try vault.setUp(pin: pins.main)
        XCTAssertEqual(try vault.setDuressPin(current: pins.main, duress: pins.main), .sameAsPin)
        XCTAssertNil(try vault.setDuressPin(current: pins.main, duress: pins.other))
        XCTAssertEqual(try vault.changePin(current: pins.main, new: pins.other), .sameAsPin)
        vault.lock()
        XCTAssertEqual(try vault.unlock(pin: pins.other), .wiped)
        XCTAssertEqual(vault.presence, .absent)
        XCTAssertNil(try keys.load())
        XCTAssertEqual(try vault.unlock(pin: pins.main), .notSetUp)
    }

    func testBiometricNeedsAFreshPin() throws {
        let vault = try vault()
        let secret = SecretBytes(copying: try CoreCrypto.randomBytes(32))
        try vault.setUp(pin: pins.main)
        try vault.enableBiometric(secret: secret)
        vault.lock()
        XCTAssertEqual(try vault.unlock(biometricSecret: SecretBytes(copying: Data(count: 32))), .biometricRejected)
        XCTAssertEqual(try vault.unlock(biometricSecret: secret), .success)
        vault.lock()
        clock.advance(DeviceVault.pinRequiredAfter + 1)
        XCTAssertEqual(try vault.unlock(biometricSecret: secret), .pinRequired)
        XCTAssertEqual(try vault.unlock(pin: pins.main), .success)
        vault.lock()
        clock.advance(-1000)
        XCTAssertEqual(try vault.unlock(biometricSecret: secret), .pinRequired)
        XCTAssertEqual(try vault.unlock(pin: pins.main), .success)
        try vault.disableBiometric()
        vault.lock()
        XCTAssertEqual(try vault.unlock(biometricSecret: secret), .biometricRejected)
    }

    func testDamageIsNeverTreatedAsEmpty() throws {
        let first = try vault()
        try first.setUp(pin: pins.main)
        try first.writeState(Data("state".utf8))
        var bytes = try Data(contentsOf: folder.appendingPathComponent("vault.bin"))
        bytes[bytes.count / 2] ^= 1
        try bytes.write(to: folder.appendingPathComponent("vault.bin"))
        XCTAssertThrowsError(try first.readState())
        try Data("{}".utf8).write(to: folder.appendingPathComponent("vault.meta"))
        let second = try vault()
        XCTAssertEqual(second.presence, .unreadable)
        XCTAssertEqual(try second.unlock(pin: pins.main), .damaged)
        XCTAssertThrowsError(try second.setUp(pin: pins.main))
    }

    func testMissingDeviceKeyIsReported() throws {
        let vault = try vault()
        try vault.setUp(pin: pins.main)
        vault.lock()
        try keys.delete()
        XCTAssertEqual(try vault.unlock(pin: pins.main), .deviceKeyMissing)
    }

    func testAClockMovedBackNeverStretchesTheLockout() throws {
        let vault = try vault()
        try vault.setUp(pin: pins.main)
        vault.lock()
        let decades: Int64 = 40 * 365 * 24 * 3600 * 1000
        clock.advance(decades)
        for _ in 0..<3 { _ = try vault.unlock(pin: pins.other) }
        clock.advance(-decades)
        XCTAssertEqual(try vault.unlock(pin: pins.main), .lockedOut(until: clock.now + 5000))
        clock.advance(5000)
        XCTAssertEqual(try vault.unlock(pin: pins.main), .success)
    }

    func testTheDuressPinCanNeverEqualThePin() throws {
        let vault = try vault()
        let third = pins.main + "3"
        try vault.setUp(pin: pins.main)
        XCTAssertNil(try vault.setDuressPin(current: pins.main, duress: pins.other))
        XCTAssertEqual(try vault.changePin(current: pins.main, new: pins.other), .sameAsPin)
        XCTAssertNil(try vault.changePin(current: pins.main, new: third))
        XCTAssertEqual(try vault.setDuressPin(current: third, duress: third), .sameAsPin)
        vault.lock()
        XCTAssertEqual(try vault.unlock(pin: third), .success)
    }
}
