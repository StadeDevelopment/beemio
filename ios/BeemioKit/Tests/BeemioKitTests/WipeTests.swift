import BeemioTesting
import Foundation
import XCTest
@testable import BeemioKit

final class WipeTests: XCTestCase {
    private let root = temporaryFolder()

    override func tearDown() {
        try? FileManager.default.removeItem(at: root)
    }

    private func assertKeysVanishWhileStoppingHangs(isAlreadyLocking: Bool) async throws {
        let gate = Gate()
        let keys = MemoryDeviceKeys()
        let pin = Pins().main
        let node = try BeemioNode(root: root, deviceKeys: keys, transport: SlowToStopTransport(LoopbackNetwork(), gate: gate))
        try await node.create(label: "Phone", pin: pin)
        let received = root.appendingPathComponent("received/old.txt")
        try Data("synthetic".utf8).write(to: received)
        var locking: Task<Void, Never>?
        if isAlreadyLocking {
            locking = Task { await node.lock() }
            while await gate.arrivals == 0 { try await Task.sleep(for: .milliseconds(5)) }
        }
        let wiping = Task { await node.wipe() }
        while await gate.arrivals == 0 { try await Task.sleep(for: .milliseconds(5)) }
        try await Task.sleep(for: .milliseconds(200))
        XCTAssertNil(try keys.load())
        for name in ["vault.meta", "vault.bin"] {
            XCTAssertFalse(FileManager.default.fileExists(atPath: root.appendingPathComponent("vault/" + name).path))
        }
        XCTAssertTrue(FileManager.default.fileExists(atPath: received.path))
        await gate.open()
        await locking?.value
        await wiping.value
        XCTAssertFalse(FileManager.default.fileExists(atPath: received.path))
        let presence = await node.presence
        XCTAssertEqual(presence, .absent)
    }

    func testTheKeysAreDestroyedBeforeWaitingForAnythingElse() async throws {
        try await assertKeysVanishWhileStoppingHangs(isAlreadyLocking: false)
    }

    func testAWipeDuringALockDestroysTheKeysAndStillWaitsBeforeErasing() async throws {
        try await assertKeysVanishWhileStoppingHangs(isAlreadyLocking: true)
    }

    func testAChangeThatCannotBeSavedIsNotMade() async throws {
        let keys = MemoryDeviceKeys()
        let network = LoopbackNetwork()
        let pin = Pins().main
        let node = try BeemioNode(root: root, deviceKeys: keys, transport: LoopbackTransport(network))
        let otherRoot = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: otherRoot) }
        let other = try BeemioNode(root: otherRoot, deviceKeys: MemoryDeviceKeys(), transport: LoopbackTransport(network))
        try await node.create(label: "Phone", pin: pin)
        try await other.create(label: "Tablet", pin: pin)
        let invite = try await node.createInvite(.contact)
        try await other.pair(code: invite.code)
        for each in [node, other] {
            while await each.current.pairingQuestion == nil { try await Task.sleep(for: .milliseconds(5)) }
            await each.answerPairing(matches: true)
        }
        while await node.current.devices.isEmpty { try await Task.sleep(for: .milliseconds(5)) }
        let person = await node.current.devices[0].id
        let vault = root.appendingPathComponent("vault").path
        try FileManager.default.setAttributes([.posixPermissions: 0o500], ofItemAtPath: vault)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: vault) }
        await assertRefused { try await node.remove(device: person) }
        await assertRefused { try await node.rename("Renamed") }
        try FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: vault)
        try await node.sendText("synthetic", to: person)
        while await other.current.texts.isEmpty { try await Task.sleep(for: .milliseconds(5)) }
        try await node.rename("Tidy")
        let snapshot = await node.current
        XCTAssertEqual(snapshot.devices.map(\.id), [person])
        XCTAssertEqual(snapshot.label, "Tidy")
        try await node.remove(device: person)
        await node.lock()
        let result = try await node.unlock(pin: pin)
        XCTAssertEqual(result, .success)
        let devices = await node.current.devices
        XCTAssertTrue(devices.isEmpty)
        await node.lock()
        await other.lock()
    }

    private func assertRefused(_ change: () async throws -> Void, line: UInt = #line) async {
        do {
            try await change()
            XCTFail("the change was accepted", line: line)
        } catch {}
    }
}
