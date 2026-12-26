import Foundation
import StadeCrypto

struct OutgoingRecord: Codable, Equatable, Sendable {
    struct Item: Codable, Equatable, Sendable {
        let path: String
        let size: Int64
        let storedName: String
    }

    let identifier: Data
    let peer: Data
    let items: [Item]
    let offer: Data
    var touchedAt: Int64

    var isWithdrawn: Bool { items.isEmpty }

    func withdrawn() -> OutgoingRecord {
        OutgoingRecord(identifier: identifier, peer: peer, items: [], offer: offer, touchedAt: touchedAt)
    }
}

struct LocalState: Sendable {
    let identity: LocalIdentity
    var label: String
    var onion: OnionIdentity
    var peers: [Peer]
    var ring: RingState?
    var outgoing: [OutgoingRecord]

    private struct StoredPeer: Codable {
        let identity: Data
        let label: String
        let platform: String
        let kind: PairKind
        let onionKey: Data
        let psk: Data
        let pairedAt: Int64
    }

    private struct StoredKey: Codable {
        let key: Data
        let generation: Int64
        let updatedAt: Int64
        let updatedBy: Data

        init(_ key: RingKey) throws {
            self.key = try key.key.withData { Data($0) }
            generation = key.generation
            updatedAt = key.updatedAt
            updatedBy = key.updatedBy
        }

        func restored() -> RingKey {
            RingKey(key: SecretBytes(copying: key), generation: generation, updatedAt: updatedAt, updatedBy: updatedBy)
        }
    }

    private struct StoredRing: Codable {
        let state: Data
        let previous: StoredKey?
    }

    private struct Stored: Codable {
        var version = 1
        let identity: Data
        let label: String
        let onionSeed: Data
        let peers: [StoredPeer]
        let ring: StoredRing?
        let outgoing: [OutgoingRecord]
    }

    func encoded(wrappingKey: SecretBytes) throws -> Data {
        try JSONEncoder().encode(Stored(
            identity: try identity.seal(wrappingKey: wrappingKey),
            label: label,
            onionSeed: try onion.seed.withData { Data($0) },
            peers: try peers.map { peer in
                StoredPeer(
                    identity: peer.identity.encoded, label: peer.label, platform: peer.platform, kind: peer.kind,
                    onionKey: peer.onionKey, psk: try peer.psk.withData { Data($0) }, pairedAt: peer.pairedAt
                )
            },
            ring: try ring.map { StoredRing(state: try Ring.encode($0), previous: try $0.previous.map(StoredKey.init)) },
            outgoing: outgoing
        ))
    }

    static func decode(_ data: Data, wrappingKey: SecretBytes) throws -> LocalState {
        let stored = try JSONDecoder().decode(Stored.self, from: data)
        guard stored.version == 1 else { throw VaultFailure.damaged }
        return LocalState(
            identity: try LocalIdentity.open(stored.identity, wrappingKey: wrappingKey),
            label: stored.label,
            onion: try OnionIdentity(seed: SecretBytes(copying: stored.onionSeed)),
            peers: try stored.peers.map { peer in
                Peer(
                    identity: try PublicIdentity(decoding: peer.identity), label: peer.label, platform: peer.platform, kind: peer.kind,
                    onionKey: peer.onionKey, psk: SecretBytes(copying: peer.psk), pairedAt: peer.pairedAt
                )
            },
            ring: try stored.ring.map { ring in
                let state = try Ring.decode(ring.state)
                return RingState(current: state.current, previous: ring.previous?.restored(), records: state.records)
            },
            outgoing: stored.outgoing
        )
    }
}
