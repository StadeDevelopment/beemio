import BeemioTesting
import Foundation
import StadeCrypto
import XCTest
@testable import BeemioKit

final class HandshakeGoldenTests: XCTestCase {
    private func assertKeys(_ keys: SessionKeys, _ golden: Golden, line: UInt = #line) {
        XCTAssertEqual(keys.send.bytes, golden["send"].data, line: line)
        XCTAssertEqual(keys.receive.bytes, golden["receive"].data, line: line)
        XCTAssertEqual(keys.channelBinding.bytes, golden["binding"].data, line: line)
        XCTAssertEqual(keys.peer.fingerprint, golden["peer"].data, line: line)
        XCTAssertEqual(Int(keys.mode.rawValue), golden["mode"].int, line: line)
        XCTAssertEqual(keys.candidateReference, golden["ref"].optionalText, line: line)
    }

    private func initiatorEphemeral(_ golden: Golden) -> InitiatorEphemeral {
        InitiatorEphemeral(
            agreement: CoreKeyPair(publicKey: golden["initiatorXPublic"].data, privateKey: golden["initiatorX"].secret),
            encapsulation: CoreKeyPair(publicKey: golden["initiatorKemPublic"].data, privateKey: golden["initiatorKem"].secret),
            nonce: golden["nonce"].data
        )
    }

    private func responder(_ golden: Golden, _ people: TestPeople, hello: Data? = nil) throws -> HandshakeResponder? {
        let ciphertext = golden["kemCiphertext"].data
        let shared = golden["kemShared"].data
        let mode = HandshakeMode(rawValue: UInt8(golden["mode"].int))!
        let candidate = PskCandidate(
            reference: golden["responderKeys"]["ref"].text, mode: mode, psk: golden["psk"].secret,
            expectedPeer: mode == .trusted ? people.alice.publicIdentity : nil,
            responderIdentity: golden["responderIsCarol"].bool ? people.carol : nil
        )
        return try HandshakeResponder(
            hello: hello ?? golden["hello"].data, identity: people.bob,
            candidates: [PskCandidate(reference: "decoy", mode: mode, psk: SecretBytes(copying: Data(count: 32)), expectedPeer: nil), candidate],
            ephemeral: ResponderEphemeral(
                agreement: CoreKeyPair(publicKey: golden["responderXPublic"].data, privateKey: golden["responderX"].secret)
            ) { _ in Encapsulation(ciphertext: ciphertext, sharedSecret: SecretBytes(copying: shared)) }
        )
    }

    func testBothSidesProduceKotlinBytes() throws {
        let people = try TestPeople()
        let cases = try Golden.load("handshakes").list
        XCTAssertEqual(cases.count, 3)
        for golden in cases {
            let mode = HandshakeMode(rawValue: UInt8(golden["mode"].int))!
            let expected = golden["responderIsCarol"].bool ? people.carol : people.bob
            let initiator = try HandshakeInitiator(
                identity: people.alice, mode: mode, psk: golden["psk"].secret,
                expectedFingerprint: expected.publicIdentity.fingerprint, ephemeral: initiatorEphemeral(golden)
            )
            XCTAssertEqual(initiator.hello, golden["hello"].data)
            let answer = try XCTUnwrap(responder(golden, people))
            XCTAssertEqual(answer.reply, golden["reply"].data)
            let (finish, keys) = try initiator.finish(reply: golden["reply"].data)
            XCTAssertEqual(finish, golden["finish"].data)
            assertKeys(keys, golden["initiatorKeys"])
            assertKeys(try answer.complete(finish: golden["finish"].data), golden["responderKeys"])
            XCTAssertEqual(try ShortAuthentication.code(channelBinding: keys.channelBinding), golden["sas"].text)
        }
    }

    func testMessageLengths() throws {
        XCTAssertEqual(HandshakeLayout.helloLength, 1267)
        XCTAssertEqual(HandshakeLayout.replyLength, 6493)
        XCTAssertEqual(HandshakeLayout.finishLength, 5373)
    }

    func testTamperingIsRejected() throws {
        let people = try TestPeople()
        let golden = try Golden.load("handshakes").list[0]
        func flipped(_ data: Data, _ index: Int) -> Data {
            var copy = data
            copy[index] ^= 1
            return copy
        }
        for index in [0, 40, 2000] {
            let initiator = try HandshakeInitiator(
                identity: people.alice, mode: .trusted, psk: golden["psk"].secret,
                expectedFingerprint: people.bob.publicIdentity.fingerprint, ephemeral: initiatorEphemeral(golden)
            )
            XCTAssertThrowsError(try initiator.finish(reply: flipped(golden["reply"].data, index)))
        }
        let answer = try XCTUnwrap(responder(golden, people))
        XCTAssertThrowsError(try answer.complete(finish: flipped(golden["finish"].data, 100)))
        for index in [1, 2, 5, 25, 1250] {
            XCTAssertNil(try responder(golden, people, hello: flipped(golden["hello"].data, index)))
        }
        XCTAssertNil(try responder(golden, people, hello: Data(golden["hello"].data.dropLast())))
    }

    func testWrongResponderIsRejected() throws {
        let people = try TestPeople()
        let golden = try Golden.load("handshakes").list[0]
        let initiator = try HandshakeInitiator(
            identity: people.alice, mode: .trusted, psk: golden["psk"].secret,
            expectedFingerprint: people.carol.publicIdentity.fingerprint, ephemeral: initiatorEphemeral(golden)
        )
        XCTAssertThrowsError(try initiator.finish(reply: golden["reply"].data)) {
            XCTAssertEqual($0 as? ProtocolFailure, ProtocolFailure("responder is not the expected device"))
        }
    }

    func testTrustedModeRequiresThePairedInitiator() throws {
        let people = try TestPeople()
        let psk = SecretBytes(copying: try CoreCrypto.randomBytes(32))
        let initiator = try HandshakeInitiator(
            identity: people.carol, mode: .trusted, psk: psk, expectedFingerprint: people.bob.publicIdentity.fingerprint
        )
        let answer = try XCTUnwrap(HandshakeResponder(hello: initiator.hello, identity: people.bob, candidates: [
            PskCandidate(reference: "alice", mode: .trusted, psk: psk, expectedPeer: people.alice.publicIdentity)
        ]))
        let (finish, _) = try initiator.finish(reply: answer.reply)
        XCTAssertThrowsError(try answer.complete(finish: finish))
    }

    func testChannelFramesMatchKotlin() throws {
        let golden = try Golden.load("channel")
        var sealer = FrameSealer(key: golden["key"].secret)
        var opener = FrameOpener(key: golden["key"].secret)
        for frame in golden["frames"].list {
            XCTAssertEqual(try sealer.seal(frame["plain"].data), frame["frame"].data)
            XCTAssertEqual(try opener.open(frame["frame"].data), frame["plain"].data)
        }
        XCTAssertThrowsError(try opener.open(golden["frames"].list[0]["frame"].data))
        XCTAssertThrowsError(try sealer.seal(Data(count: FrameSealer.plaintextLimit + 1)))
    }

    func testLiveHandshakeOverAPipe() async throws {
        let people = try TestPeople()
        let psk = SecretBytes(copying: try CoreCrypto.randomBytes(32))
        let (left, right) = await PipeEnd.pair()
        async let answering = SecureChannel.respond(right, identity: people.bob) {
            [PskCandidate(reference: "alice", mode: .trusted, psk: psk, expectedPeer: people.alice.publicIdentity)]
        }
        let initiator = try await SecureChannel.initiate(
            left, identity: people.alice, mode: .trusted, psk: psk, expectedFingerprint: people.bob.publicIdentity.fingerprint
        )
        let responder = try await XCTUnwrapAsync(await answering)
        try await initiator.send(Data("ping".utf8))
        let received = try await responder.receive()
        XCTAssertEqual(received, Data("ping".utf8))
        XCTAssertEqual(initiator.channelBinding.bytes, responder.channelBinding.bytes)
    }

    func testUnknownPskClosesTheConnection() async throws {
        let people = try TestPeople()
        let (left, right) = await PipeEnd.pair()
        async let answering = SecureChannel.respond(right, identity: people.bob) { [] }
        do {
            _ = try await SecureChannel.initiate(
                left, identity: people.alice, mode: .pairing, psk: SecretBytes(copying: Data(count: 32)),
                expectedFingerprint: people.bob.publicIdentity.fingerprint
            )
            XCTFail("handshake must not succeed")
        } catch {}
        let channel = try await answering
        XCTAssertNil(channel)
    }
}

func XCTUnwrapAsync<Value>(_ value: Value?) throws -> Value {
    try XCTUnwrap(value)
}
