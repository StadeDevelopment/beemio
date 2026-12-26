import CryptoKit
import Foundation
import StadeCrypto

enum OnionAddress {
    static let keyLength = 32
    static let absentKey = Data(count: keyLength)
    private static let version: UInt8 = 3
    private static let checksumTag = Data(".onion checksum".utf8)

    static func address(publicKey: Data) throws -> String {
        guard publicKey.count == keyLength else { throw CryptoFailure.invalidInput }
        let checksum = Keccak.sha3256(checksumTag + publicKey + [version]).prefix(2)
        return Base32.encode(publicKey + checksum + [version]).lowercased() + ".onion"
    }

    static func publicKey(address: String) -> Data? {
        var host = address.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if host.hasSuffix(".onion") { host.removeLast(6) }
        let label = host.split(separator: ".", omittingEmptySubsequences: false).last.map(String.init) ?? ""
        guard label.count == 56, let raw = Base32.decode(label), raw.count == 35, raw.last == version else { return nil }
        let key = Data(raw.prefix(keyLength))
        guard let expected = try? self.address(publicKey: key), expected == label + ".onion" else { return nil }
        return key
    }
}

public struct OnionIdentity: Sendable {
    public let publicKey: Data
    let seed: SecretBytes

    static func generate() throws -> OnionIdentity {
        let pair = try CoreCrypto.generateEd25519()
        return try OnionIdentity(seed: pair.privateKey)
    }

    init(seed: SecretBytes) throws {
        self.seed = seed
        publicKey = try seed.withData {
            try Curve25519.Signing.PrivateKey(rawRepresentation: $0).publicKey.rawRepresentation
        }
    }

    public var address: String {
        get throws { try OnionAddress.address(publicKey: publicKey) }
    }
}
