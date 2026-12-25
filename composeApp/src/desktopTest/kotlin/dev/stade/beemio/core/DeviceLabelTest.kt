package dev.stade.beemio.core

import dev.stade.beemio.alice
import dev.stade.beemio.bob
import dev.stade.beemio.crypto
import dev.stade.beemio.pipe
import dev.stade.beemio.pq
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class DeviceLabelTest {

    private val phone = "\uD83D\uDCF1"

    private suspend fun labelSeenByPeer(label: String): String = coroutineScope {
        val (a, b) = pipe()
        val invitePsk = crypto.randomBytes(PSK_LEN)
        val onion = crypto.randomBytes(ONION_KEY_LEN)
        val shower = async {
            runCatching {
                val ch = assertNotNull(SecureChannel.respond(b, crypto, pq, bob) {
                    listOf(PskCandidate("invite", HandshakeMode.Pairing, invitePsk, null))
                })
                PairingSession(crypto).run(ch, PairKind.Contact, DeviceInfo("B", "linux", onion), 0) { _, _, _ -> true }
            }.also { if (it.isFailure) b.close() }
        }
        val mine = runCatching {
            val ch = SecureChannel.initiate(a, crypto, pq, alice, HandshakeMode.Pairing, invitePsk, bob.public.fingerprint(crypto))
            PairingSession(crypto).run(ch, PairKind.Contact, DeviceInfo(label, "linux", onion), 0) { _, _, _ -> true }
        }
        val theirs = shower.await().getOrThrow()
        assertIs<PairingResult.Paired>(mine.getOrThrow())
        assertIs<PairingResult.Paired>(theirs).peer.label
    }

    private fun labelAfterRing(label: String): String {
        val fp = alice.public.fingerprint(crypto).joinToString("") { "%02x".format(it) }
        val record = RingRecord(alice.public, fp, label, "linux", ByteArray(ONION_KEY_LEN), 1, 1, fp, false)
        val state = RingState(RingKey(ByteArray(RING_KEY_LEN), 1, 1, fp), null, mapOf(fp to record))
        return Ring.decode(crypto, Ring.encode(state)).records.getValue(fp).label
    }

    @Test
    fun aNameLongerThanThePairingByteLimitStillPairs() = runTest {
        assertEquals("한".repeat(21), labelSeenByPeer("한".repeat(32)))
    }

    @Test
    fun aNameAtThePairingByteLimitIsUntouched() = runTest {
        val name = "한".repeat(21) + "a"
        assertEquals(name, labelSeenByPeer(name))
    }

    @Test
    fun anEmojiOnTheNameLimitIsDroppedWholeWhenPairing() = runTest {
        assertEquals("a".repeat(31), labelSeenByPeer("a".repeat(31) + phone))
        assertEquals("a".repeat(30) + phone, labelSeenByPeer("a".repeat(30) + phone))
    }

    @Test
    fun anEmojiOnTheNameLimitIsDroppedWholeInTheRing() {
        assertEquals("a".repeat(31), labelAfterRing("a".repeat(31) + phone))
        assertEquals("a".repeat(30) + phone, labelAfterRing("a".repeat(30) + phone))
    }

    @Test
    fun aNameTheRingAlreadyCarriesIsNotShortened() {
        assertEquals("한".repeat(32), labelAfterRing("한".repeat(32)))
    }
}
