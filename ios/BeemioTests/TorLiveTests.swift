import BeemioKit
import CryptoKit
import Foundation
import StadeCrypto
import XCTest
@testable import Beemio

@MainActor
final class TorLiveTests: XCTestCase {
    private func wait(_ what: String, _ limit: Duration = .seconds(600), _ condition: () -> Bool) async throws {
        let start = ContinuousClock.now
        while !condition() {
            guard start.duration(to: .now) < limit else {
                XCTFail("timed out waiting for \(what)")
                throw CancellationError()
            }
            try await Task.sleep(for: .milliseconds(100))
        }
        print("LIVE \(what): \(start.duration(to: .now).formatted(.units(allowed: [.seconds], fractionalPart: .show(length: 1))))")
    }

    func testFilesTravelToAndFromTheDesktopBuildOverTor() async throws {
        guard let path = ProcessInfo.processInfo.environment["BEEMIO_TOR_PEER"] else { throw XCTSkip("needs BEEMIO_TOR_PEER") }
        let peer = URL(fileURLWithPath: path)
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("beemio-" + UUID().uuidString)
        let phone = Phone(nil, transport: TorTransport(root: root))
        defer { try? FileManager.default.removeItem(at: root) }
        let model = phone.model
        await phone.create("iPhone")
        try await wait("reachable") { model.snapshot.connection == .online }
        let code = peer.appendingPathComponent("code.txt")
        try await wait("code") { FileManager.default.fileExists(atPath: code.path) }
        try await Task.sleep(for: .seconds(1))
        let invite = try String(contentsOf: code, encoding: .utf8)
        await model.perform { try await $0.pair(code: invite) }
        try await wait("pairing question") {
            if case .failed(let problem) = model.snapshot.pairing { XCTFail("pairing failed: \(problem)") }
            return model.snapshot.pairingQuestion != nil
        }
        print("LIVE code on iPhone: \(model.snapshot.pairingQuestion?.code ?? "")")
        await model.perform { await $0.answerPairing(matches: true) }
        try await wait("paired") { model.snapshot.devices.count == 1 }
        try await wait("offer from desktop") { model.snapshot.offerQuestion != nil }
        await model.perform { await $0.answerOffer(accept: true) }
        try await wait("files from desktop") { model.received.count == 2 }
        for file in model.received {
            let original = try Data(contentsOf: peer.appendingPathComponent("fixtures").appendingPathComponent(file.path))
            XCTAssertEqual(SHA256.hash(data: try Data(contentsOf: file.url)), SHA256.hash(data: original))
        }
        model.autoLockSeconds = 900
        model.enterBackground()
        try await wait("suspended") { model.snapshot.connection == .suspended }
        try await Task.sleep(for: .seconds(10))
        model.enterForeground()
        try await wait("reachable again") { model.snapshot.connection == .online }
        let contents = try CoreCrypto.randomBytes(1_500_000)
        try await phone.add("from-phone.bin", contents)
        await model.send(to: model.snapshot.devices[0].id)
        try await wait("file sent to desktop") { model.snapshot.transfers.first { $0.direction == .outgoing }?.status == .done }
        let arrived = peer.appendingPathComponent("Mac/downloads/from-phone.bin")
        XCTAssertEqual(try Data(contentsOf: arrived), contents)
        await phone.cleanUp()
    }
}
