import BeemioTesting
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

struct Pins {
    let main: String
    let other: String

    init() {
        let first = Int.random(in: 10_000_000...49_999_999)
        main = String(first)
        other = String(first + Int.random(in: 1...40_000_000))
    }
}
