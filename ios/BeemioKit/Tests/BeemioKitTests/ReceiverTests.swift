import BeemioTesting
import Foundation
import StadeCrypto
import StadeStorage
import XCTest
@testable import BeemioKit

final class ReceiverTests: XCTestCase {
    private let folder = temporaryFolder()
    private var clock = TestClock()

    override func setUp() {
        clock = TestClock()
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: folder)
    }

    private func journal() throws -> ResumeJournal {
        let clock = clock
        return ResumeJournal(directory: try ProtectedDirectory(url: folder.appendingPathComponent("staging")), key: SecretBytes(copying: Data(repeating: 1, count: 32))) { clock.now }
    }

    private func receiver(free: Int64 = .max / 4) throws -> TransferReceiver {
        var store = IncomingStore(
            staging: try ProtectedDirectory(url: folder.appendingPathComponent("staging")),
            received: try ProtectedDirectory(url: folder.appendingPathComponent("received"))
        )
        store.freeBytes = { _ in free }
        return TransferReceiver(store: store, journal: try journal())
    }

    private func exchange(
        _ receiver: TransferReceiver, _ messages: [TransferMessage], entries: [ManifestEntry]
    ) async throws -> (Result<ReceiveOutcome, any Error>, [TransferMessage]) {
        let people = try TestPeople()
        let (left, right) = await PipeEnd.pair()
        let a = Data(repeating: 1, count: 32)
        let b = Data(repeating: 2, count: 32)
        let sending = SecureChannel(connection: left, keys: sessionKeys(send: a, receive: b, peer: people.bob.publicIdentity))
        let receiving = SecureChannel(connection: right, keys: sessionKeys(send: b, receive: a, peer: people.alice.publicIdentity))
        for message in messages { try await sending.send(message.encoded()) }
        let expectedAnswers = 1 + messages.filter { if case .fileEnd = $0 { true } else { false } }.count
        let listening = Task {
            for _ in 0..<expectedAnswers { _ = try await sending.receive() }
            await sending.close()
        }
        let offer = try TransferMessage.offer(TransferOffer(identifier: Data(count: 16), entries: entries, note: "")).encoded()
        let result: Result<ReceiveOutcome, any Error>
        do {
            result = .success(try await receiver.receive(receiving, offer: offer) { .accept(Set($0.entries.map(\.index))) })
        } catch {
            result = .failure(error)
        }
        try? await listening.value
        var opener = FrameOpener(key: SecretBytes(copying: b))
        let answers = try await right.sent.map { try TransferMessage(decoding: opener.open($0)) }
        return (result, answers)
    }

    private func entry(_ path: String, _ contents: Data) throws -> ManifestEntry {
        ManifestEntry(path: path, size: Int64(contents.count), hash: try BeemioCrypto.hash(contents))
    }

    private func names(_ directory: String) -> [String] {
        ((try? FileManager.default.contentsOfDirectory(atPath: folder.appendingPathComponent(directory).path)) ?? []).filter { $0 != "resume.bin" }
    }

    func testProtocolViolationsLeaveNothingBehind() async throws {
        let data = Data("hello".utf8)
        let item = try entry("a.txt", data)
        let violations: [[TransferMessage]] = [
            [.chunk(index: 1, offset: 0, data: data)],
            [.chunk(index: 0, offset: 3, data: data)],
            [.chunk(index: 0, offset: 0, data: data + data)],
            [.chunk(index: 0, offset: 0, data: Data("he".utf8)), .fileEnd(index: 0)],
            [.done],
            [.accept([.send])]
        ]
        for messages in violations {
            let (result, _) = try await exchange(try receiver(), messages, entries: [item])
            guard case .failure(let error) = result else { return XCTFail("accepted \(messages)") }
            XCTAssertTrue(error is ProtocolFailure)
            XCTAssertEqual(names("received"), [])
            XCTAssertEqual(names("staging"), [])
        }
    }

    func testHostilePathsStayInside() async throws {
        let data = Data("x".utf8)
        let messages: [TransferMessage] = [.chunk(index: 0, offset: 0, data: data), .fileEnd(index: 0), .done]
        for path in ["../../out.txt", "/etc/out.txt", "a/../../../out.txt", "..\\..\\out.txt"] {
            let (result, _) = try await exchange(try receiver(), messages, entries: [try entry(path, data)])
            guard case .success(.completed(let saved, _)) = result else { return XCTFail(path) }
            XCTAssertEqual(saved.count, 1)
        }
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.appendingPathComponent("out.txt").path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.deletingLastPathComponent().appendingPathComponent("out.txt").path))
    }

    func testSymbolicLinkInReceivedFolderIsNotFollowed() async throws {
        let data = Data("x".utf8)
        let receiver = try receiver()
        let outside = folder.appendingPathComponent("outside")
        try FileManager.default.createDirectory(at: outside, withIntermediateDirectories: true)
        try FileManager.default.createSymbolicLink(at: folder.appendingPathComponent("received/link"), withDestinationURL: outside)
        let messages: [TransferMessage] = [.chunk(index: 0, offset: 0, data: data), .fileEnd(index: 0), .done]
        _ = try await exchange(receiver, messages, entries: [try entry("link/a.txt", data)])
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: outside.path), [])
    }

    func testExistingFilesAreKept() async throws {
        let data = Data("x".utf8)
        let messages: [TransferMessage] = [.chunk(index: 0, offset: 0, data: data), .fileEnd(index: 0), .done]
        for _ in 0..<2 { _ = try await exchange(try receiver(), messages, entries: [try entry("a.txt", data)]) }
        XCTAssertEqual(names("received").count, 2)
    }

    func testFullDiskDeclines() async throws {
        let (result, answers) = try await exchange(try receiver(free: IncomingStore.spaceMargin + 5), [], entries: [try entry("a.txt", Data("hello".utf8))])
        guard case .success(.declined) = result else { return XCTFail("must decline") }
        XCTAssertEqual(answers, [.decline(.tooLarge)])
    }

    func testParkedTransferExpires() async throws {
        let data = Data("hello".utf8)
        let first: [TransferMessage] = [.chunk(index: 0, offset: 0, data: Data("he".utf8))]
        let (parked, _) = try await exchange(try receiver(), first, entries: [try entry("a.txt", data)])
        guard case .success(.parked) = parked else { return XCTFail("must park") }
        XCTAssertEqual(names("staging").count, 1)
        let staged = try Data(contentsOf: folder.appendingPathComponent("staging").appendingPathComponent(XCTUnwrap(names("staging").first)))
        XCTAssertNil(staged.range(of: Data("he".utf8)))
        let kept = try await journal().count
        XCTAssertEqual(kept, 1)
        clock.advance(ResumeJournal.lifetimeMilliseconds + 5000)
        let expired = try await journal().count
        XCTAssertEqual(expired, 0)
        XCTAssertEqual(names("staging"), [])
    }

    func testParkedTransferContinuesAtItsOffset() async throws {
        let data = Data("hello".utf8)
        let item = try entry("a.txt", data)
        _ = try await exchange(try receiver(), [.chunk(index: 0, offset: 0, data: Data("he".utf8))], entries: [item])
        let (result, answers) = try await exchange(
            try receiver(), [.chunk(index: 0, offset: 2, data: Data("llo".utf8)), .fileEnd(index: 0), .done], entries: [item]
        )
        guard case .success(.completed) = result else { return XCTFail("must complete") }
        XCTAssertEqual(answers, [.accept([EntryDecision(state: .send, offset: 2)]), .fileResult(index: 0, succeeded: true)])
        XCTAssertEqual(try Data(contentsOf: folder.appendingPathComponent("received/a.txt")), data)
    }

    func testTamperedJournalIsIgnored() async throws {
        let item = try entry("a.txt", Data("hello".utf8))
        _ = try await exchange(try receiver(), [.chunk(index: 0, offset: 0, data: Data("he".utf8))], entries: [item])
        let file = folder.appendingPathComponent("staging/resume.bin")
        var bytes = try Data(contentsOf: file)
        bytes[bytes.count - 1] ^= 1
        try bytes.write(to: file)
        let count = try await journal().count
        XCTAssertEqual(count, 0)
        XCTAssertEqual(names("staging"), [])
    }

    func testJournalKeepsAtMostEightTransfers() async throws {
        for index in 0..<10 {
            _ = try await exchange(
                try receiver(), [.chunk(index: 0, offset: 0, data: Data("he".utf8))], entries: [try entry("\(index).txt", Data("hello".utf8))]
            )
        }
        let count = try await journal().count
        XCTAssertEqual(count, ResumeJournal.capacity)
        XCTAssertEqual(names("staging").count, ResumeJournal.capacity)
    }
}
