import Foundation
import StadeCrypto

struct FrameSealer {
    static let plaintextLimit = 1 << 20
    private let key: SecretBytes
    private var counter: UInt64 = 0

    init(key: SecretBytes) {
        self.key = key
    }

    mutating func seal(_ plaintext: Data) throws -> Data {
        try require(plaintext.count <= Self.plaintextLimit, "frame too large")
        try require(counter < UInt64(Int64.max), "counter exhausted")
        let header = bigEndianBytes(counter)
        counter += 1
        return header + (try BeemioCrypto.seal(key, nonce: Data(count: 4) + header, plaintext, header))
    }
}

struct FrameOpener {
    private let key: SecretBytes
    private var counter: UInt64 = 0

    init(key: SecretBytes) {
        self.key = key
    }

    mutating func open(_ frame: Data) throws -> Data {
        try require(frame.count >= 8 + BeemioCrypto.tagLength, "frame too short")
        let header = Data(frame.prefix(8))
        try require(header == bigEndianBytes(counter), "frame out of order or replayed")
        try require(counter < UInt64(Int64.max), "counter exhausted")
        guard let plain = BeemioCrypto.open(key, nonce: Data(count: 4) + header, Data(frame.dropFirst(8)), header) else {
            throw ProtocolFailure("frame authentication failed")
        }
        counter += 1
        return plain
    }
}

struct HandshakeTimeouts: Sendable {
    var hello = Duration.seconds(20)
    var step = Duration.seconds(60)
}

actor SecureChannel {
    nonisolated let peer: PublicIdentity
    nonisolated let mode: HandshakeMode
    nonisolated let channelBinding: SecretBytes
    nonisolated let candidateReference: String?

    private let connection: any Connection
    private let sendGate = SerialGate()
    private var sealer: FrameSealer
    private var opener: FrameOpener
    private var closed = false

    init(connection: any Connection, keys: SessionKeys) {
        self.connection = connection
        peer = keys.peer
        mode = keys.mode
        channelBinding = keys.channelBinding
        candidateReference = keys.candidateReference
        sealer = FrameSealer(key: keys.send)
        opener = FrameOpener(key: keys.receive)
    }

    func send(_ message: Data) async throws {
        await sendGate.enter()
        do {
            guard !closed else { throw TransportFailure.connectionLost }
            try await connection.send(sealer.seal(message))
        } catch {
            await sendGate.leave()
            throw error
        }
        await sendGate.leave()
    }

    func receive() async throws -> Data? {
        guard !closed, let frame = try await connection.receive() else { return nil }
        do {
            return try opener.open(frame)
        } catch {
            await close()
            throw error
        }
    }

    func close() async {
        closed = true
        await connection.close()
    }

    static func initiate(
        _ connection: any Connection,
        identity: LocalIdentity,
        mode: HandshakeMode,
        psk: SecretBytes,
        expectedFingerprint: Data,
        timeouts: HandshakeTimeouts = HandshakeTimeouts()
    ) async throws -> SecureChannel {
        do {
            let handshake = try HandshakeInitiator(
                identity: identity, mode: mode, psk: psk, expectedFingerprint: expectedFingerprint
            )
            try await connection.send(handshake.hello)
            guard let reply = try await withDeadline(timeouts.step, { try await connection.receive() }) ?? nil else {
                throw ProtocolFailure("no handshake reply")
            }
            let (message, keys) = try handshake.finish(reply: reply)
            try await connection.send(message)
            return SecureChannel(connection: connection, keys: keys)
        } catch {
            await connection.close()
            throw error
        }
    }

    static func respond(
        _ connection: any Connection,
        identity: LocalIdentity,
        timeouts: HandshakeTimeouts = HandshakeTimeouts(),
        candidates: @Sendable () async -> [PskCandidate]
    ) async throws -> SecureChannel? {
        do {
            guard let hello = try await withDeadline(timeouts.hello, { try await connection.receive() }) ?? nil,
                  let handshake = try HandshakeResponder(hello: hello, identity: identity, candidates: await candidates())
            else {
                await connection.close()
                return nil
            }
            try await connection.send(handshake.reply)
            guard let finish = try await withDeadline(timeouts.step, { try await connection.receive() }) ?? nil else {
                throw ProtocolFailure("no handshake finish")
            }
            return SecureChannel(connection: connection, keys: try handshake.complete(finish: finish))
        } catch {
            await connection.close()
            throw error
        }
    }
}
