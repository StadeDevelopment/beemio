import CryptoKit
import Foundation
import StadeCrypto
import StadeTor
import XCTest
@testable import BeemioKit

final class CoreGoldenTests: XCTestCase {
    func testDigestsAndBase32MatchKotlin() throws {
        let golden = try Golden.load("primitives")
        for item in golden["digests"].list {
            let input = item["input"].data
            XCTAssertEqual(try BeemioCrypto.hash(input), item["blake2b"].data)
            XCTAssertEqual(Keccak.sha3256(input), item["sha3"].data)
            XCTAssertEqual(Base32.encode(input), item["base32"].text)
            XCTAssertEqual(Base32.decode(item["base32"].text), input)
        }
        for item in golden["base32Decoding"].list {
            XCTAssertEqual(Base32.decode(item["text"].text), item["bytes"].optionalData, item["text"].text)
        }
    }

    func testSha3MatchesCryptoKit() throws {
        guard #available(macOS 26, iOS 26, *) else { throw XCTSkip("CryptoKit has no SHA-3 here") }
        for length in 0..<300 {
            let input = try CoreCrypto.randomBytes(length)
            XCTAssertEqual(Keccak.sha3256(input), Data(SHA3_256.hash(data: input)))
        }
    }

    func testKeyDerivationMatchesKotlin() throws {
        let golden = try Golden.load("primitives")
        for item in golden["hkdf"].list {
            let output = try BeemioCrypto.derive(item["secret"].data, salt: item["salt"].data, info: item["info"].data, length: 48)
            XCTAssertEqual(output, item["output"].data)
        }
        let kdf = golden["argon2id"]
        let parameters = Argon2Parameters(memoryKib: kdf["memoryKib"].int, iterations: kdf["iterations"].int, parallelism: kdf["parallelism"].int)
        XCTAssertEqual(parameters, DeviceVault.interactive)
        XCTAssertEqual(
            try CoreCrypto.argon2id(password: kdf["password"].data, salt: kdf["salt"].data, parameters: parameters).bytes, kdf["output"].data
        )
    }

    func testOnionAddressesMatchKotlin() throws {
        let golden = try Golden.load("primitives")
        for item in golden["onions"].list {
            XCTAssertEqual(try OnionAddress.address(publicKey: item["key"].data), item["address"].text)
        }
        for item in golden["onionDecoding"].list {
            XCTAssertEqual(OnionAddress.publicKey(address: item["text"].text), item["key"].optionalData, item["text"].text)
        }
    }

    func testOnionIdentityKeepsItsAddress() throws {
        let first = try OnionIdentity.generate()
        let second = try OnionIdentity(seed: SecretBytes(copying: first.seed.bytes))
        XCTAssertEqual(try first.address, try second.address)
        XCTAssertEqual(OnionAddress.publicKey(address: try first.address), first.publicKey)
    }

    func testPinWaitsMatchKotlin() throws {
        let waits = try Golden.load("primitives")["lockouts"].list.map(\.int64)
        XCTAssertEqual(waits.indices.map(PinRules.lockoutSeconds(afterFailures:)), waits)
    }

    func testIdentitiesMatchKotlin() throws {
        let golden = try Golden.load("identities")
        for name in ["alice", "bob", "carol"] {
            let identity = try LocalIdentity.importing(record: golden[name]["record"].data)
            XCTAssertEqual(identity.publicIdentity.encoded, golden[name]["public"].data)
            XCTAssertEqual(identity.publicIdentity.fingerprint, golden[name]["fingerprint"].data)
            XCTAssertEqual(identity.publicIdentity.beemId, golden[name]["beemId"].text)
        }
        for item in golden["ids"].list {
            XCTAssertEqual(PublicIdentity.beemId(digest: item["digest"].data), item["id"].text)
        }
    }

    func testSignaturesMatchKotlin() throws {
        let golden = try Golden.load("identities")
        let alice = try LocalIdentity.importing(record: golden["alice"]["record"].data)
        let message = golden["message"].data
        XCTAssertEqual(try alice.sign(message), golden["signature"].data)
        XCTAssertTrue(alice.publicIdentity.verify(message, signature: golden["signature"].data))
        XCTAssertFalse(alice.publicIdentity.verify(message + [0], signature: golden["signature"].data))
        for rejected in golden["rejected"].list {
            XCTAssertFalse(alice.publicIdentity.verify(message, signature: rejected.data))
        }
    }

    func testSealedIdentityFromKotlinOpens() throws {
        let golden = try Golden.load("identities")
        let opened = try LocalIdentity.open(golden["sealed"].data, wrappingKey: golden["sealKey"].secret)
        XCTAssertEqual(opened.publicIdentity.encoded, golden["alice"]["public"].data)
        XCTAssertThrowsError(try LocalIdentity.open(golden["sealed"].data, wrappingKey: SecretBytes(copying: Data(count: 32))))
        let resealed = try opened.seal(wrappingKey: golden["sealKey"].secret)
        XCTAssertEqual(try LocalIdentity.open(resealed, wrappingKey: golden["sealKey"].secret).publicIdentity, opened.publicIdentity)
    }
}
