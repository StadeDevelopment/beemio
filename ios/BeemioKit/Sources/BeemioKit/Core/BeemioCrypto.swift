import Foundation
import StadeCore
import StadeCrypto

enum BeemioCrypto {
    static let keyLength = 32
    static let nonceLength = 12
    static let tagLength = 16
    static let zeroNonce = Data(count: nonceLength)

    static func hash(_ parts: Data...) throws -> Data {
        try CoreCrypto.blake2b256(parts.reduce(into: Data()) { $0.append($1) })
    }

    static func derive(_ secret: Data, salt: Data = Data(), info: Data, length: Int = keyLength) throws -> Data {
        guard let length = UInt16(exactly: length) else { throw CryptoFailure.invalidInput }
        return try compatibilityHkdf(profile: .blake2b256, secret: secret, salt: salt, info: info, length: length)
    }

    static func deriveKey(_ secret: SecretBytes, salt: Data = Data(), info: String) throws -> SecretBytes {
        var output = try secret.withData { try derive($0, salt: salt, info: Data(info.utf8)) }
        return SecretBytes(consuming: &output)
    }

    static func randomKey() throws -> SecretBytes {
        var bytes = try CoreCrypto.randomBytes(keyLength)
        return SecretBytes(consuming: &bytes)
    }

    static func seal(_ key: SecretBytes, nonce: Data, _ plaintext: Data, _ associated: Data) throws -> Data {
        try key.withData {
            try CoreCrypto.sealChaCha20Poly1305(key: $0, nonce: nonce, plaintext: plaintext, associatedData: associated)
        }
    }

    static func open(_ key: SecretBytes, nonce: Data, _ ciphertext: Data, _ associated: Data) -> Data? {
        try? key.withData {
            CoreCrypto.openChaCha20Poly1305(key: $0, nonce: nonce, ciphertext: ciphertext, associatedData: associated)
        }
    }

    static func agreementKeyPair() throws -> CoreKeyPair { try pair(beemioV1GenerateX25519()) }
    static func encapsulationKeyPair() throws -> CoreKeyPair { try pair(beemioV1GenerateMlKem768()) }

    static func decapsulate(_ privateKey: SecretBytes, _ ciphertext: Data) throws -> SecretBytes {
        var shared = try privateKey.withData { try beemioV1MlKem768Decapsulate(private: $0, ciphertext: ciphertext) }
        return SecretBytes(consuming: &shared)
    }

    static func joined(_ secrets: SecretBytes...) throws -> SecretBytes {
        var buffer = Data()
        for secret in secrets { try secret.withData { buffer.append($0) } }
        return SecretBytes(consuming: &buffer)
    }

    private static func pair(_ source: BeemioV1KeyPair) throws -> CoreKeyPair {
        var source = source
        return CoreKeyPair(publicKey: source.publicKey, privateKey: SecretBytes(consuming: &source.privateKey))
    }
}

final class RunningHash: @unchecked Sendable {
    private let stream = Blake2b256Stream()

    func update(_ data: Data) throws {
        guard !data.isEmpty else { return }
        try stream.update(chunk: data)
    }

    func digest() throws -> Data {
        try stream.digestAndReset()
    }
}
