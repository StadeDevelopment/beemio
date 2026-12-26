import BeemioTesting
import Foundation
import StadeCrypto
import XCTest
@testable import BeemioKit

final class PairingGoldenTests: XCTestCase {
    func testInvitesMatchKotlin() throws {
        let golden = try Golden.load("pairing")
        for item in golden["invites"].list {
            let invite = PairingInvite(
                kind: PairKind(rawValue: UInt8(item["kind"].int))!, fingerprint: item["fingerprint"].data, psk: item["psk"].secret,
                onionKey: item["onion"].data, expiresAt: UInt32(item["expires"].int64)
            )
            XCTAssertEqual(try invite.encoded(), item["code"].text)
        }
        for item in golden["beams"].list {
            let link = BeamLink(
                onionKey: item["onion"].data, clientAuthorization: item["clientAuth"].secret, psk: item["psk"].secret,
                senderFingerprint: item["fingerprint"].data, expiresAt: UInt32(item["expires"].int64)
            )
            XCTAssertEqual(try link.encoded(), item["code"].text)
        }
        for item in golden["decoding"].list {
            XCTAssertEqual(try PairingInvite(decoding: item["text"].text)?.encoded(), item["invite"].optionalText, item["text"].text)
            XCTAssertEqual(try BeamLink(decoding: item["text"].text)?.encoded(), item["beam"].optionalText, item["text"].text)
        }
    }

    func testExpiryBoundary() throws {
        let invite = try XCTUnwrap(PairingInvite(decoding: Golden.load("pairing")["invites"].list[0]["code"].text))
        XCTAssertFalse(invite.isExpired(at: Int64(invite.expiresAt) - 1))
        XCTAssertTrue(invite.isExpired(at: Int64(invite.expiresAt)))
    }

    func testComparisonCodesAndTrustedKeysMatchKotlin() throws {
        for item in try Golden.load("pairing")["sas"].list {
            XCTAssertEqual(try ShortAuthentication.code(channelBinding: item["binding"].secret), item["code"].text)
            XCTAssertEqual(try PairingSession.trustedPsk(channelBinding: item["binding"].secret).bytes, item["psk"].data)
        }
    }

    func testSessionsMatchKotlinAndRepairLongLabels() async throws {
        let people = try TestPeople()
        var repaired = 0
        for item in try Golden.load("pairing")["sessions"].list {
            let label = item["label"].text
            let (left, right) = await PipeEnd.pair()
            let sending = SecureChannel(connection: left, keys: sessionKeys(
                send: item["sendKey"].data, receive: item["receiveKey"].data, peer: people.bob.publicIdentity, mode: .pairing, binding: item["binding"].data
            ))
            let receiving = SecureChannel(connection: right, keys: sessionKeys(
                send: item["receiveKey"].data, receive: item["sendKey"].data, peer: people.alice.publicIdentity, mode: .pairing, binding: item["binding"].data
            ))
            let sender = DeviceInfo(label: label, platform: "android", onionKey: item["senderOnion"].data)
            let receiver = DeviceInfo(label: "Receiver", platform: "macos", onionKey: item["receiverOnion"].data)
            async let first = PairingSession().run(
                sending, kind: .ownDevice, device: sender, now: 1
            ) { _ in true }
            async let second = PairingSession().run(
                receiving, kind: .ownDevice, device: receiver, now: 1
            ) { _ in true }
            guard case .paired(let bob) = try await first, case .paired(let alice) = try await second else {
                return XCTFail("pairing must complete for \(label)")
            }
            XCTAssertEqual(alice.psk.bytes, bob.psk.bytes)
            XCTAssertEqual(alice.onionKey, item["senderOnion"].data)
            if DeviceLabel.outgoing(label).utf8.count == Data(String(decoding: label.utf16.prefix(32), as: UTF16.self).utf8).count {
                let senderFrames = await left.sent
                let receiverFrames = await right.sent
                XCTAssertEqual(senderFrames, item["senderFrames"].list.map(\.data), label)
                XCTAssertEqual(receiverFrames, item["receiverFrames"].list.map(\.data), label)
                XCTAssertEqual(alice.label, item["seenLabel"].text)
                XCTAssertEqual(alice.psk.bytes, item["psk"].data)
            } else {
                repaired += 1
                XCTAssertTrue(DeviceLabel.outgoing(label).utf8.count <= 64)
            }
        }
        XCTAssertEqual(repaired, 3)
    }

    func testKotlinRejectsLongLabelsThatSwiftShortens() throws {
        let failures = try Golden.load("pairing")["sessions"].list.filter { !$0["accepted"].bool }
        XCTAssertEqual(failures.count, 2)
        XCTAssertTrue(failures.allSatisfy { $0["label"].text.utf8.count > 64 })
    }

    func testDecliningEndsBothSides() async throws {
        let people = try TestPeople()
        let (left, right) = await PipeEnd.pair()
        let a = Data(repeating: 1, count: 32)
        let b = Data(repeating: 2, count: 32)
        let sending = SecureChannel(connection: left, keys: sessionKeys(send: a, receive: b, peer: people.bob.publicIdentity, mode: .pairing))
        let receiving = SecureChannel(connection: right, keys: sessionKeys(send: b, receive: a, peer: people.alice.publicIdentity, mode: .pairing))
        let device = DeviceInfo(label: "x", platform: "ios", onionKey: Data(count: 32))
        async let first = PairingSession().run(sending, kind: .contact, device: device, now: 1) { _ in false }
        async let second = PairingSession().run(receiving, kind: .contact, device: device, now: 1) { _ in true }
        guard case .declined = try await first, case .peerDeclined = try await second else { return XCTFail("both sides must see the refusal") }
    }

    func testARefusalIsSeenEvenWhenTheOtherSideHasAlreadyLeft() async throws {
        let people = try TestPeople()
        let (left, right) = await PipeEnd.pair()
        let a = Data(repeating: 1, count: 32)
        let b = Data(repeating: 2, count: 32)
        let sending = SecureChannel(connection: left, keys: sessionKeys(send: a, receive: b, peer: people.bob.publicIdentity, mode: .pairing))
        let receiving = SecureChannel(connection: right, keys: sessionKeys(send: b, receive: a, peer: people.alice.publicIdentity, mode: .pairing))
        let device = DeviceInfo(label: "x", platform: "ios", onionKey: Data(count: 32))
        let second = Task {
            try await PairingSession().run(receiving, kind: .contact, device: device, now: 1) { _ in
                while await left.isOpen { try? await Task.sleep(for: .milliseconds(5)) }
                return true
            }
        }
        let first = try await PairingSession().run(sending, kind: .contact, device: device, now: 1) { _ in false }
        await sending.close()
        guard case .declined = first, case .peerDeclined = try await second.value else { return XCTFail("both sides must see the refusal") }
    }
}

final class RingGoldenTests: XCTestCase {
    func testMergesMatchKotlin() throws {
        let golden = try Golden.load("rings")
        let mine = Data(hexadecimal: golden["self"].text)!
        var rotated = 0
        for item in golden["merges"].list {
            let local = try Ring.decode(item["local"].data)
            let remote = try Ring.decode(item["remote"].data)
            XCTAssertEqual(try Ring.encode(local), item["local"].data)
            let merged = try Ring.merge(local: local, remote: remote, selfFingerprint: mine, now: 77) {
                rotated += 1
                return item["fresh"].secret
            }
            XCTAssertEqual(try Ring.encode(merged), item["merged"].data)
            let previous = item["previous"]
            XCTAssertEqual(merged.previous?.key.bytes, previous["key"].optionalData)
            if previous.value != nil {
                XCTAssertEqual(merged.previous?.generation, previous["generation"].int64)
                XCTAssertEqual(merged.previous?.updatedBy, previous["updatedBy"].data)
            }
        }
        XCTAssertGreaterThan(rotated, 0)
    }

    func testPairKeysMatchKotlin() throws {
        let item = try Golden.load("rings")["pairPsk"]
        let key = RingKey(key: item["ringKey"].secret, generation: item["generation"].int64, updatedAt: 0, updatedBy: Data())
        XCTAssertEqual(try Ring.pairPsk(key, item["a"].data, item["b"].data).bytes, item["psk"].data)
        XCTAssertEqual(try Ring.pairPsk(key, item["b"].data, item["a"].data).bytes, item["reversed"].data)
    }

    func testMalformedStatesAreRejected() throws {
        for item in try Golden.load("rings")["rejected"].list {
            XCTAssertThrowsError(try Ring.decode(item.data))
        }
    }

    func testRemovingADeviceRotatesTheKey() throws {
        let people = try TestPeople()
        var ring = try DeviceRing(selfIdentity: people.alice.publicIdentity, saved: nil, label: "A", platform: "ios", onionKey: Data(count: 32), now: 1)
        let other = try DeviceRing(selfIdentity: people.bob.publicIdentity, saved: nil, label: "B", platform: "ios", onionKey: Data(count: 32), now: 2)
        try ring.adopt(other.state, now: 3)
        XCTAssertEqual(try ring.derivedPeers(excluding: []).map(\.label), ["B"])
        let before = ring.state.current.key.bytes
        try ring.remove(people.bob.publicIdentity.fingerprint, now: 4)
        XCTAssertNotEqual(ring.state.current.key.bytes, before)
        XCTAssertEqual(ring.state.previous?.key.bytes, before)
        XCTAssertTrue(try ring.derivedPeers(excluding: []).isEmpty)
        try ring.adopt(other.state, now: 5)
        XCTAssertFalse(ring.isMember(people.bob.publicIdentity.fingerprint))
    }

    func testExtremeRevisionsDoNotCrash() throws {
        let people = try TestPeople()
        let fingerprint = people.alice.publicIdentity.fingerprint
        let extreme = RingState(
            current: RingKey(key: SecretBytes(copying: Data(repeating: 1, count: 32)), generation: .max, updatedAt: .max, updatedBy: fingerprint),
            previous: nil,
            records: [fingerprint: RingRecord(
                identity: people.alice.publicIdentity, label: "Z", platform: "ios", onionKey: Data(count: 32),
                revision: .max, updatedAt: .max, updatedBy: fingerprint, removed: false
            )]
        )
        var ring = try DeviceRing(selfIdentity: people.alice.publicIdentity, saved: extreme, label: "A", platform: "ios", onionKey: Data(count: 32), now: 1)
        try ring.remove(people.bob.publicIdentity.fingerprint, now: 1)
        XCTAssertEqual(ring.state.records.count, 1)
    }

    func testCountersThatWouldOverflowAreRefused() throws {
        let people = try TestPeople()
        let fingerprint = people.alice.publicIdentity.fingerprint
        func state(generation: Int64 = 1, keyTime: Int64 = 1, revision: Int64 = 1, recordTime: Int64 = 1) throws -> Data {
            try Ring.encode(RingState(
                current: RingKey(
                    key: SecretBytes(copying: Data(repeating: 1, count: 32)), generation: generation, updatedAt: keyTime, updatedBy: fingerprint
                ),
                previous: nil,
                records: [fingerprint: RingRecord(
                    identity: people.alice.publicIdentity, label: "Z", platform: "ios", onionKey: Data(count: 32),
                    revision: revision, updatedAt: recordTime, updatedBy: fingerprint, removed: false
                )]
            ))
        }
        XCTAssertNoThrow(try Ring.decode(state()))
        for hostile in [Int64.max, .min, -1] {
            XCTAssertThrowsError(try Ring.decode(state(generation: hostile)))
            XCTAssertThrowsError(try Ring.decode(state(keyTime: hostile)))
            XCTAssertThrowsError(try Ring.decode(state(revision: hostile)))
            XCTAssertThrowsError(try Ring.decode(state(recordTime: hostile)))
        }
    }
}
