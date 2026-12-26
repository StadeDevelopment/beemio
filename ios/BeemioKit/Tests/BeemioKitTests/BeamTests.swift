import BeemioTesting
import Foundation
import StadeCrypto
import XCTest
@testable import BeemioKit

final class BeamTests: NodeTestCase {
    private func publish(_ device: Device, _ contents: Data, _ lifetime: BeamLifetime = .tenMinutes) async throws -> String {
        let item = try await device.file("report.pdf", contents)
        try await device.node.createBeam([item], lifetime: lifetime)
        let ready = try await device.wait("link") { $0.beam?.phase == .ready }
        return try XCTUnwrap(ready.beam?.code)
    }

    private func outbox(_ device: Device) throws -> [String] {
        try FileManager.default.contentsOfDirectory(atPath: device.root.appendingPathComponent("outbox").path)
    }

    private func assertClosed(_ device: Device, _ phase: BeamPhase, line: UInt = #line) async throws {
        let ended = try await device.wait("closed beam", line: line) { $0.beam?.phase == phase }
        XCTAssertNil(ended.beam?.code, line: line)
        for _ in 0..<200 where await device.network.privateServices > 0 { try await Task.sleep(for: .milliseconds(10)) }
        let services = await device.network.privateServices
        XCTAssertEqual(services, 0, line: line)
        XCTAssertEqual(try outbox(device), [], line: line)
    }

    func testAStrangerFetchesFilesOnce() async throws {
        let all = try await devices(["Sender", "Stranger", "Late"])
        let contents = try CoreCrypto.randomBytes(200_000)
        let code = try await publish(all[0], contents)
        XCTAssertTrue(code.hasPrefix("BEEMIO:B1:"))
        try await all[1].node.openBeam(code: code)
        let asked = try await all[1].wait("offer") { $0.offerQuestion != nil }
        XCTAssertEqual(asked.offerQuestion?.files.map(\.path), ["report.pdf"])
        XCTAssertEqual(asked.offerQuestion?.peerLabel, "Beam")
        XCTAssertEqual(asked.beamOpening, .connected)
        let own = await all[0].node.current.beemId
        XCTAssertNotEqual(asked.offerQuestion?.peerId, own)
        let before = await all[1].node.receivedFiles()
        XCTAssertTrue(before.isEmpty)
        await all[1].node.answerOffer(accept: true)
        _ = try await all[1].wait("received") { $0.transfers.first?.status == .done && $0.beamOpening == nil }
        try await assertClosed(all[0], .done)
        let files = await all[1].node.receivedFiles()
        XCTAssertEqual(try Data(contentsOf: files[0].url), contents)
        let known = await all[1].node.current.devices
        XCTAssertTrue(known.isEmpty)
        try await all[2].node.openBeam(code: code)
        _ = try await all[2].wait("used link") { $0.beamOpening == .failed(.unreachable) }
        await all[0].node.dismissBeam()
        let dismissed = await all[0].node.current.beam
        XCTAssertNil(dismissed)
        await close(all)
    }

    func testDecliningClosesTheLink() async throws {
        let all = try await devices(["Sender", "Stranger"])
        let code = try await publish(all[0], Data("x".utf8))
        try await all[1].node.openBeam(code: code)
        _ = try await all[1].wait("offer") { $0.offerQuestion != nil }
        await all[1].node.answerOffer(accept: false)
        try await assertClosed(all[0], .done)
        let status = await all[0].node.current.transfers[0].status
        XCTAssertEqual(status, .declined)
        await close(all)
    }

    func testAnUnusedLinkExpires() async throws {
        let all = try await devices(["Sender", "Stranger"])
        let code = try await publish(all[0], Data("x".utf8))
        all[0].clock.advance(601_000)
        try await assertClosed(all[0], .expired)
        all[1].clock.advance(601_000)
        try await all[1].node.openBeam(code: code)
        let status = await all[1].node.current.beamOpening
        XCTAssertEqual(status, .failed(.expiredLink))
        await close(all)
    }

    func testCancellingClosesTheLink() async throws {
        let all = try await devices(["Sender", "Stranger"])
        let code = try await publish(all[0], Data("x".utf8))
        await all[0].node.cancelBeam()
        try await assertClosed(all[0], .cancelled)
        try await all[1].node.openBeam(code: code)
        _ = try await all[1].wait("closed link") { $0.beamOpening == .failed(.unreachable) }
        await close(all)
    }

    func testCancellingWhileTheOtherSideDecides() async throws {
        let all = try await devices(["Sender", "Stranger"])
        let code = try await publish(all[0], Data("x".utf8))
        try await all[1].node.openBeam(code: code)
        _ = try await all[1].wait("offer") { $0.offerQuestion != nil }
        let transfer = await all[0].node.current.transfers[0].id
        await all[0].node.cancel(transfer: transfer)
        try await assertClosed(all[0], .cancelled)
        await all[1].node.answerOffer(accept: true)
        _ = try await all[1].wait("end") { $0.transfers.first?.status.isActive == false && $0.beamOpening == nil }
        let files = await all[1].node.receivedFiles()
        XCTAssertTrue(files.isEmpty)
        await close(all)
    }

    func testABrokenAttemptLeavesTheLinkOpenForAnother() async throws {
        let network = LoopbackNetwork()
        let all = try await devices(["Sender", "Stranger"], network)
        let contents = try CoreCrypto.randomBytes(400_000)
        let code = try await publish(all[0], contents)
        await network.cutNextConnections(afterFrames: [3])
        try await all[1].node.openBeam(code: code)
        _ = try await all[1].wait("offer") { $0.offerQuestion != nil }
        await all[1].node.answerOffer(accept: true)
        let retry = try await all[0].wait("retry") { $0.beam?.needsRetry == true }
        XCTAssertEqual(retry.beam?.code, code)
        _ = try await all[1].wait("failure") { $0.transfers.first?.status == .failed && $0.beamOpening == nil }
        try await all[1].node.openBeam(code: code)
        _ = try await all[1].wait("second offer") { $0.offerQuestion != nil }
        await all[1].node.answerOffer(accept: true)
        try await assertClosed(all[0], .done)
        let files = await all[1].node.receivedFiles()
        XCTAssertEqual(files.map(\.size), [400_000])
        await close(all)
    }

    func testLockingClosesTheLink() async throws {
        let all = try await devices(["Sender"])
        _ = try await publish(all[0], Data("x".utf8), .oneDay)
        await all[0].node.lock()
        let services = await all[0].network.privateServices
        XCTAssertEqual(services, 0)
        XCTAssertEqual(try outbox(all[0]), [])
        let beam = await all[0].node.current.beam
        XCTAssertNil(beam)
    }

    func testWrongClientKeyAndWrongCodesAreRefused() async throws {
        let all = try await devices(["Sender", "Stranger"])
        let code = try await publish(all[0], Data("x".utf8))
        let real = try XCTUnwrap(BeamLink(decoding: code))
        let forged = try BeamLink(
            onionKey: real.onionKey, clientAuthorization: BeemioCrypto.randomKey(), psk: real.psk,
            senderFingerprint: real.senderFingerprint, expiresAt: real.expiresAt
        ).encoded()
        try await all[1].node.openBeam(code: forged)
        _ = try await all[1].wait("refusal") { $0.beamOpening == .failed(.unreachable) }
        let guessed = try BeamLink(
            onionKey: real.onionKey, clientAuthorization: real.clientAuthorization, psk: BeemioCrypto.randomKey(),
            senderFingerprint: real.senderFingerprint, expiresAt: real.expiresAt
        ).encoded()
        await all[1].node.clearBeamOpening()
        try await all[1].node.openBeam(code: guessed)
        _ = try await all[1].wait("rejection") { $0.beamOpening == .failed(.rejected) }
        let still = await all[0].node.current.beam?.phase
        XCTAssertEqual(still, .ready)
        let pairing = try await all[0].node.createInvite(.contact)
        for (text, problem) in [("nonsense", BeamProblem.invalidLink), (pairing.code, .pairingCode)] {
            try await all[1].node.openBeam(code: text)
            let status = await all[1].node.current.beamOpening
            XCTAssertEqual(status, .failed(problem))
        }
        await close(all)
    }

    func testMissingTransportCreatesNoLinkAndOpensNone() async throws {
        let root = temporaryFolder()
        defer { try? FileManager.default.removeItem(at: root) }
        let node = try BeemioNode(root: root, deviceKeys: MemoryDeviceKeys())
        try await node.create(label: "Alone", pin: Pins().main)
        let source = root.appendingPathComponent("source")
        try Data("x".utf8).write(to: source)
        let item = try await node.importFile(source, named: "a.txt")
        for attempt in [
            { try await node.createBeam([item], lifetime: .oneHour) },
            { try await node.sendText("hello", to: Data(count: 32)) }
        ] as [() async throws -> UUID] {
            do {
                _ = try await attempt()
                XCTFail("must fail without a transport")
            } catch {
                XCTAssertEqual(error as? TransportFailure, .notIncluded)
            }
        }
        let other = try await devices(["Sender"])
        let code = try await publish(other[0], Data("x".utf8))
        try await node.openBeam(code: code)
        let snapshot = await node.current
        XCTAssertEqual(snapshot.beamOpening, .failed(.transportMissing))
        XCTAssertNil(snapshot.beam)
        XCTAssertTrue(snapshot.transfers.isEmpty)
        await node.lock()
        await close(other)
    }
}
