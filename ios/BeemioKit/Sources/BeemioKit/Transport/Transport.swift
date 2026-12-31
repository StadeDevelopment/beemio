import Foundation
import StadeCrypto

public protocol Connection: Sendable {
    func send(_ frame: Data) async throws
    func receive() async throws -> Data?
    func close() async
}

public enum TransportAvailability: Equatable, Sendable {
    case notIncluded
    case ready
}

public enum TransportState: Equatable, Sendable {
    case off
    case starting(percent: Int)
    case publishing
    case online
    case suspended
    case failed(TransportProblem)
}

public enum TransportProblem: Equatable, Sendable {
    case clock
    case noNetwork
    case other
}

public enum TransportFailure: Error, Equatable, Sendable {
    case notIncluded
    case unreachable
    case connectionLost
}

public struct PrivateService: Sendable {
    public let onionKey: Data
    public let connections: AsyncStream<any Connection>
    public let close: @Sendable () async -> Void

    public init(onionKey: Data, connections: AsyncStream<any Connection>, close: @escaping @Sendable () async -> Void) {
        self.onionKey = onionKey
        self.connections = connections
        self.close = close
    }
}

public protocol BeemioTransport: Sendable {
    var availability: TransportAvailability { get }
    func listen(as identity: OnionIdentity) async throws -> AsyncStream<any Connection>
    func dial(onionKey: Data) async throws -> any Connection
    func openPrivateService(authorizedClient: Data) async throws -> PrivateService
    func dialPrivateService(onionKey: Data, authorization: SecretBytes) async throws -> any Connection
    func states() async -> AsyncStream<TransportState>
    func suspend() async
    func resume() async
    func stop() async
}

public extension BeemioTransport {
    func states() async -> AsyncStream<TransportState> {
        AsyncStream { feed in
            feed.yield(availability == .ready ? .online : .off)
            feed.finish()
        }
    }

    func suspend() async {}
    func resume() async {}
}

public struct UnavailableTransport: BeemioTransport {
    public init() {}

    public var availability: TransportAvailability { .notIncluded }

    public func listen(as identity: OnionIdentity) async throws -> AsyncStream<any Connection> {
        throw TransportFailure.notIncluded
    }

    public func dial(onionKey: Data) async throws -> any Connection {
        throw TransportFailure.notIncluded
    }

    public func openPrivateService(authorizedClient: Data) async throws -> PrivateService {
        throw TransportFailure.notIncluded
    }

    public func dialPrivateService(onionKey: Data, authorization: SecretBytes) async throws -> any Connection {
        throw TransportFailure.notIncluded
    }

    public func stop() async {}
}
