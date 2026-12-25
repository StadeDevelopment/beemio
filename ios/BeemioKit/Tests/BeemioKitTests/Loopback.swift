import Foundation
import StadeCrypto
@testable import BeemioKit

actor LoopbackNetwork {
    private var listeners = [Data: AsyncStream<any Connection>.Continuation]()
    private var cuts = [Int]()
    private(set) var dialed = 0

    func cutNextConnections(afterFrames frames: [Int]) {
        cuts += frames
    }

    func attach(_ key: Data) -> AsyncStream<any Connection> {
        let (stream, continuation) = AsyncStream.makeStream(of: (any Connection).self)
        listeners[key] = continuation
        return stream
    }

    func detach(_ key: Data) {
        listeners.removeValue(forKey: key)?.finish()
    }

    func dial(_ key: Data) async throws -> any Connection {
        guard let listener = listeners[key] else { throw TransportFailure.unreachable }
        dialed += 1
        let (left, right) = await PipeEnd.pair()
        if !cuts.isEmpty { await right.cut(afterReceiving: cuts.removeFirst()) }
        listener.yield(right)
        return left
    }
}

actor LoopbackTransport: BeemioTransport {
    nonisolated let availability = TransportAvailability.ready
    private let network: LoopbackNetwork
    private var key: Data?

    init(_ network: LoopbackNetwork) {
        self.network = network
    }

    func listen(as identity: OnionIdentity) async throws -> AsyncStream<any Connection> {
        key = identity.publicKey
        return await network.attach(identity.publicKey)
    }

    func dial(onionKey: Data) async throws -> any Connection {
        try await network.dial(onionKey)
    }

    func stop() async {
        if let key { await network.detach(key) }
        key = nil
    }
}

final class MemoryDeviceKeys: DeviceKeyStore, @unchecked Sendable {
    private let lock = NSLock()
    private var stored: Data?

    func create() throws -> SecretBytes {
        let bytes = try CoreCrypto.randomBytes(32)
        lock.withLock { stored = bytes }
        return SecretBytes(copying: bytes)
    }

    func load() throws -> SecretBytes? {
        lock.withLock { stored.map { SecretBytes(copying: $0) } }
    }

    func delete() throws {
        lock.withLock { stored = nil }
    }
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
