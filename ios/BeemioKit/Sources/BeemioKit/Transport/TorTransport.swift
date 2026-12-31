import Foundation
import StadeCrypto
import StadeTor

extension TorConnection: Connection {}

public actor TorTransport: BeemioTransport {
    private static let virtualPort: UInt16 = 7911
    private static let maximumFrame = 2 << 20
    private static let readinessLimit = Duration.seconds(180)
    private static let publicationLimit = Duration.seconds(90)

    public nonisolated let availability = TransportAvailability.ready
    private let runtime: TorRuntime
    private var ownLabel: String?

    public init(root: URL) {
        runtime = TorRuntime(directory: NodeStorage.torDirectory(in: root))
    }

    public func listen(as identity: OnionIdentity) async throws -> AsyncStream<any Connection> {
        let key = try OnionServiceKey(seed: identity.seed)
        ownLabel = key.label
        await runtime.start()
        return try await host(key).connections
    }

    public func dial(onionKey: Data) async throws -> any Connection {
        try await connect(onionKey, nil)
    }

    public func openPrivateService(authorizedClient: Data) async throws -> PrivateService {
        do {
            try await runtime.waitUntilReady(limit: Self.readinessLimit)
        } catch is TorFailure {
            throw TransportFailure.unreachable
        }
        let key = try OnionServiceKey.generate()
        let hosted = try await host(key, authorizedClient: authorizedClient)
        let close: @Sendable () async -> Void = {
            await hosted.close()
            key.erase()
        }
        guard await runtime.waitUntilPublished(key.label, limit: Self.publicationLimit) else {
            await close()
            try Task.checkCancellation()
            throw TransportFailure.unreachable
        }
        return PrivateService(onionKey: key.publicKey, connections: hosted.connections, close: close)
    }

    public func dialPrivateService(onionKey: Data, authorization: SecretBytes) async throws -> any Connection {
        try await connect(onionKey, authorization)
    }

    public func states() async -> AsyncStream<TransportState> {
        let updates = await runtime.updates()
        let (states, feed) = AsyncStream.makeStream(of: TransportState.self, bufferingPolicy: .bufferingNewest(1))
        let follower = Task {
            for await status in updates { feed.yield(state(of: status)) }
            feed.finish()
        }
        feed.onTermination = { _ in follower.cancel() }
        return states
    }

    public func suspend() async { await runtime.suspend() }
    public func resume() async { await runtime.resume() }

    public func stop() async {
        ownLabel = nil
        await runtime.stop()
    }

    private func host(
        _ key: OnionServiceKey, authorizedClient: Data? = nil
    ) async throws -> (connections: AsyncStream<any Connection>, close: @Sendable () async -> Void) {
        do {
            let service = try await runtime.host(
                key, port: Self.virtualPort, authorizedClient: authorizedClient, maximumFrame: Self.maximumFrame
            )
            let (connections, feed) = AsyncStream.makeStream(of: (any Connection).self)
            let forwarder = Task {
                for await connection in service.connections {
                    if case .enqueued = feed.yield(connection) { continue }
                    connection.close()
                }
                feed.finish()
            }
            feed.onTermination = { _ in forwarder.cancel() }
            return (connections, service.close)
        } catch is TorFailure {
            throw TransportFailure.unreachable
        }
    }

    private func connect(_ onionKey: Data, _ authorization: SecretBytes?) async throws -> any Connection {
        let label = try StadeTor.OnionAddress.label(publicKey: onionKey)
        do {
            return try await runtime.connect(
                to: label, port: Self.virtualPort, authorization: authorization, maximumFrame: Self.maximumFrame
            )
        } catch is TorFailure {
            throw TransportFailure.unreachable
        }
    }

    private func state(of status: TorStatus) -> TransportState {
        switch status.phase {
        case .stopped: .off
        case .starting(let percent): .starting(percent: percent)
        case .ready: ownLabel.map(status.publishedServices.contains) == true ? .online : .publishing
        case .suspended: .suspended
        case .failed(.bootstrapStalled(.clockSkew)): .failed(.clock)
        case .failed(.bootstrapStalled): .failed(.noNetwork)
        case .failed: .failed(.other)
        }
    }
}
