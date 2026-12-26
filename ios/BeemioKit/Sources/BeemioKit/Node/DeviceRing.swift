import Foundation
import StadeCrypto

struct DeviceRing: Sendable {
    private(set) var state: RingState
    let selfIdentity: PublicIdentity

    init(selfIdentity: PublicIdentity, saved: RingState?, label: String, platform: String, onionKey: Data, now: Int64) throws {
        self.selfIdentity = selfIdentity
        let fingerprint = selfIdentity.fingerprint
        if let saved, !saved.isRemoved(fingerprint) {
            state = saved
        } else {
            state = RingState(
                current: RingKey(key: try BeemioCrypto.randomKey(), generation: 0, updatedAt: now, updatedBy: fingerprint),
                previous: nil,
                records: [fingerprint: RingRecord(
                    identity: selfIdentity, label: label, platform: platform, onionKey: onionKey,
                    revision: 1, updatedAt: now, updatedBy: fingerprint, removed: false
                )]
            )
        }
        updateSelf(label: label, platform: platform, onionKey: onionKey, now: now)
    }

    var isSelfRemoved: Bool { state.isRemoved(selfIdentity.fingerprint) }

    func isMember(_ fingerprint: Data) -> Bool { state.records[fingerprint]?.removed == false }

    mutating func updateSelf(label: String, platform: String, onionKey: Data, now: Int64) {
        let fingerprint = selfIdentity.fingerprint
        let mine = state.records[fingerprint]
        let candidate = RingRecord(
            identity: selfIdentity, label: label, platform: platform, onionKey: onionKey,
            revision: (mine?.revision ?? 0) &+ 1, updatedAt: max(now, (mine?.updatedAt ?? 0) &+ 1), updatedBy: fingerprint, removed: false
        )
        if let mine, mine.hasSameContent(as: candidate) { return }
        replaceRecord(fingerprint, candidate, key: state.current, previous: state.previous)
    }

    mutating func remove(_ fingerprint: Data, now: Int64) throws {
        guard fingerprint != selfIdentity.fingerprint, let existing = state.records[fingerprint] else { return }
        let tombstone = RingRecord(
            identity: existing.identity, label: existing.label, platform: existing.platform, onionKey: existing.onionKey,
            revision: existing.revision &+ 1, updatedAt: max(now, existing.updatedAt &+ 1), updatedBy: selfIdentity.fingerprint, removed: true
        )
        let rotated = RingKey(
            key: try BeemioCrypto.randomKey(), generation: state.current.generation &+ 1, updatedAt: now, updatedBy: selfIdentity.fingerprint
        )
        replaceRecord(fingerprint, tombstone, key: rotated, previous: state.current)
    }

    mutating func adopt(_ remote: RingState, now: Int64) throws {
        state = try Ring.merge(local: state, remote: remote, selfFingerprint: selfIdentity.fingerprint, now: now)
    }

    func derivedPeers(excluding direct: Set<Data>) throws -> [Peer] {
        let mine = selfIdentity.fingerprint
        return try state.members
            .filter { $0.identity.fingerprint != mine && !direct.contains($0.identity.fingerprint) }
            .map { record in
                Peer(
                    identity: record.identity, label: record.label, platform: record.platform, kind: .ownDevice, onionKey: record.onionKey,
                    psk: try Ring.pairPsk(state.current, mine, record.identity.fingerprint), pairedAt: record.updatedAt
                )
            }
    }

    func previousPsk(_ fingerprint: Data) throws -> SecretBytes? {
        try state.previous.map { try Ring.pairPsk($0, selfIdentity.fingerprint, fingerprint) }
    }

    private mutating func replaceRecord(_ fingerprint: Data, _ record: RingRecord, key: RingKey, previous: RingKey?) {
        var records = state.records
        records[fingerprint] = record
        state = RingState(current: key, previous: previous, records: records)
    }
}
