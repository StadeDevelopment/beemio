import Foundation
import Network

enum LanMessage {
    static let probe = Data([0x40])
    static let unavailable = Data([0x42])
    static let used = Data([0x43])
}

public struct LanOffer: Equatable, Sendable {
    static let tag: UInt8 = 0x41
    static let maximumAddresses = 8

    public let port: UInt16
    public let addresses: [Data]

    public init(port: UInt16, addresses: [Data]) {
        self.port = port
        self.addresses = addresses
    }

    init?(decoding message: Data) {
        guard let offer = try? Self.read(message), !offer.addresses.isEmpty else { return nil }
        self = offer
    }

    private static func read(_ message: Data) throws -> LanOffer {
        var reader = ByteReader(message)
        try require(try reader.u8() == tag, "not a local offer")
        let port = try reader.u16()
        try require(port >= 1024, "local port")
        let count = Int(try reader.u8())
        try require((1...maximumAddresses).contains(count), "local address count")
        var addresses = [Data]()
        for _ in 0..<count {
            let length = Int(try reader.u8())
            try require(length == 4 || length == 16, "local address length")
            addresses.append(try reader.bytes(length))
        }
        try reader.end()
        return LanOffer(port: port, addresses: addresses.filter(LanAddress.isPrivate))
    }

    var encoded: Data {
        var writer = ByteWriter()
        let list = addresses.prefix(Self.maximumAddresses)
        writer.u8(Self.tag)
        writer.u16(port)
        writer.u8(UInt8(list.count))
        for address in list {
            writer.u8(UInt8(address.count))
            writer.bytes(address)
        }
        return writer.data
    }
}

enum LanAddress {
    static func isPrivate(_ address: Data) -> Bool {
        let bytes = Array(address)
        switch bytes.count {
        case 4:
            return bytes[0] == 10 || (bytes[0] == 172 && bytes[1] & 0xf0 == 16) || (bytes[0] == 192 && bytes[1] == 168)
        case 16: return bytes[0] & 0xfe == 0xfc
        default: return false
        }
    }

    static func current() -> [Data] {
        var first: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&first) == 0 else { return [] }
        defer { freeifaddrs(first) }
        var output = [Data]()
        for entry in sequence(first: first, next: { $0?.pointee.ifa_next }) {
            guard let entry = entry?.pointee, let socketAddress = entry.ifa_addr else { continue }
            let flags = Int32(entry.ifa_flags)
            guard flags & IFF_UP != 0, flags & (IFF_LOOPBACK | IFF_POINTOPOINT) == 0 else { continue }
            let address: Data
            switch Int32(socketAddress.pointee.sa_family) {
            case AF_INET:
                address = socketAddress.withMemoryRebound(to: sockaddr_in.self, capacity: 1) {
                    withUnsafeBytes(of: $0.pointee.sin_addr) { Data($0) }
                }
            case AF_INET6:
                address = socketAddress.withMemoryRebound(to: sockaddr_in6.self, capacity: 1) {
                    withUnsafeBytes(of: $0.pointee.sin6_addr) { Data($0) }
                }
            default: continue
            }
            if isPrivate(address), !output.contains(address) { output.append(address) }
        }
        return Array((output.filter { $0.count == 4 } + output.filter { $0.count == 16 }).prefix(LanOffer.maximumAddresses))
    }
}

public struct LanListener: Sendable {
    public let port: UInt16
    public let connections: AsyncStream<any Connection>
    public let close: @Sendable () -> Void

    public init(port: UInt16, connections: AsyncStream<any Connection>, close: @escaping @Sendable () -> Void) {
        self.port = port
        self.connections = connections
        self.close = close
    }
}

public protocol LocalNetwork: Sendable {
    func addresses() -> [Data]
    func listen() async throws -> LanListener
    func connect(to address: Data, port: UInt16) async throws -> any Connection
}

public struct WifiNetwork: LocalNetwork {
    public init() {}

    public func addresses() -> [Data] { LanAddress.current() }

    public func listen() async throws -> LanListener {
        let listener = try NWListener(using: LanConnection.parameters())
        let (connections, feed) = AsyncStream.makeStream(of: (any Connection).self, bufferingPolicy: .bufferingNewest(4))
        listener.newConnectionHandler = { raw in
            let connection = LanConnection(raw)
            if case .enqueued = feed.yield(connection) { return }
            raw.cancel()
        }
        let port = await Answer<UInt16>.wait(onCancel: { listener.cancel() }) { answer in
            listener.stateUpdateHandler = { state in
                switch state {
                case .ready: answer.give(listener.port?.rawValue)
                case .failed, .cancelled: answer.give(nil)
                default: break
                }
            }
            listener.start(queue: LanConnection.queue)
        }
        guard let port, port >= 1024 else {
            listener.cancel()
            throw TransportFailure.unreachable
        }
        return LanListener(port: port, connections: connections) {
            listener.cancel()
            feed.finish()
        }
    }

    public func connect(to address: Data, port: UInt16) async throws -> any Connection {
        guard LanAddress.isPrivate(address) else { throw TransportFailure.unreachable }
        return try await LanConnection.open(address, port)
    }
}

final class LanConnection: Connection {
    static let queue = DispatchQueue(label: "dev.stade.beemio.lan", attributes: .concurrent)
    private static let maximumFrame = 2 << 20

    private let connection: NWConnection

    init(_ connection: NWConnection) {
        self.connection = connection
        connection.start(queue: Self.queue)
    }

    private init(opened connection: NWConnection) {
        self.connection = connection
    }

    deinit { connection.cancel() }

    static func parameters() -> NWParameters {
        let options = NWProtocolTCP.Options()
        options.noDelay = true
        let parameters = NWParameters(tls: nil, tcp: options)
        parameters.prohibitedInterfaceTypes = [.cellular]
        parameters.preferNoProxies = true
        return parameters
    }

    static func open(_ address: Data, _ port: UInt16) async throws -> LanConnection {
        guard let port = NWEndpoint.Port(rawValue: port) else { throw TransportFailure.unreachable }
        let host: NWEndpoint.Host
        if let address = IPv4Address(address) {
            host = .ipv4(address)
        } else if let address = IPv6Address(address) {
            host = .ipv6(address)
        } else {
            throw TransportFailure.unreachable
        }
        let raw = NWConnection(host: host, port: port, using: parameters())
        let opened = await Answer<Bool>.wait(onCancel: { raw.cancel() }) { answer in
            raw.stateUpdateHandler = { state in
                switch state {
                case .ready: answer.give(true)
                case .failed, .cancelled, .waiting: answer.give(false)
                default: break
                }
            }
            raw.start(queue: queue)
        }
        guard opened == true else {
            raw.cancel()
            throw TransportFailure.unreachable
        }
        return LanConnection(opened: raw)
    }

    func send(_ frame: Data) async throws {
        guard !frame.isEmpty, frame.count <= Self.maximumFrame else { throw TransportFailure.connectionLost }
        let message = withUnsafeBytes(of: UInt32(frame.count).bigEndian) { Data($0) } + frame
        let sent = await Answer<Bool>.wait(onCancel: {}) { answer in
            connection.send(content: message, completion: .contentProcessed { answer.give($0 == nil) })
        }
        guard sent == true else { throw TransportFailure.connectionLost }
    }

    func receive() async throws -> Data? {
        guard let header = await read(4) else { return nil }
        let length = header.reduce(0) { $0 << 8 | Int($1) }
        guard length > 0, length <= Self.maximumFrame, let frame = await read(length) else {
            connection.cancel()
            return nil
        }
        return frame
    }

    func close() async { connection.cancel() }

    private func read(_ count: Int) async -> Data? {
        await Answer<Data>.wait(onCancel: {}) { answer in
            connection.receive(minimumIncompleteLength: count, maximumLength: count) { data, _, _, _ in
                answer.give(data?.count == count ? data : nil)
            }
        }
    }
}

private final class Answer<Value: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var waiter: CheckedContinuation<Value?, Never>?
    private var result: Value??

    static func wait(onCancel: @escaping @Sendable () -> Void, _ start: (Answer<Value>) -> Void) async -> Value? {
        let answer = Answer<Value>()
        start(answer)
        return await withTaskCancellationHandler {
            await withCheckedContinuation { answer.attach($0) }
        } onCancel: {
            onCancel()
            answer.give(nil)
        }
    }

    func give(_ value: Value?) {
        let waiter = lock.withLock { () -> CheckedContinuation<Value?, Never>? in
            guard result == nil else { return nil }
            result = .some(value)
            defer { self.waiter = nil }
            return self.waiter
        }
        waiter?.resume(returning: value)
    }

    private func attach(_ continuation: CheckedContinuation<Value?, Never>) {
        let known: Value?? = lock.withLock {
            if result == nil { waiter = continuation }
            return result
        }
        if let known { continuation.resume(returning: known) }
    }
}
