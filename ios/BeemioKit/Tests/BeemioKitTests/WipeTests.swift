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
}
