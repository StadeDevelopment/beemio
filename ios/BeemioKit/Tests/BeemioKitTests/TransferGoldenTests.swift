import BeemioTesting
import Foundation
import StadeCrypto
import StadeStorage
import XCTest
@testable import BeemioKit

final class TransferGoldenTests: XCTestCase {
    func testMessagesMatchKotlin() throws {
        let golden = try Golden.load("messages")
        let entries = golden["offer"]["entries"].list.map { ManifestEntry(path: $0["path"].text, size: $0["size"].int64, hash: $0["hash"].data) }
        let offer = TransferOffer(identifier: golden["offer"]["id"].data, entries: entries, note: golden["offer"]["note"].text)
        var expected: [String: TransferMessage] = [
            "offer": .offer(offer),
            "accept": .accept([.skip, EntryDecision(state: .send, offset: 65536), EntryDecision(state: .delivered), EntryDecision(state: .failed), .send]),
            "fileEnd": .fileEnd(index: 3),
            "resultOk": .fileResult(index: 1, succeeded: true),
            "resultFailed": .fileResult(index: 2, succeeded: false),
            "cancel1": .cancel(.user),
            "cancel2": .cancel(.failure),
            "done": .done
        ]
        for code in 1...5 { expected["decline\(code)"] = .decline(DeclineReason(rawValue: UInt8(code))!) }
        let encoded = try XCTUnwrap(golden["encoded"].value as? [String: Any])
        XCTAssertEqual(Set(encoded.keys), Set(expected.keys).union(["chunk"]))
        for (name, message) in expected {
            XCTAssertEqual(try message.encoded(), golden["encoded"][name].data, name)
            XCTAssertEqual(try TransferMessage(decoding: golden["encoded"][name].data), message, name)
        }
        guard case .chunk(let index, let offset, let data) = try TransferMessage(decoding: golden["encoded"]["chunk"].data) else { return XCTFail("chunk") }
        XCTAssertEqual(index, 4095)
        XCTAssertEqual(offset, 1 << 40)
        XCTAssertEqual(data.count, 100)
    }

    func testDecoderAgreesWithKotlinOnDamagedMessages() throws {
        let cases = try Golden.load("messages")["decoding"].list
        XCTAssertGreaterThan(cases.count, 500)
        for item in cases {
            let decoded = try? TransferMessage(decoding: item["bytes"].data).encoded()
            XCTAssertEqual(decoded, item["result"].optionalData, item["bytes"].text.prefix(80).description)
        }
    }

    func testTextMessagesMatchKotlin() throws {
        let golden = try Golden.load("messages")
        for item in golden["text"].list {
            XCTAssertEqual(try TextMessage.encoded(item["text"].text), item["bytes"].data)
            XCTAssertEqual(try TextMessage.decode(item["bytes"].data), item["decoded"].text)
        }
        for item in golden["textRejected"].list { XCTAssertThrowsError(try TextMessage.decode(item.data)) }
        XCTAssertThrowsError(try TextMessage.encoded(""))
    }

    func testFileNamesMatchKotlin() throws {
        let golden = try Golden.load("names")
        for item in golden["cases"].list {
            let raw = item["raw"].list.map { UInt16($0.int) }
            let text = String(decoding: raw, as: UTF16.self)
            XCTAssertEqual(FileNames.segment(units: raw), item["segment"].text, text)
            XCTAssertEqual(FileNames.relativePath(units: raw), item["path"].list.map(\.text), text)
            XCTAssertEqual(FileNames.isRisky(text), item["risky"].bool, text)
        }
        let taken = Set(golden["taken"].list.map(\.text))
        for item in golden["unique"].list {
            XCTAssertEqual(FileNames.unique(item["name"].text, isTaken: taken.contains), item["result"].text)
        }
    }

    private struct Fixture {
        let files: [MemoryFile]
        let golden: Golden
        let people: TestPeople
        let folder = temporaryFolder()
        let clock = TestClock()

        init() throws {
            golden = try Golden.load("transfers")
            people = try TestPeople()
            let bytes = SeededBytes("transfers")
            files = try golden["files"].list.map { item in
                let size = item["size"].int
                let contents = item["path"].text == "last.txt" ? Data("end".utf8) : try bytes.next(size)
                XCTAssertEqual(try BeemioCrypto.hash(contents), item["hash"].data)
                return MemoryFile(path: item["path"].text, contents: contents)
            }
        }

        func receiver() throws -> TransferReceiver {
            let staging = try ProtectedDirectory(url: folder.appendingPathComponent("staging"))
            let store = IncomingStore(staging: staging, received: try ProtectedDirectory(url: folder.appendingPathComponent("received")))
            let clock = clock
            return TransferReceiver(store: store, journal: ResumeJournal(directory: staging, key: SecretBytes(copying: Data(repeating: 5, count: 32))) { clock.now })
        }

        func session(_ name: String) -> Golden { golden["sessions"].list.first { $0["name"].text == name }! }

        func channels(_ session: Golden) async -> (SecureChannel, SecureChannel, PipeEnd, PipeEnd) {
            let (left, right) = await PipeEnd.pair()
            let a = session["senderKey"].data
            let b = session["receiverKey"].data
            return (
                SecureChannel(connection: left, keys: sessionKeys(send: a, receive: b, peer: people.bob.publicIdentity)),
                SecureChannel(connection: right, keys: sessionKeys(send: b, receive: a, peer: people.alice.publicIdentity)),
                left, right
            )
        }

        func received(_ path: String) -> Data? {
            try? Data(contentsOf: folder.appendingPathComponent("received").appendingPathComponent(path))
        }

        func cleanUp() { try? FileManager.default.removeItem(at: folder) }
    }

    private func run(
        _ fixture: Fixture, _ name: String, accept: Set<Int>, receiver: TransferReceiver, hashes: [Data]? = nil, cutAfter: Int? = nil,
        onOffer: @escaping @Sendable (IncomingOffer) -> Void = { _ in }
    ) async throws -> (SendOutcome, ReceiveOutcome, PipeEnd, PipeEnd) {
        let (sending, receiving, left, right) = await fixture.channels(fixture.session(name))
        if let cutAfter { await right.cut(afterReceiving: cutAfter) }
        let offer = try TransferSender.offer(
            files: fixture.files, hashes: hashes ?? fixture.files.map { try BeemioCrypto.hash($0.contents) }, note: "not",
            identifier: fixture.golden["transferId"].data
        )
        if hashes == nil { XCTAssertEqual(offer, fixture.golden["offer"].data) }
        async let sent = TransferSender().send(sending, files: fixture.files, offer: offer)
        let first = try await receiving.receive()
        let outcome = try await receiver.receive(receiving, offer: XCTUnwrapAsync(first)) { offer in
            onOffer(offer)
            return .accept(accept)
        }
        await receiving.close()
        return (try await sent, outcome, left, right)
    }

    private func assertWire(_ session: Golden, _ left: PipeEnd, _ right: PipeEnd, line: UInt = #line) async throws {
        var opener = FrameOpener(key: session["senderKey"].secret)
        var reverse = FrameOpener(key: session["receiverKey"].secret)
        let sent = await left.sent
        XCTAssertEqual(try BeemioCrypto.hash(sent.reduce(into: Data()) { $0.append($1) }), session["wireDigest"].data, line: line)
        let digests = try sent.map { try BeemioCrypto.hash(opener.open($0)) }
        XCTAssertEqual(digests, session["senderFrames"].list.map { $0["digest"].data }, line: line)
        let answers = try await right.sent.map { try reverse.open($0) }
        XCTAssertEqual(answers, session["receiverFrames"].list.map(\.data), line: line)
    }

    func testCompleteTransferMatchesKotlinOnTheWire() async throws {
        let fixture = try Fixture()
        defer { fixture.cleanUp() }
        let (sent, received, left, right) = try await run(fixture, "complete", accept: [0, 1, 2, 3], receiver: fixture.receiver())
        XCTAssertEqual(sent, .completed(delivered: [0, 1, 2, 3], failed: []))
        guard case .completed(let saved, let failed) = received else { return XCTFail("not completed") }
        XCTAssertEqual(saved.count, 4)
        XCTAssertTrue(failed.isEmpty)
        try await assertWire(fixture.session("complete"), left, right)
        for file in fixture.files { XCTAssertEqual(fixture.received(file.path), file.contents) }
    }

    func testSubsetMatchesKotlinOnTheWire() async throws {
        let fixture = try Fixture()
        defer { fixture.cleanUp() }
        let (sent, _, left, right) = try await run(fixture, "subset", accept: [1, 3], receiver: fixture.receiver())
        XCTAssertEqual(sent, .completed(delivered: [1, 3], failed: []))
        try await assertWire(fixture.session("subset"), left, right)
        XCTAssertNil(fixture.received("first.bin"))
    }

    func testWrongHashMatchesKotlinOnTheWire() async throws {
        let fixture = try Fixture()
        defer { fixture.cleanUp() }
        var hashes = try fixture.files.map { try BeemioCrypto.hash($0.contents) }
        hashes[1] = Data(count: 32)
        let (sent, received, left, right) = try await run(fixture, "wrongHash", accept: [0, 1, 2, 3], receiver: fixture.receiver(), hashes: hashes)
        XCTAssertEqual(sent, .completed(delivered: [0, 2, 3], failed: [1]))
        guard case .completed(_, let failed) = received else { return XCTFail("not completed") }
        XCTAssertEqual(failed, [1])
        try await assertWire(fixture.session("wrongHash"), left, right)
        XCTAssertNil(fixture.received("klasör/video.mp4"))
    }

    func testResumeAfterRestartMatchesKotlinOnTheWire() async throws {
        let fixture = try Fixture()
        defer { fixture.cleanUp() }
        let (sent, received, _, _) = try await run(fixture, "cut", accept: [0, 1, 2, 3], receiver: fixture.receiver(), cutAfter: 6)
        guard case .interrupted = sent else { return XCTFail("sender must see an interruption, got \(sent)") }
        XCTAssertEqual(received, .parked)
        XCTAssertEqual(
            try TransferReceiver.resumeKey(sender: fixture.people.alice.publicIdentity, offer: fixture.golden["offer"].data),
            fixture.golden["resumeKey"].text
        )
        let resumed = LockedFlag()
        let (finished, _, left, right) = try await run(fixture, "resumed", accept: [], receiver: fixture.receiver()) { resumed.set($0.isResumed) }
        XCTAssertTrue(resumed.value)
        XCTAssertEqual(finished, .completed(delivered: [0, 1, 2, 3], failed: []))
        try await assertWire(fixture.session("resumed"), left, right)
        for file in fixture.files { XCTAssertEqual(fixture.received(file.path), file.contents) }
    }
}

final class LockedFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var stored = false
    var value: Bool { lock.withLock { stored } }
    func set(_ value: Bool) { lock.withLock { stored = value } }
}
