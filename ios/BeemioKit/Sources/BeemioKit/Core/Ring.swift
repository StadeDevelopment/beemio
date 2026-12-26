import Foundation
import StadeCrypto

struct RingRecord: Sendable {
    let identity: PublicIdentity
    let label: String
    let platform: String
    let onionKey: Data
    let revision: Int64
    let updatedAt: Int64
    let updatedBy: Data
    let removed: Bool

    func hasSameContent(as other: RingRecord) -> Bool {
        label == other.label && platform == other.platform && onionKey == other.onionKey && removed == other.removed
    }
}

struct RingKey: Sendable {
    let key: SecretBytes
    let generation: Int64
    let updatedAt: Int64
    let updatedBy: Data
}

struct RingState: Sendable {
    let current: RingKey
    let previous: RingKey?
    let records: [Data: RingRecord]

    func isRemoved(_ fingerprint: Data) -> Bool { records[fingerprint]?.removed == true }
    var members: [RingRecord] { records.values.filter { !$0.removed } }
}

enum Ring {
    static let recordLimit = 256
    private static let counterLimit: Int64 = 1 << 53
    static let messageTag: UInt8 = 0x20

    static func merge(
        local: RingState,
        remote: RingState,
        selfFingerprint: Data,
        now: Int64,
        freshKey: () throws -> SecretBytes = BeemioCrypto.randomKey
    ) throws -> RingState {
        var records = local.records
        for (fingerprint, incoming) in remote.records {
            guard let mine = records[fingerprint] else {
                records[fingerprint] = incoming
                continue
            }
            let winner = newer(mine, incoming)
            if winner.removed || !(mine.removed || incoming.removed) {
                records[fingerprint] = winner
            } else {
                let tombstone = mine.removed ? mine : incoming
                records[fingerprint] = RingRecord(
                    identity: winner.identity,
                    label: winner.label,
                    platform: winner.platform,
                    onionKey: winner.onionKey,
                    revision: max(winner.revision, tombstone.revision),
                    updatedAt: max(winner.updatedAt, tombstone.updatedAt),
                    updatedBy: tombstone.updatedBy,
                    removed: true
                )
            }
        }
        try require(records.count <= recordLimit, "too many ring records")
        var current = local.current
        var previous = local.previous
        if prefersRemote(local.current, remote.current), !remote.current.key.matches(local.current.key) {
            previous = local.current
            current = remote.current
        }
        if records[current.updatedBy]?.removed == true {
            previous = current
            current = RingKey(key: try freshKey(), generation: current.generation &+ 1, updatedAt: now, updatedBy: selfFingerprint)
        }
        return RingState(current: current, previous: previous, records: records)
    }

    static func pairPsk(_ key: RingKey, _ first: Data, _ second: Data) throws -> SecretBytes {
        let salt = first.lexicographicallyPrecedes(second) ? first + second : second + first
        var output = try key.key.withData {
            try BeemioCrypto.derive($0, salt: salt, info: Data("beemio ring psk v1".utf8) + bigEndianBytes(UInt64(bitPattern: key.generation)))
        }
        return SecretBytes(consuming: &output)
    }

    static func encode(_ state: RingState) throws -> Data {
        var writer = ByteWriter(capacity: 4096)
        writer.u8(messageTag)
        try state.current.key.withData { writer.bytes($0) }
        writer.i64(state.current.generation)
        writer.i64(state.current.updatedAt)
        writer.bytes(state.current.updatedBy)
        writer.u32(UInt32(state.records.count))
        for (_, record) in state.records.sorted(by: { $0.key.lexicographicallyPrecedes($1.key) }) {
            writer.bytes(record.identity.encoded)
            try writer.text(DeviceLabel.truncated(record.label, units: DeviceLabel.unitLimit, bytes: DeviceLabel.ringByteLimit))
            try writer.text(DeviceLabel.platform(record.platform))
            writer.bytes(record.onionKey)
            writer.i64(record.revision)
            writer.i64(record.updatedAt)
            writer.bytes(record.updatedBy)
            writer.u8(record.removed ? 1 : 0)
        }
        return writer.data
    }

    static func decode(_ bytes: Data) throws -> RingState {
        var reader = ByteReader(bytes)
        try require(try reader.u8() == messageTag, "expected ring state")
        var keyBytes = try reader.bytes(BeemioCrypto.keyLength)
        let key = RingKey(
            key: SecretBytes(consuming: &keyBytes),
            generation: try counter(&reader),
            updatedAt: try counter(&reader),
            updatedBy: try reader.bytes(PublicIdentity.fingerprintLength)
        )
        let count = Int(try reader.u32())
        try require((1...recordLimit).contains(count), "ring record count")
        var records = [Data: RingRecord]()
        for _ in 0..<count {
            let identity = try PublicIdentity(decoding: reader.bytes(PublicIdentity.length))
            let label = try reader.shortBytes()
            try require(label.count <= DeviceLabel.ringByteLimit, "label too long")
            let platform = DeviceLabel.platform(try reader.text())
            let onionKey = try reader.bytes(OnionAddress.keyLength)
            let revision = try counter(&reader)
            let updatedAt = try counter(&reader)
            let updatedBy = try reader.bytes(PublicIdentity.fingerprintLength)
            let removed = try reader.u8()
            try require(removed <= 1, "removed flag")
            try require(records[identity.fingerprint] == nil, "duplicate ring record")
            records[identity.fingerprint] = RingRecord(
                identity: identity,
                label: DeviceLabel.incoming(label),
                platform: platform,
                onionKey: onionKey,
                revision: revision,
                updatedAt: updatedAt,
                updatedBy: updatedBy,
                removed: removed == 1
            )
        }
        try reader.end()
        return RingState(current: key, previous: nil, records: records)
    }

    private static func counter(_ reader: inout ByteReader) throws -> Int64 {
        let value = try reader.i64()
        try require((0...counterLimit).contains(value), "ring counter out of range")
        return value
    }

    static func isRingMessage(_ message: Data) -> Bool { message.first == messageTag }

    private static func newer(_ left: RingRecord, _ right: RingRecord) -> RingRecord {
        if left.revision != right.revision { return left.revision > right.revision ? left : right }
        if left.updatedAt != right.updatedAt { return left.updatedAt > right.updatedAt ? left : right }
        if left.removed != right.removed { return left.removed ? left : right }
        return left.updatedBy.lexicographicallyPrecedes(right.updatedBy) ? right : left
    }

    private static func prefersRemote(_ local: RingKey, _ remote: RingKey) -> Bool {
        if local.generation != remote.generation { return remote.generation > local.generation }
        if local.updatedAt != remote.updatedAt { return remote.updatedAt > local.updatedAt }
        return local.updatedBy.lexicographicallyPrecedes(remote.updatedBy)
    }
}
