import Foundation
import StadeCrypto

public enum PairKind: UInt8, Codable, Sendable {
    case ownDevice = 1
    case contact = 2
}

public struct PairingInvite: Sendable {
    static let prefix = "BEEMIO:P1:"
    public static let lifetime: UInt32 = 600

    public let kind: PairKind
    public let fingerprint: Data
    let psk: SecretBytes
    let onionKey: Data
    public let expiresAt: UInt32

    init(kind: PairKind, fingerprint: Data, psk: SecretBytes, onionKey: Data, expiresAt: UInt32) {
        self.kind = kind
        self.fingerprint = fingerprint
        self.psk = psk
        self.onionKey = onionKey
        self.expiresAt = expiresAt
    }

    public init?(decoding text: String) {
        guard let invite = decodeCode(text, prefix: Self.prefix, { reader -> PairingInvite in
            guard let kind = PairKind(rawValue: try reader.u8()) else { throw ProtocolFailure("pair kind") }
            let fingerprint = try reader.bytes(PublicIdentity.fingerprintLength)
            var psk = try reader.bytes(BeemioCrypto.keyLength)
            return PairingInvite(
                kind: kind,
                fingerprint: fingerprint,
                psk: SecretBytes(consuming: &psk),
                onionKey: try reader.bytes(OnionAddress.keyLength),
                expiresAt: try reader.u32()
            )
        }) else { return nil }
        self = invite
    }

    public func encoded() throws -> String {
        var writer = ByteWriter(capacity: 110)
        writer.u8(kind.rawValue)
        writer.bytes(fingerprint)
        try psk.withData { writer.bytes($0) }
        writer.bytes(onionKey)
        writer.u32(expiresAt)
        return Self.prefix + Base32.encode(writer.data)
    }

    public func isExpired(at seconds: Int64) -> Bool {
        seconds >= Int64(expiresAt)
    }
}

public struct BeamLink: Sendable {
    static let prefix = "BEEMIO:B1:"

    let onionKey: Data
    let clientAuthorization: SecretBytes
    let psk: SecretBytes
    public let senderFingerprint: Data
    public let expiresAt: UInt32

    init(onionKey: Data, clientAuthorization: SecretBytes, psk: SecretBytes, senderFingerprint: Data, expiresAt: UInt32) {
        self.onionKey = onionKey
        self.clientAuthorization = clientAuthorization
        self.psk = psk
        self.senderFingerprint = senderFingerprint
        self.expiresAt = expiresAt
    }

    public init?(decoding text: String) {
        guard let link = decodeCode(text, prefix: Self.prefix, { reader -> BeamLink in
            let onionKey = try reader.bytes(OnionAddress.keyLength)
            var authorization = try reader.bytes(BeemioCrypto.keyLength)
            var psk = try reader.bytes(BeemioCrypto.keyLength)
            return BeamLink(
                onionKey: onionKey,
                clientAuthorization: SecretBytes(consuming: &authorization),
                psk: SecretBytes(consuming: &psk),
                senderFingerprint: try reader.bytes(PublicIdentity.fingerprintLength),
                expiresAt: try reader.u32()
            )
        }) else { return nil }
        self = link
    }

    func encoded() throws -> String {
        var writer = ByteWriter(capacity: 140)
        writer.bytes(onionKey)
        try clientAuthorization.withData { writer.bytes($0) }
        try psk.withData { writer.bytes($0) }
        writer.bytes(senderFingerprint)
        writer.u32(expiresAt)
        return Self.prefix + Base32.encode(writer.data)
    }
}

private func decodeCode<Value>(_ text: String, prefix: String, _ read: (inout ByteReader) throws -> Value) -> Value? {
    let cleaned = text.filter { !$0.isWhitespace }
    guard cleaned.uppercased().hasPrefix(prefix), let bytes = Base32.decode(String(cleaned.dropFirst(prefix.count))) else { return nil }
    var reader = ByteReader(bytes)
    guard let value = try? read(&reader), (try? reader.end()) != nil else { return nil }
    return value
}
