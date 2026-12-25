import Foundation
import StadeCrypto
import StadeStorage
@testable import BeemioKit

struct Golden: @unchecked Sendable {
    let value: Any?

    init(_ value: Any?) {
        self.value = value is NSNull ? nil : value
    }

    static func load(_ name: String) throws -> Golden {
        let url = Bundle.module.url(forResource: name, withExtension: "json", subdirectory: "Golden")!
        return Golden(try JSONSerialization.jsonObject(with: Data(contentsOf: url)))
    }

    subscript(_ key: String) -> Golden { Golden((value as? [String: Any])?[key]) }
    var list: [Golden] { (value as! [Any]).map(Golden.init) }
    var text: String { value as! String }
    var data: Data { Data(hexadecimal: text)! }
    var optionalData: Data? { (value as? String).flatMap { Data(hexadecimal: $0) } }
    var optionalText: String? { value as? String }
    var int: Int { (value as! NSNumber).intValue }
    var int64: Int64 { (value as! NSNumber).int64Value }
    var bool: Bool { (value as! NSNumber).boolValue }
    var secret: SecretBytes { SecretBytes(copying: data) }
}

extension SecretBytes {
    var bytes: Data { try! withData { Data($0) } }
}

struct TestPeople {
    let alice: LocalIdentity
    let bob: LocalIdentity
    let carol: LocalIdentity

    init() throws {
        let golden = try Golden.load("identities")
        alice = try .importing(record: golden["alice"]["record"].data)
        bob = try .importing(record: golden["bob"]["record"].data)
        carol = try .importing(record: golden["carol"]["record"].data)
    }
}

final class SeededBytes {
    private let seed: Data
    private var block: UInt64 = 0
    private var buffer = Data()

    init(_ seed: String) {
        self.seed = Data(seed.utf8)
    }

    func next(_ count: Int) throws -> Data {
        while buffer.count < count {
            buffer += try BeemioCrypto.hash(seed, bigEndianBytes(block))
            block += 1
        }
        let output = Data(buffer.prefix(count))
        buffer = Data(buffer.dropFirst(count))
        return output
    }
}

actor PipeEnd: Connection {
    private var inbox = [Data]()
    private var waiter: CheckedContinuation<Data?, Never>?
    private var other: PipeEnd?
    private var isClosed = false
    private(set) var sent = [Data]()
    private var budget: Int?

    static func pair() async -> (PipeEnd, PipeEnd) {
        let left = PipeEnd()
        let right = PipeEnd()
        await left.connect(right)
        await right.connect(left)
        return (left, right)
    }

    private func connect(_ other: PipeEnd) {
        self.other = other
    }

    func cut(afterReceiving count: Int) {
        budget = count
    }

    func send(_ frame: Data) async throws {
        guard !isClosed, let other else { throw TransportFailure.connectionLost }
        sent.append(frame)
        guard await other.deliver(frame) else { throw TransportFailure.connectionLost }
    }

    func receive() async throws -> Data? {
        if let budget {
            guard budget > 0 else {
                await close()
                return nil
            }
            self.budget = budget - 1
        }
        if !inbox.isEmpty { return inbox.removeFirst() }
        if isClosed { return nil }
        return await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                if Task.isCancelled { continuation.resume(returning: nil) } else { waiter = continuation }
            }
        } onCancel: {
            Task { await self.wake() }
        }
    }

    func close() async {
        guard !isClosed else { return }
        isClosed = true
        wake()
        let other = other
        self.other = nil
        await other?.peerClosed()
    }

    private func peerClosed() {
        isClosed = true
        other = nil
        if inbox.isEmpty { wake() }
    }

    private func wake() {
        waiter?.resume(returning: nil)
        waiter = nil
    }

    private func deliver(_ frame: Data) -> Bool {
        guard !isClosed else { return false }
        if let waiter {
            self.waiter = nil
            waiter.resume(returning: frame)
        } else {
            inbox.append(frame)
        }
        return true
    }
}

struct MemoryFile: OutgoingFile {
    let path: String
    let contents: Data
    var size: Int64 { Int64(contents.count) }

    func open(at offset: Int64) async throws -> any OutgoingReader {
        MemoryReader(rest: Data(contents.dropFirst(Int(offset))))
    }

    private actor MemoryReader: OutgoingReader {
        private var rest: Data

        init(rest: Data) {
            self.rest = rest
        }

        func read(upTo count: Int) -> Data {
            let output = Data(rest.prefix(count))
            rest = Data(rest.dropFirst(count))
            return output
        }

        func close() {}
    }
}

final class TestClock: @unchecked Sendable {
    private let lock = NSLock()
    private var value: Int64

    init(_ value: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) {
        self.value = value
    }

    var now: Int64 { lock.withLock { value } }
    func advance(_ milliseconds: Int64) { lock.withLock { value += milliseconds } }
}

func temporaryFolder() -> URL {
    FileManager.default.temporaryDirectory.appendingPathComponent("beemio-tests-" + UUID().uuidString, isDirectory: true)
}

func sessionKeys(send: Data, receive: Data, peer: PublicIdentity, mode: HandshakeMode = .trusted, binding: Data = Data(count: 32)) -> SessionKeys {
    SessionKeys(
        send: SecretBytes(copying: send), receive: SecretBytes(copying: receive), channelBinding: SecretBytes(copying: binding),
        peer: peer, mode: mode, candidateReference: nil
    )
}
