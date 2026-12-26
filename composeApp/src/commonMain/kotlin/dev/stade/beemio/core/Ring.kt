package dev.stade.beemio.core

import dev.stade.beemio.crypto.CryptoApi
import dev.stade.beemio.crypto.hexToBytes
import dev.stade.beemio.crypto.toHex
import kotlinx.coroutines.withTimeoutOrNull

const val RING_KEY_LEN = 32
const val MAX_RING_RECORDS = 256
private const val MAX_RING_COUNTER = 1L shl 53
private const val RING_STATE = 0x20
private const val RING_TIMEOUT_MS = 60_000L
private val RING_PSK_INFO = "beemio ring psk v1".encodeToByteArray()

class RingRecord(
    val identity: PublicIdentity,
    val fingerprint: String,
    val label: String,
    val platform: String,
    val onionKey: ByteArray,
    val revision: Long,
    val updatedAt: Long,
    val updatedBy: String,
    val removed: Boolean
) {
    fun sameContent(o: RingRecord) = label == o.label && platform == o.platform &&
        onionKey.contentEquals(o.onionKey) && removed == o.removed
}

class RingKey(val key: ByteArray, val generation: Long, val updatedAt: Long, val updatedBy: String) {
    init { require(key.size == RING_KEY_LEN) { "ring key length" } }
}

class RingState(val current: RingKey, val previous: RingKey?, val records: Map<String, RingRecord>) {
    fun isRemoved(fingerprint: String) = records[fingerprint]?.removed == true
    fun members(): List<RingRecord> = records.values.filter { !it.removed }
}

object Ring {

    fun newer(a: RingRecord, b: RingRecord): RingRecord {
        if (a.revision != b.revision) return if (a.revision > b.revision) a else b
        if (a.updatedAt != b.updatedAt) return if (a.updatedAt > b.updatedAt) a else b
        if (a.removed != b.removed) return if (a.removed) a else b
        return if (a.updatedBy >= b.updatedBy) a else b
    }

    fun newerKey(a: RingKey, b: RingKey): RingKey {
        if (a.generation != b.generation) return if (a.generation > b.generation) a else b
        if (a.updatedAt != b.updatedAt) return if (a.updatedAt > b.updatedAt) a else b
        return if (a.updatedBy >= b.updatedBy) a else b
    }

    fun merge(
        crypto: CryptoApi,
        local: RingState,
        remote: RingState,
        self: String,
        now: Long
    ): RingState {
        val records = HashMap(local.records)
        for ((fp, incoming) in remote.records) {
            val mine = records[fp]
            records[fp] = if (mine == null) incoming else {
                val winner = newer(mine, incoming)
                if (winner.removed || !(mine.removed || incoming.removed)) winner
                else {
                    val tomb = if (mine.removed) mine else incoming
                    RingRecord(
                        winner.identity, winner.fingerprint, winner.label, winner.platform, winner.onionKey,
                        maxOf(winner.revision, tomb.revision), maxOf(winner.updatedAt, tomb.updatedAt),
                        tomb.updatedBy, removed = true
                    )
                }
            }
        }
        protocol(records.size <= MAX_RING_RECORDS) { "too many ring records" }
        var current = local.current
        var previous = local.previous
        val winner = newerKey(local.current, remote.current)
        if (winner !== local.current && !winner.key.contentEquals(local.current.key)) {
            previous = local.current
            current = winner
        }
        if (records[current.updatedBy]?.removed == true) {
            previous = current
            current = RingKey(crypto.randomBytes(RING_KEY_LEN), current.generation + 1, now, self)
        }
        return RingState(current, previous, records)
    }

    fun pairPsk(crypto: CryptoApi, key: RingKey, a: String, b: String): ByteArray {
        val (lo, hi) = if (a <= b) a to b else b to a
        val salt = lo.hexToBytes() + hi.hexToBytes()
        return crypto.hkdf(key.key, salt, RING_PSK_INFO + longToBytes(key.generation), PSK_LEN)
    }

    fun encode(state: RingState): ByteArray {
        val w = ByteWriter(4096)
            .u8(RING_STATE)
            .bytes(state.current.key)
            .u64(state.current.generation)
            .u64(state.current.updatedAt)
            .bytes(state.current.updatedBy.hexToBytes())
            .u32(state.records.size.toLong())
        for (r in state.records.values) {
            w.bytes(r.identity.encoded())
                .text(DeviceLabel.fit(r.label, DeviceLabel.MAX_RING_BYTES))
                .text(r.platform.take(16))
                .bytes(r.onionKey)
                .u64(r.revision)
                .u64(r.updatedAt)
                .bytes(r.updatedBy.hexToBytes())
                .u8(if (r.removed) 1 else 0)
        }
        return w.toByteArray()
    }

    private fun ByteReader.counter(): Long = u64().also { protocol(it in 0..MAX_RING_COUNTER) { "ring counter out of range" } }

    fun decode(crypto: CryptoApi, bytes: ByteArray): RingState {
        val r = ByteReader(bytes)
        protocol(r.u8() == RING_STATE) { "expected ring state" }
        val key = RingKey(r.bytes(RING_KEY_LEN), r.counter(), r.counter(), r.bytes(FINGERPRINT_LEN).toHex())
        val count = r.u32()
        protocol(count in 1..MAX_RING_RECORDS.toLong()) { "ring record count" }
        val records = HashMap<String, RingRecord>()
        repeat(count.toInt()) {
            val identity = PublicIdentity.decode(r.bytes(PUBLIC_IDENTITY_LEN))
            val labelBytes = r.shortBytes()
            protocol(labelBytes.size <= DeviceLabel.MAX_RING_BYTES) { "label too long" }
            val label = labelBytes.decodeToString().filter { it.code >= 0x20 && it.code != 0x7F }.trim().ifEmpty { "Device" }
            val platform = r.text().take(16)
            val onion = r.bytes(ONION_KEY_LEN)
            val revision = r.counter()
            val updatedAt = r.counter()
            val by = r.bytes(FINGERPRINT_LEN).toHex()
            val removed = when (r.u8()) { 0 -> false; 1 -> true; else -> throw ProtocolException("removed flag") }
            val fp = identity.fingerprint(crypto).toHex()
            protocol(fp !in records) { "duplicate ring record" }
            records[fp] = RingRecord(identity, fp, label, platform, onion, revision, updatedAt, by, removed)
        }
        r.end()
        return RingState(key, null, records)
    }

    suspend fun exchangeAsInitiator(channel: SecureChannel, crypto: CryptoApi, local: RingState, self: String, now: Long): RingState {
        channel.send(encode(local))
        val reply = withTimeoutOrNull(RING_TIMEOUT_MS) { channel.receive() } ?: throw ProtocolException("no ring reply")
        return merge(crypto, local, decode(crypto, reply), self, now)
    }

    suspend fun exchangeAsResponder(
        channel: SecureChannel,
        crypto: CryptoApi,
        first: ByteArray,
        local: RingState,
        self: String,
        now: Long
    ): RingState {
        val merged = merge(crypto, local, decode(crypto, first), self, now)
        channel.send(encode(merged))
        return merged
    }

    fun isRingMessage(first: ByteArray): Boolean = first.isNotEmpty() && first[0].toInt() == RING_STATE
}
