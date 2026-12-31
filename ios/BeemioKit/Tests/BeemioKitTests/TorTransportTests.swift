import BeemioTesting
import Foundation
import StadeTor
import XCTest
@testable import BeemioKit

final class TorTransportTests: NodeTestCase {
    private func wait(_ node: BeemioNode, line: UInt = #line, for state: TransportState) async throws {
        for _ in 0..<1000 {
            if await node.current.connection == state { return }
            try await Task.sleep(for: .milliseconds(5))
        }
        XCTFail("never became \(state)", line: line)
    }

    func testNodeFollowsTheTransportWhileItIsUnlocked() async throws {
        let root = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: root) }
        let transport = StagedTransport(LoopbackNetwork())
        let node = try BeemioNode(root: root, deviceKeys: MemoryDeviceKeys(), transport: transport)
        await node.suspend()
        try await node.create(label: "Phone", pin: Pins().main)
        for state in [TransportState.starting(percent: 40), .publishing, .online, .failed(.clock)] {
            await transport.show(state)
            try await wait(node, for: state)
        }
        await node.suspend()
        try await wait(node, for: .suspended)
        await node.resume()
        try await wait(node, for: .online)
        await node.lock()
        await transport.show(.online)
        await node.resume()
        let locked = await node.current.connection
        XCTAssertEqual(locked, .off)
        let calls = await transport.calls
        XCTAssertEqual(calls, ["listen", "suspend", "resume", "stop"])
    }

    func testWipeRemovesTheTorDirectory() async throws {
        let root = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: root) }
        let node = try BeemioNode(root: root, deviceKeys: MemoryDeviceKeys())
        try await node.create(label: "Phone", pin: Pins().main)
        let tor = root.appendingPathComponent("tor", isDirectory: true)
        try FileManager.default.createDirectory(at: tor, withIntermediateDirectories: true)
        try Data("state".utf8).write(to: tor.appendingPathComponent("state"))
        await node.wipe()
        XCTAssertFalse(FileManager.default.fileExists(atPath: tor.path))
    }

    func testServiceKeyHasTheAddressOfTheOnionIdentity() throws {
        let identity = try OnionIdentity.generate()
        let key = try OnionServiceKey(seed: identity.seed)
        XCTAssertEqual(key.publicKey, identity.publicKey)
        XCTAssertEqual(key.label + ".onion", try identity.address)
    }

    func testNothingIsDialedWhileTorIsStopped() async throws {
        let root = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: root) }
        let transport = TorTransport(root: root)
        let peer = try OnionIdentity.generate().publicKey
        do {
            _ = try await transport.dial(onionKey: peer)
            XCTFail("dialed without Tor")
        } catch {
            XCTAssertEqual(error as? TransportFailure, .unreachable)
        }
        do {
            _ = try await transport.openPrivateService(authorizedClient: peer)
            XCTFail("published without Tor")
        } catch {
            XCTAssertEqual(error as? TransportFailure, .unreachable)
        }
    }
}
