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

public enum TransportFailure: Error, Equatable, Sendable {
    case notIncluded
    case unreachable
    case connectionLost
}

public protocol BeemioTransport: Sendable {
    var availability: TransportAvailability { get }
    func listen(as identity: OnionIdentity) async throws -> AsyncStream<any Connection>
    func dial(onionKey: Data) async throws -> any Connection
    func stop() async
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

    public func stop() async {}
}
