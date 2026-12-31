import BeemioKit
import CryptoKit
import Foundation
import StadeCrypto

public actor PipeEnd: Connection {
    private var inbox = [Data]()
    private var waiter: CheckedContinuation<Data?, Never>?
    private var other: PipeEnd?
    private var isClosed = false
    public private(set) var sent = [Data]()
    public var isOpen: Bool { !isClosed }
    private var budget: Int?

    public static func pair() async -> (PipeEnd, PipeEnd) {
        let left = PipeEnd()
        let right = PipeEnd()
        await left.connect(right)
        await right.connect(left)
        return (left, right)
    }

    private func connect(_ other: PipeEnd) {
        self.other = other
    }

    public func cut(afterReceiving count: Int) {
        budget = count
    }

    public func send(_ frame: Data) async throws {
        guard !isClosed, let other else { throw TransportFailure.connectionLost }
        sent.append(frame)
        guard await other.deliver(frame) else { throw TransportFailure.connectionLost }
    }

    public func receive() async throws -> Data? {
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

    public func close() async {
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

public actor LoopbackNetwork {
    public init() {}

    private var listeners = [Data: AsyncStream<any Connection>.Continuation]()
    private var authorizedClients = [Data: Data]()
    private var cuts = [Int]()
    public private(set) var dialed = 0
    private var isReachable = true

    public func setReachable(_ reachable: Bool) {
        isReachable = reachable
    }

    public func cutNextConnections(afterFrames frames: [Int]) {
        cuts += frames
    }

    public func attach(_ key: Data) -> AsyncStream<any Connection> {
        let (stream, continuation) = AsyncStream.makeStream(of: (any Connection).self)
        listeners[key] = continuation
        return stream
    }

    public func detach(_ key: Data) {
        listeners.removeValue(forKey: key)?.finish()
    }

    public func attachPrivate(_ key: Data, authorizedClient: Data) -> AsyncStream<any Connection> {
        authorizedClients[key] = authorizedClient
        return attach(key)
    }

    public func detachPrivate(_ key: Data) {
        authorizedClients[key] = nil
        detach(key)
    }

    public var privateServices: Int { authorizedClients.count }

    public func dial(_ key: Data, client: Data? = nil) async throws -> any Connection {
        guard isReachable, authorizedClients[key] == client, let listener = listeners[key] else { throw TransportFailure.unreachable }
        dialed += 1
        let (left, right) = await PipeEnd.pair()
        if !cuts.isEmpty { await right.cut(afterReceiving: cuts.removeFirst()) }
        listener.yield(right)
        return left
    }
}

public actor LoopbackTransport: BeemioTransport {
    public nonisolated let availability = TransportAvailability.ready
    private let network: LoopbackNetwork
    private var key: Data?
    private var privateKeys = Set<Data>()

    public init(_ network: LoopbackNetwork) {
        self.network = network
    }

    public func listen(as identity: OnionIdentity) async throws -> AsyncStream<any Connection> {
        key = identity.publicKey
        return await network.attach(identity.publicKey)
    }

    public func dial(onionKey: Data) async throws -> any Connection {
        try await network.dial(onionKey)
    }

    public func openPrivateService(authorizedClient: Data) async throws -> PrivateService {
        let onionKey = Curve25519.Signing.PrivateKey().publicKey.rawRepresentation
        privateKeys.insert(onionKey)
        let connections = await network.attachPrivate(onionKey, authorizedClient: authorizedClient)
        return PrivateService(onionKey: onionKey, connections: connections) { [network] in await network.detachPrivate(onionKey) }
    }

    public func dialPrivateService(onionKey: Data, authorization: SecretBytes) async throws -> any Connection {
        let client = try authorization.withData { try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: $0).publicKey.rawRepresentation }
        return try await network.dial(onionKey, client: client)
    }

    public func stop() async {
        for key in privateKeys { await network.detachPrivate(key) }
        privateKeys.removeAll()
        if let key { await network.detach(key) }
        key = nil
    }
}

public actor Gate {
    private var isOpen = false
    private var waiting = [CheckedContinuation<Void, Never>]()
    public private(set) var arrivals = 0

    public init() {}

    public func pass() async {
        arrivals += 1
        if !isOpen { await withCheckedContinuation { waiting.append($0) } }
    }

    public func open() {
        isOpen = true
        waiting.forEach { $0.resume() }
        waiting.removeAll()
    }
}

public struct SlowToStopTransport: BeemioTransport {
    private let inner: LoopbackTransport
    private let gate: Gate

    public init(_ network: LoopbackNetwork, gate: Gate) {
        inner = LoopbackTransport(network)
        self.gate = gate
    }

    public var availability: TransportAvailability { inner.availability }
    public func listen(as identity: OnionIdentity) async throws -> AsyncStream<any Connection> { try await inner.listen(as: identity) }
    public func dial(onionKey: Data) async throws -> any Connection { try await inner.dial(onionKey: onionKey) }
    public func openPrivateService(authorizedClient: Data) async throws -> PrivateService {
        try await inner.openPrivateService(authorizedClient: authorizedClient)
    }
    public func dialPrivateService(onionKey: Data, authorization: SecretBytes) async throws -> any Connection {
        try await inner.dialPrivateService(onionKey: onionKey, authorization: authorization)
    }

    public func stop() async {
        await gate.pass()
        await inner.stop()
    }
}

public final class MemoryDeviceKeys: DeviceKeyStore, @unchecked Sendable {
    public init() {}

    private let lock = NSLock()
    private var stored: Data?

    public func create() throws -> SecretBytes {
        let bytes = try CoreCrypto.randomBytes(32)
        lock.withLock { stored = bytes }
        return SecretBytes(copying: bytes)
    }

    public func load() throws -> SecretBytes? {
        lock.withLock { stored.map { SecretBytes(copying: $0) } }
    }

    public func delete() throws {
        lock.withLock { stored = nil }
    }
}

public actor StagedTransport: BeemioTransport {
    public nonisolated let availability = TransportAvailability.ready
    private let inner: LoopbackTransport
    private var feeds = [AsyncStream<TransportState>.Continuation]()
    private var latest = TransportState.off
    public private(set) var calls = [String]()

    public init(_ network: LoopbackNetwork) {
        inner = LoopbackTransport(network)
    }

    public func show(_ state: TransportState) {
        latest = state
        feeds.forEach { $0.yield(state) }
    }

    public func states() async -> AsyncStream<TransportState> {
        let (states, feed) = AsyncStream.makeStream(of: TransportState.self, bufferingPolicy: .bufferingNewest(1))
        feeds.append(feed)
        feed.yield(latest)
        return states
    }

    public func listen(as identity: OnionIdentity) async throws -> AsyncStream<any Connection> {
        calls.append("listen")
        return try await inner.listen(as: identity)
    }

    public func dial(onionKey: Data) async throws -> any Connection { try await inner.dial(onionKey: onionKey) }

    public func openPrivateService(authorizedClient: Data) async throws -> PrivateService {
        try await inner.openPrivateService(authorizedClient: authorizedClient)
    }

    public func dialPrivateService(onionKey: Data, authorization: SecretBytes) async throws -> any Connection {
        try await inner.dialPrivateService(onionKey: onionKey, authorization: authorization)
    }

    public func suspend() async {
        calls.append("suspend")
        show(.suspended)
    }

    public func resume() async {
        calls.append("resume")
        show(.online)
    }

    public func stop() async {
        calls.append("stop")
        await inner.stop()
    }
}

public actor LoopbackAir {
    private var feeds = [UInt16: AsyncStream<any Connection>.Continuation]()
    private var next: UInt16 = 40_000
    public private(set) var connected = 0

    public init() {}

    func open() -> LanListener {
        let (connections, feed) = AsyncStream.makeStream(of: (any Connection).self)
        next += 1
        feeds[next] = feed
        return LanListener(port: next, connections: connections) { feed.finish() }
    }

    func connect(_ port: UInt16) async throws -> any Connection {
        guard let feed = feeds[port] else { throw TransportFailure.unreachable }
        connected += 1
        let (left, right) = await PipeEnd.pair()
        feed.yield(right)
        return left
    }
}

public struct LoopbackWifi: LocalNetwork {
    private let air: LoopbackAir
    private let isReachable: Bool

    public init(_ air: LoopbackAir, isReachable: Bool = true) {
        self.air = air
        self.isReachable = isReachable
    }

    public func addresses() -> [Data] { [Data([192, 168, 1, 20])] }
    public func listen() async throws -> LanListener { await air.open() }

    public func connect(to address: Data, port: UInt16) async throws -> any Connection {
        guard isReachable else { throw TransportFailure.unreachable }
        return try await air.connect(port)
    }
}
