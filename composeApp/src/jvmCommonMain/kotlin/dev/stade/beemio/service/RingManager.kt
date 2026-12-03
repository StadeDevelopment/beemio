package dev.stade.beemio.service

import dev.stade.beemio.core.ONION_KEY_LEN
import dev.stade.beemio.core.PairKind
import dev.stade.beemio.core.Peer
import dev.stade.beemio.core.PublicIdentity
import dev.stade.beemio.core.RING_KEY_LEN
import dev.stade.beemio.core.Ring
import dev.stade.beemio.core.RingKey
import dev.stade.beemio.core.RingRecord
import dev.stade.beemio.core.RingState
import dev.stade.beemio.crypto.CryptoApi
import dev.stade.beemio.crypto.toHex
import dev.stade.beemio.crypto.zero

val NO_ONION = ByteArray(ONION_KEY_LEN)

class RingManager(private val crypto: CryptoApi) {

    @Volatile var state: RingState? = null
        private set

    private lateinit var self: String

    fun fingerprintOf(identity: PublicIdentity): String = identity.fingerprint(crypto).toHex()

    fun start(selfIdentity: PublicIdentity, saved: RingState?, label: String, platform: String, onion: ByteArray?, now: Long) {
        self = fingerprintOf(selfIdentity)
        state = saved?.takeUnless { it.isRemoved(self) } ?: RingState(
            current = RingKey(crypto.randomBytes(RING_KEY_LEN), 0, now, self),
            previous = null,
            records = mapOf(self to RingRecord(selfIdentity, self, label, platform, onion ?: NO_ONION, 1, now, self, false))
        )
        updateSelf(selfIdentity, label, platform, onion, now)
    }

    fun clear() {
        state?.let { s ->
            s.current.key.zero()
            s.previous?.key?.zero()
        }
        state = null
    }

    fun updateSelf(identity: PublicIdentity, label: String, platform: String, onion: ByteArray?, now: Long): Boolean {
        val s = state ?: return false
        val mine = s.records[self]
        val candidate = RingRecord(
            identity, self, label, platform, onion ?: mine?.onionKey ?: NO_ONION,
            (mine?.revision ?: 0) + 1, maxOf(now, (mine?.updatedAt ?: 0) + 1), self, false
        )
        if (mine != null && mine.sameContent(candidate)) return false
        state = RingState(s.current, s.previous, s.records + (self to candidate))
        return true
    }

    fun remove(fingerprint: String, now: Long): Boolean {
        val s = state ?: return false
        if (fingerprint == self) return false
        val existing = s.records[fingerprint] ?: return false
        val tomb = RingRecord(
            existing.identity, fingerprint, existing.label, existing.platform, existing.onionKey,
            existing.revision + 1, maxOf(now, existing.updatedAt + 1), self, true
        )
        val rotated = RingKey(crypto.randomBytes(RING_KEY_LEN), s.current.generation + 1, now, self)
        state = RingState(rotated, s.current, s.records + (fingerprint to tomb))
        return true
    }

    fun adopt(remote: RingState, now: Long): RingState {
        val merged = Ring.merge(crypto, checkNotNull(state), remote, self, now)
        state = merged
        return merged
    }

    fun isRemoved(fingerprint: String) = state?.isRemoved(fingerprint) == true

    fun selfRemoved() = isRemoved(self)

    fun isMember(fingerprint: String) = state?.records?.get(fingerprint)?.removed == false

    fun derivedPeers(direct: Set<String>): List<Peer> {
        val s = state ?: return emptyList()
        return s.members()
            .filter { it.fingerprint != self && it.fingerprint !in direct }
            .map {
                Peer(
                    identity = it.identity,
                    label = it.label,
                    platform = it.platform,
                    kind = PairKind.OwnDevice,
                    onionKey = it.onionKey,
                    psk = Ring.pairPsk(crypto, s.current, self, it.fingerprint),
                    pairedAtEpochSec = it.updatedAt
                )
            }
    }

    fun previousPsk(fingerprint: String): ByteArray? {
        val prev = state?.previous ?: return null
        return Ring.pairPsk(crypto, prev, self, fingerprint)
    }

    fun recordOf(fingerprint: String): RingRecord? = state?.records?.get(fingerprint)
}
