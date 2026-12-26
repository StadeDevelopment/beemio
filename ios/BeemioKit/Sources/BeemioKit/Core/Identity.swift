import Foundation
import StadeCore
import StadeCrypto

public struct PublicIdentity: Equatable, Hashable, Sendable {
    static let ed25519Length = 32
    static let mlDsaLength = 1952
    static let length = ed25519Length + mlDsaLength
    static let ed25519SignatureLength = 64
    static let signatureLength = ed25519SignatureLength + 3309
    static let fingerprintLength = 32

    private static let fingerprintTag = Data("beemio-fp-v1\0".utf8)
    private static let identifierTag = Data("beemio-id-v1\0".utf8)
    private static let crockford = Array("0123456789ABCDEFGHJKMNPQRSTVWXYZ")

    public let encoded: Data
    public let fingerprint: Data
    public let beemId: String

    public init(decoding bytes: Data) throws {
        try require(bytes.count == Self.length, "public identity length")
        encoded = Data(bytes)
        fingerprint = try BeemioCrypto.hash(Self.fingerprintTag, encoded)
        beemId = Self.beemId(digest: try BeemioCrypto.hash(Self.identifierTag, encoded))
    }

    public static func == (left: PublicIdentity, right: PublicIdentity) -> Bool {
        ConstantTime.equals(left.encoded, right.encoded)
    }

    func verify(_ message: Data, signature: Data) -> Bool {
        guard signature.count == Self.signatureLength else { return false }
        let classical = beemioV1Ed25519Verify(
            public: Data(encoded.prefix(Self.ed25519Length)),
            transcript: message,
            signature: Data(signature.prefix(Self.ed25519SignatureLength))
        )
        let postQuantum = beemioV1MlDsa65Verify(
            public: Data(encoded.dropFirst(Self.ed25519Length)),
            transcript: message,
            signature: Data(signature.dropFirst(Self.ed25519SignatureLength))
        )
        return classical && postQuantum
    }

    static func beemId(digest: Data) -> String {
        let bits = digest.prefix(8).reduce(UInt64(0)) { $0 << 8 | UInt64($1) }
        let characters = (1...12).map { crockford[Int(bits >> UInt64(64 - 5 * $0) & 0x1f)] }
        let groups = stride(from: 0, to: 12, by: 4).map { String(characters[$0..<$0 + 4]) }
        return "BEEM-" + groups.joined(separator: "-")
    }
}

public final class LocalIdentity: @unchecked Sendable {
    public let publicIdentity: PublicIdentity
    private let opaque: BeemioOpaqueIdentity

    private init(_ opaque: BeemioOpaqueIdentity) throws {
        self.opaque = opaque
        publicIdentity = try PublicIdentity(decoding: opaque.publicIdentity())
    }

    public static func generate() throws -> LocalIdentity {
        try LocalIdentity(BeemioOpaqueIdentity.generate())
    }

    static func importing(record: Data) throws -> LocalIdentity {
        try LocalIdentity(BeemioOpaqueIdentity.importAuthenticatedLegacy(record: record))
    }

    static func open(_ sealed: Data, wrappingKey: SecretBytes) throws -> LocalIdentity {
        try wrappingKey.withData { try LocalIdentity(BeemioOpaqueIdentity.open(record: sealed, wrappingKey: $0)) }
    }

    func seal(wrappingKey: SecretBytes) throws -> Data {
        try wrappingKey.withData { try opaque.seal(wrappingKey: $0) }
    }

    func sign(_ message: Data) throws -> Data {
        let signature = try opaque.signV1(transcript: message)
        guard signature.count == PublicIdentity.signatureLength else { throw CryptoFailure.unexpected }
        return signature
    }
}
