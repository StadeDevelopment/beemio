import Foundation
import StadeCrypto

enum HandshakeMode: UInt8, Sendable {
    case trusted = 1
    case pairing = 2
    case beam = 3
}

struct PskCandidate: Sendable {
    let reference: String
    let mode: HandshakeMode
    let psk: SecretBytes
    let expectedPeer: PublicIdentity?
    var responderIdentity: LocalIdentity?
}

struct SessionKeys: Sendable {
    let send: SecretBytes
    let receive: SecretBytes
    let channelBinding: SecretBytes
    let peer: PublicIdentity
    let mode: HandshakeMode
    let candidateReference: String?
}

struct InitiatorEphemeral: Sendable {
    let agreement: CoreKeyPair
    let encapsulation: CoreKeyPair
    let nonce: Data

    static func generate() throws -> InitiatorEphemeral {
        InitiatorEphemeral(
            agreement: try BeemioCrypto.agreementKeyPair(),
            encapsulation: try BeemioCrypto.encapsulationKeyPair(),
            nonce: try CoreCrypto.randomBytes(HandshakeLayout.nonceLength)
        )
    }
}

struct ResponderEphemeral: Sendable {
    let agreement: CoreKeyPair
    let encapsulate: @Sendable (Data) throws -> Encapsulation

    static func generate() throws -> ResponderEphemeral {
        ResponderEphemeral(agreement: try BeemioCrypto.agreementKeyPair()) {
            try CoreCrypto.encapsulateMLKEM768(peerPublicKey: $0)
        }
    }
}

enum HandshakeLayout {
    static let version: UInt16 = 1
    static let hintLength = 16
    static let agreementLength = 32
    static let encapsulationKeyLength = 1184
    static let ciphertextLength = 1088
    static let nonceLength = 32
    static let sealedAuthenticationLength = PublicIdentity.length + PublicIdentity.signatureLength + BeemioCrypto.tagLength
    static let helloLength = 3 + hintLength + agreementLength + encapsulationKeyLength + nonceLength
    static let replyLength = agreementLength + ciphertextLength + sealedAuthenticationLength
    static let finishLength = sealedAuthenticationLength

    static let handshakeTag = Data("beemio-hs-v1\0".utf8)
    static let authenticationTag = Data("beemio-auth-v1\0".utf8)

    static func hint(_ psk: SecretBytes, _ mode: HandshakeMode, nonce: Data, ephemeral: Data) throws -> Data {
        try psk.withData {
            try BeemioCrypto.derive($0, salt: nonce + ephemeral, info: Data("beemio psk hint v1".utf8) + [mode.rawValue], length: hintLength)
        }
    }

    static func authenticationMessage(_ role: Character, _ transcript: Data) -> Data {
        authenticationTag + [role.asciiValue!] + transcript
    }

    static func sealAuthentication(_ identity: LocalIdentity, role: Character, key: SecretBytes, transcript: Data) throws -> Data {
        let signature = try identity.sign(authenticationMessage(role, transcript))
        return try BeemioCrypto.seal(key, nonce: BeemioCrypto.zeroNonce, identity.publicIdentity.encoded + signature, transcript)
    }

    static func openAuthentication(_ sealed: Data, role: Character, key: SecretBytes, transcript: Data) throws -> PublicIdentity {
        guard let plain = BeemioCrypto.open(key, nonce: BeemioCrypto.zeroNonce, sealed, transcript) else {
            throw ProtocolFailure("handshake authentication failed")
        }
        var reader = ByteReader(plain)
        let identity = try PublicIdentity(decoding: reader.bytes(PublicIdentity.length))
        let signature = try reader.bytes(PublicIdentity.signatureLength)
        try reader.end()
        try require(identity.verify(authenticationMessage(role, transcript), signature: signature), "handshake signature invalid")
        return identity
    }
}

private struct SessionSchedule {
    let material: SecretBytes
    let transcript: Data

    func key(_ label: String) throws -> SecretBytes {
        try BeemioCrypto.deriveKey(material, salt: transcript, info: label)
    }
}

struct HandshakeInitiator {
    private let identity: LocalIdentity
    private let mode: HandshakeMode
    private let psk: SecretBytes
    private let expectedFingerprint: Data
    private let ephemeral: InitiatorEphemeral
    let hello: Data

    init(
        identity: LocalIdentity,
        mode: HandshakeMode,
        psk: SecretBytes,
        expectedFingerprint: Data,
        ephemeral: InitiatorEphemeral? = nil
    ) throws {
        self.identity = identity
        self.mode = mode
        self.psk = psk
        self.expectedFingerprint = expectedFingerprint
        let ephemeral = try ephemeral ?? .generate()
        self.ephemeral = ephemeral
        var writer = ByteWriter(capacity: HandshakeLayout.helloLength)
        writer.u16(HandshakeLayout.version)
        writer.u8(mode.rawValue)
        writer.bytes(try HandshakeLayout.hint(psk, mode, nonce: ephemeral.nonce, ephemeral: ephemeral.agreement.publicKey))
        writer.bytes(ephemeral.agreement.publicKey)
        writer.bytes(ephemeral.encapsulation.publicKey)
        writer.bytes(ephemeral.nonce)
        hello = writer.data
    }

    func finish(reply: Data) throws -> (message: Data, keys: SessionKeys) {
        try require(reply.count == HandshakeLayout.replyLength, "reply length")
        var reader = ByteReader(reply)
        let agreementKey = try reader.bytes(HandshakeLayout.agreementLength)
        let ciphertext = try reader.bytes(HandshakeLayout.ciphertextLength)
        let sealed = try reader.remainder()
        guard let agreed = try? CoreCrypto.agreeX25519(privateKey: ephemeral.agreement.privateKey, peerPublicKey: agreementKey) else {
            throw ProtocolFailure("bad responder ephemeral")
        }
        let shared = try BeemioCrypto.decapsulate(ephemeral.encapsulation.privateKey, ciphertext)
        ephemeral.agreement.privateKey.erase()
        ephemeral.encapsulation.privateKey.erase()
        let material = try BeemioCrypto.joined(agreed, shared, psk)

        let opening = try BeemioCrypto.hash(HandshakeLayout.handshakeTag, hello)
        let exchanged = SessionSchedule(material: material, transcript: try BeemioCrypto.hash(opening, agreementKey, ciphertext))
        let responder = try HandshakeLayout.openAuthentication(
            sealed, role: "R", key: exchanged.key("beemio hs responder"), transcript: exchanged.transcript
        )
        try require(ConstantTime.equals(responder.fingerprint, expectedFingerprint), "responder is not the expected device")

        let answered = try BeemioCrypto.hash(exchanged.transcript, sealed)
        let message = try HandshakeLayout.sealAuthentication(
            identity, role: "I", key: exchanged.key("beemio hs initiator"), transcript: answered
        )
        let session = SessionSchedule(material: material, transcript: try BeemioCrypto.hash(answered, message))
        return (message, SessionKeys(
            send: try session.key("beemio session initiator to responder"),
            receive: try session.key("beemio session responder to initiator"),
            channelBinding: try session.key("beemio channel binding"),
            peer: responder,
            mode: mode,
            candidateReference: nil
        ))
    }
}

struct HandshakeResponder {
    let reply: Data
    private let candidate: PskCandidate
    private let material: SecretBytes
    private let answered: Data
    private let initiatorKey: SecretBytes

    init?(hello: Data, identity: LocalIdentity, candidates: [PskCandidate], ephemeral: ResponderEphemeral? = nil) throws {
        guard hello.count == HandshakeLayout.helloLength else { return nil }
        var reader = ByteReader(hello)
        guard try reader.u16() == HandshakeLayout.version, let mode = HandshakeMode(rawValue: try reader.u8()) else { return nil }
        let hint = try reader.bytes(HandshakeLayout.hintLength)
        let agreementKey = try reader.bytes(HandshakeLayout.agreementLength)
        let encapsulationKey = try reader.bytes(HandshakeLayout.encapsulationKeyLength)
        let nonce = try reader.bytes(HandshakeLayout.nonceLength)

        var match: PskCandidate?
        for candidate in candidates where candidate.mode == mode {
            let expected = try HandshakeLayout.hint(candidate.psk, mode, nonce: nonce, ephemeral: agreementKey)
            if ConstantTime.equals(expected, hint), match == nil { match = candidate }
        }
        guard let chosen = match else { return nil }

        let ephemeral = try ephemeral ?? .generate()
        guard let agreed = try? CoreCrypto.agreeX25519(privateKey: ephemeral.agreement.privateKey, peerPublicKey: agreementKey),
              let encapsulated = try? ephemeral.encapsulate(encapsulationKey)
        else { return nil }
        ephemeral.agreement.privateKey.erase()
        material = try BeemioCrypto.joined(agreed, encapsulated.sharedSecret, chosen.psk)

        let opening = try BeemioCrypto.hash(HandshakeLayout.handshakeTag, hello)
        let exchanged = SessionSchedule(
            material: material,
            transcript: try BeemioCrypto.hash(opening, ephemeral.agreement.publicKey, encapsulated.ciphertext)
        )
        let sealed = try HandshakeLayout.sealAuthentication(
            chosen.responderIdentity ?? identity, role: "R",
            key: exchanged.key("beemio hs responder"), transcript: exchanged.transcript
        )
        initiatorKey = try exchanged.key("beemio hs initiator")
        answered = try BeemioCrypto.hash(exchanged.transcript, sealed)
        candidate = chosen
        reply = ephemeral.agreement.publicKey + encapsulated.ciphertext + sealed
    }

    func complete(finish: Data) throws -> SessionKeys {
        defer {
            material.erase()
            initiatorKey.erase()
        }
        try require(finish.count == HandshakeLayout.finishLength, "finish length")
        let initiator = try HandshakeLayout.openAuthentication(finish, role: "I", key: initiatorKey, transcript: answered)
        if let expected = candidate.expectedPeer {
            try require(initiator == expected, "initiator is not the paired device")
        }
        let session = SessionSchedule(material: material, transcript: try BeemioCrypto.hash(answered, finish))
        return SessionKeys(
            send: try session.key("beemio session responder to initiator"),
            receive: try session.key("beemio session initiator to responder"),
            channelBinding: try session.key("beemio channel binding"),
            peer: initiator,
            mode: candidate.mode,
            candidateReference: candidate.reference
        )
    }
}

enum ShortAuthentication {
    static func code(channelBinding: SecretBytes) throws -> String {
        let digest = try channelBinding.withData {
            try BeemioCrypto.derive($0, info: Data("beemio sas v1".utf8), length: 8)
        }
        let value = digest.reduce(UInt64(0)) { $0 << 8 | UInt64($1) }
        let digits = String((value >> 1) % 1_000_000)
        let padded = String(repeating: "0", count: 6 - digits.count) + digits
        return padded.prefix(3) + " " + padded.suffix(3)
    }
}
