import BeemioTesting
import Foundation
import StadeCrypto
import XCTest
@testable import BeemioKit

final class Device {
    let root = temporaryFolder()
    let keys = MemoryDeviceKeys()
    let pin = Pins().main
    let clock: TestClock
    let network: LoopbackNetwork
    let wifi: LoopbackWifi
    private(set) var node: BeemioNode

    init(_ network: LoopbackNetwork, clock: TestClock = TestClock(), wifi: LoopbackWifi = LoopbackWifi(LoopbackAir())) throws {
        self.network = network
        self.wifi = wifi
        self.clock = clock
        node = try Self.makeNode(root, keys, network, clock, wifi)
    }

    private static func makeNode(
        _ root: URL, _ keys: MemoryDeviceKeys, _ network: LoopbackNetwork, _ clock: TestClock, _ wifi: LoopbackWifi
    ) throws -> BeemioNode {
        var policy = NodePolicy()
        policy.retryDelay = { _ in .milliseconds(20) }
        policy.beamExpiryCheck = .milliseconds(20)
        policy.saveRetry = .milliseconds(50)
        return try BeemioNode(
            root: root, deviceKeys: keys, transport: LoopbackTransport(network), localNetwork: wifi, policy: policy
        ) { clock.now }
    }

    func restart() async throws {
        await node.lock()
        node = try Self.makeNode(root, keys, network, clock, wifi)
        let result = try await node.unlock(pin: pin)
        XCTAssertEqual(result, .success)
    }

    func wait(_ what: String, line: UInt = #line, _ condition: @escaping (NodeSnapshot) -> Bool) async throws -> NodeSnapshot {
        let limit = ContinuousClock.now + .seconds(20)
        while ContinuousClock.now < limit {
            let snapshot = await node.current
            if condition(snapshot) { return snapshot }
            try await Task.sleep(for: .milliseconds(5))
        }
        XCTFail("timed out waiting for \(what)", line: line)
        throw TransportFailure.unreachable
    }

    func file(_ name: String, _ contents: Data) async throws -> OutboxItem {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try contents.write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }
        return try await node.importFile(url, named: name)
    }

    deinit { try? FileManager.default.removeItem(at: root) }
}

class NodeTestCase: XCTestCase {
    func pair(_ a: Device, _ b: Device, _ kind: PairKind) async throws {
        let invite = try await a.node.createInvite(kind)
        try await b.node.pair(code: invite.code)
        let first = try await a.wait("question on a") { $0.pairingQuestion != nil }
        let second = try await b.wait("question on b") { $0.pairingQuestion != nil }
        XCTAssertEqual(first.pairingQuestion?.code, second.pairingQuestion?.code)
        await a.node.answerPairing(matches: true)
        await b.node.answerPairing(matches: true)
        for device in [a, b] {
            _ = try await device.wait("paired") { if case .paired = $0.pairing { true } else { false } }
        }
    }

    func devices(_ names: [String], _ network: LoopbackNetwork = LoopbackNetwork()) async throws -> [Device] {
        var output = [Device]()
        for name in names {
            let device = try Device(network)
            try await device.node.create(label: name, pin: device.pin)
            output.append(device)
        }
        return output
    }

    func close(_ devices: [Device]) async {
        for device in devices { await device.node.lock() }
    }
}

final class NodeTests: NodeTestCase {
    func testPairingSurvivesRestart() async throws {
        let all = try await devices(["Phone", "Laptop"])
        try await pair(all[0], all[1], .contact)
        let inviteAfterwards = await all[0].node.current.invite
        XCTAssertNil(inviteAfterwards)
        let before = await all[0].node.current
        try await all[0].restart()
        let after = await all[0].node.current
        XCTAssertEqual(after.devices, before.devices)
        XCTAssertEqual(after.beemId, before.beemId)
        XCTAssertEqual(after.devices.map(\.label), ["Laptop"])
        await close(all)
    }

    func testInviteIsSingleUseAndExpires() async throws {
        let all = try await devices(["A", "B", "C"])
        let invite = try await all[0].node.createInvite(.contact)
        let again = try await all[0].node.createInvite(.contact)
        XCTAssertEqual(invite, again)
        try await pair(all[0], all[1], .contact)
        try await all[2].node.pair(code: invite.code)
        _ = try await all[2].wait("refusal") { $0.pairing == .failed(.rejected) }
        let late = try await all[0].node.createInvite(.contact)
        XCTAssertNotEqual(late.code, invite.code)
        all[2].clock.advance(601_000)
        try await all[2].node.pair(code: late.code)
        let expired = await all[2].node.current.pairing
        XCTAssertEqual(expired, .failed(.expiredCode))
        await close(all)
    }

    func testBadCodesAreExplained() async throws {
        let all = try await devices(["A"])
        let own = try await all[0].node.createInvite(.contact)
        for (code, problem) in [("nonsense", PairingProblem.invalidCode), (own.code, .ownCode)] {
            try await all[0].node.pair(code: code)
            let status = await all[0].node.current.pairing
            XCTAssertEqual(status, .failed(problem))
        }
        let beam = try Golden.load("pairing")["beams"].list[0]["code"].text
        try await all[0].node.pair(code: beam)
        let status = await all[0].node.current.pairing
        XCTAssertEqual(status, .failed(.beamLink))
        await close(all)
    }

    func testDifferentCodesAreRefused() async throws {
        let all = try await devices(["A", "B"])
        let invite = try await all[0].node.createInvite(.contact)
        try await all[1].node.pair(code: invite.code)
        for device in all { _ = try await device.wait("question") { $0.pairingQuestion != nil } }
        await all[0].node.answerPairing(matches: false)
        await all[1].node.answerPairing(matches: true)
        for device in all {
            let end = try await device.wait("refusal") { $0.pairing == .failed(.declined) }
            XCTAssertTrue(end.devices.isEmpty)
        }
        await close(all)
    }

    func testMissingTransportIsNeverPresentedAsWorking() async throws {
        let root = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: root) }
        let node = try BeemioNode(root: root, deviceKeys: MemoryDeviceKeys())
        try await node.create(label: "Alone", pin: Pins().main)
        let other = try await devices(["Other"])
        let invite = try await other[0].node.createInvite(.contact)
        try await node.pair(code: invite.code)
        let snapshot = await node.current
        XCTAssertEqual(snapshot.transport, .notIncluded)
        XCTAssertEqual(snapshot.pairing, .failed(.transportMissing))
        do {
            try await node.send([], to: Data(count: 32))
            XCTFail("sending must fail")
        } catch {
            XCTAssertEqual(error as? TransportFailure, .notIncluded)
        }
        let transfers = await node.current.transfers
        XCTAssertTrue(transfers.isEmpty)
        await node.lock()
        await close(other)
    }

    func testFilesArriveAfterApproval() async throws {
        let all = try await devices(["Phone", "Laptop"])
        try await pair(all[0], all[1], .contact)
        let contents = try CoreCrypto.randomBytes(300_000)
        let items = [try await all[0].file("../../evil.sh", contents), try await all[0].file("empty.txt", Data())]
        XCTAssertTrue(items[0].isRisky)
        let peer = try await XCTUnwrapAsync(all[0].node.current.devices.first)
        let id = try await all[0].node.send(items, to: peer.id)
        let asked = try await all[1].wait("offer") { $0.offerQuestion != nil }
        XCTAssertEqual(asked.offerQuestion?.files.count, 2)
        XCTAssertEqual(asked.offerQuestion?.totalBytes, 300_000)
        let before = await all[1].node.receivedFiles()
        XCTAssertTrue(before.isEmpty)
        await all[1].node.answerOffer(accept: true)
        let sent = try await all[0].wait("sent") { $0.transfers.first { $0.id == id }?.status == .done }
        XCTAssertEqual(sent.transfers[0].bytesDone, 300_000)
        _ = try await all[1].wait("received") { $0.transfers.first?.status == .done }
        let files = await all[1].node.receivedFiles()
        XCTAssertEqual(files.count, 2)
        let big = try XCTUnwrap(files.first { $0.size == 300_000 })
        XCTAssertEqual(try Data(contentsOf: big.url), contents)
        XCTAssertTrue(big.url.resolvingSymlinksInPath().path.hasPrefix(all[1].root.resolvingSymlinksInPath().appendingPathComponent("received").path))
        let leftovers = try FileManager.default.contentsOfDirectory(atPath: all[0].root.appendingPathComponent("outbox").path)
        XCTAssertTrue(leftovers.isEmpty)
        await close(all)
    }

    func testDeclinedOfferSavesNothing() async throws {
        let all = try await devices(["Phone", "Laptop"])
        try await pair(all[0], all[1], .contact)
        let peer = try await XCTUnwrapAsync(all[0].node.current.devices.first)
        try await all[0].node.send([try await all[0].file("a.txt", Data("a".utf8))], to: peer.id)
        _ = try await all[1].wait("offer") { $0.offerQuestion != nil }
        await all[1].node.answerOffer(accept: false)
        for device in all { _ = try await device.wait("declined") { $0.transfers.first?.status == .declined } }
        let files = await all[1].node.receivedFiles()
        XCTAssertTrue(files.isEmpty)
        await close(all)
    }

    func testBrokenConnectionResumesWithoutAskingAgain() async throws {
        let network = LoopbackNetwork()
        let all = try await devices(["Phone", "Laptop"], network)
        try await pair(all[0], all[1], .contact)
        let contents = try CoreCrypto.randomBytes(2_000_000)
        let peer = try await XCTUnwrapAsync(all[0].node.current.devices.first)
        await network.cutNextConnections(afterFrames: [12, 9])
        try await all[0].node.send([try await all[0].file("big.bin", contents)], to: peer.id)
        _ = try await all[1].wait("offer") { $0.offerQuestion != nil }
        await all[1].node.answerOffer(accept: true)
        _ = try await all[0].wait("sent") { $0.transfers.first?.status == .done }
        let end = try await all[1].wait("received") { $0.transfers.first?.status == .done }
        XCTAssertEqual(end.transfers.count, 1)
        let files = await all[1].node.receivedFiles()
        XCTAssertEqual(try files.map { try Data(contentsOf: $0.url) }, [contents])
        await close(all)
    }

    func testBothSidesResumeAfterRestart() async throws {
        let network = LoopbackNetwork()
        let all = try await devices(["Phone", "Laptop"], network)
        try await pair(all[0], all[1], .contact)
        let contents = try CoreCrypto.randomBytes(40_000_000)
        let peer = try await XCTUnwrapAsync(all[0].node.current.devices.first)
        try await all[0].node.send([try await all[0].file("big.bin", contents)], to: peer.id)
        _ = try await all[1].wait("offer") { $0.offerQuestion != nil }
        await all[1].node.answerOffer(accept: true)
        _ = try await all[1].wait("some bytes") { ($0.transfers.first?.bytesDone ?? 0) > 1_000_000 }
        await all[0].node.lock()
        await all[1].node.lock()
        let locked = await all[1].node.current
        XCTAssertEqual(locked, { var empty = NodeSnapshot(); empty.transport = .ready; return empty }())
        let staged = try FileManager.default.contentsOfDirectory(atPath: all[1].root.appendingPathComponent("staging").path)
        XCTAssertEqual(staged.count, 2)
        try await all[1].restart()
        try await all[0].restart()
        _ = try await all[0].wait("sent") { $0.transfers.first?.status == .done }
        let end = try await all[1].wait("received") { $0.transfers.first?.status == .done }
        XCTAssertNil(end.offerQuestion)
        let files = await all[1].node.receivedFiles()
        XCTAssertEqual(try files.map { try Data(contentsOf: $0.url) }, [contents])
        await close(all)
    }

    func testCancellingTellsTheOtherSide() async throws {
        for canceller in 0...1 {
            let all = try await devices(["Phone", "Laptop"])
            try await pair(all[0], all[1], .contact)
            let peer = try await XCTUnwrapAsync(all[0].node.current.devices.first)
            try await all[0].node.send([try await all[0].file("big.bin", Data(count: 60_000_000))], to: peer.id)
            _ = try await all[1].wait("offer") { $0.offerQuestion != nil }
            await all[1].node.answerOffer(accept: true)
            let running = try await all[canceller].wait("some bytes") { ($0.transfers.first?.bytesDone ?? 0) > 100_000 }
            await all[canceller].node.cancel(transfer: running.transfers[0].id)
            for device in all { _ = try await device.wait("cancelled") { $0.transfers.first?.status == .cancelled } }
            let files = await all[1].node.receivedFiles()
            XCTAssertTrue(files.isEmpty)
            let staged = try FileManager.default.contentsOfDirectory(atPath: all[1].root.appendingPathComponent("staging").path)
            XCTAssertEqual(staged.filter { $0 != "resume.bin" }, [])
            await close(all)
        }
    }

    func testOwnDevicesShareTheRingAndRemovalPropagates() async throws {
        let all = try await devices(["A", "B", "C"])
        try await pair(all[0], all[1], .ownDevice)
        try await pair(all[1], all[2], .ownDevice)
        await all[0].node.syncDevices()
        let seen = try await all[0].wait("both devices") { $0.devices.count == 2 }
        XCTAssertEqual(seen.devices.map(\.label), ["B", "C"])
        XCTAssertEqual(seen.devices.map(\.isDirect), [true, false])
        await all[2].node.syncDevices()
        try await all[0].node.send([try await all[0].file("a.txt", Data("ring".utf8))], to: seen.devices[1].id)
        _ = try await all[2].wait("offer through the ring") { $0.offerQuestion != nil }
        await all[2].node.answerOffer(accept: true)
        _ = try await all[0].wait("sent") { $0.transfers.first?.status == .done }
        let first = await all[0].node.current
        try await all[1].node.remove(device: first.devices[1].id)
        _ = try await all[0].wait("removal") { $0.devices.map(\.label) == ["B"] }
        await close(all)
    }

    func testARenamedOwnDeviceShowsItsNewName() async throws {
        let all = try await devices(["A", "B"])
        try await pair(all[0], all[1], .ownDevice)
        try await all[1].node.rename("Renamed")
        await all[0].node.syncDevices()
        let first = await all[0].node.current
        XCTAssertEqual(first.devices.map(\.label), ["Renamed"])
        try await all[0].restart()
        let again = await all[0].node.current
        XCTAssertEqual(again.devices.map(\.label), ["Renamed"])
        await close(all)
    }

    func testContactsNeverReceiveTheRing() async throws {
        let all = try await devices(["A", "B"])
        try await pair(all[0], all[1], .contact)
        await all[0].node.syncDevices()
        let first = await all[0].node.current
        XCTAssertEqual(first.devices.map(\.kind), [.contact])
        try await all[0].node.remove(device: first.devices[0].id)
        let after = await all[0].node.current
        XCTAssertTrue(after.devices.isEmpty)
        await close(all)
    }

    func testDuressErasesEverything() async throws {
        let all = try await devices(["A"])
        let duress = all[0].pin + "7"
        let problem = try await all[0].node.setDuressPin(current: all[0].pin, duress: duress)
        XCTAssertNil(problem)
        _ = try await all[0].file("a.txt", Data("a".utf8))
        try Data("old".utf8).write(to: all[0].root.appendingPathComponent("received/old.txt"))
        await all[0].node.lock()
        let result = try await all[0].node.unlock(pin: duress)
        XCTAssertEqual(result, .wiped)
        let presence = await all[0].node.presence
        XCTAssertEqual(presence, .absent)
        for name in ["outbox", "received", "staging"] {
            XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: all[0].root.appendingPathComponent(name).path), [])
        }
    }

    func testNothingReadableIsStoredWhileLocked() async throws {
        let all = try await devices(["Readable label"])
        _ = try await all[0].node.createInvite(.contact)
        await all[0].node.lock()
        do {
            _ = try await all[0].node.createInvite(.contact)
            XCTFail("locked node must refuse")
        } catch {}
        let paths = try FileManager.default.subpathsOfDirectory(atPath: all[0].root.path)
        XCTAssertTrue(paths.contains("vault/vault.bin"))
        for path in paths {
            guard let data = try? Data(contentsOf: all[0].root.appendingPathComponent(path)) else { continue }
            XCTAssertNil(data.range(of: Data("Readable label".utf8)))
        }
    }

    func testImportRefusesFolders() async throws {
        let all = try await devices(["A"])
        do {
            _ = try await all[0].node.importFile(FileManager.default.temporaryDirectory, named: "x")
            XCTFail("folders are not files")
        } catch {
            XCTAssertEqual(error as? NodeStorageFailure, .notRegularFile)
        }
        await close(all)
    }
}
