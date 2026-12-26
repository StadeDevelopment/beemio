import CryptoKit
import Foundation
import StadeCrypto
import StadeTor

enum OnionAddress {
    static let keyLength = StadeTor.OnionAddress.keyLength
    static let absentKey = Data(count: keyLength)

    static func address(publicKey: Data) throws -> String {
        try StadeTor.OnionAddress.label(publicKey: publicKey) + ".onion"
    }

    static func publicKey(address: String) -> Data? {
        var host = address.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if host.hasSuffix(".onion") { host.removeLast(6) }
        let label = host.split(separator: ".", omittingEmptySubsequences: false).last.map(String.init) ?? ""
        return StadeTor.OnionAddress.publicKey(label: label)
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
