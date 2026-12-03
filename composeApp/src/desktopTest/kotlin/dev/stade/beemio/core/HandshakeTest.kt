package dev.stade.beemio.core

import dev.stade.beemio.alice
import dev.stade.beemio.bob
import dev.stade.beemio.crypto
import dev.stade.beemio.mallory
import dev.stade.beemio.pipe
import dev.stade.beemio.pq
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HandshakeTest {

    private val psk = crypto.randomBytes(PSK_LEN)

    private fun trusted(peer: Identity, key: ByteArray = psk) =
        PskCandidate("peer", HandshakeMode.Trusted, key, peer.public)

    @Test
    fun trustedHandshakeAgreesOnKeysAndIdentities() = runTest {
        val (a, b) = pipe()
        coroutineScope {
            val responder = async {
                SecureChannel.respond(b, crypto, pq, bob) { listOf(trusted(alice)) }
            }
            val initiator = SecureChannel.initiate(
                a, crypto, pq, alice, HandshakeMode.Trusted, psk, bob.public.fingerprint(crypto)
            )
            val r = assertNotNull(responder.await())
            assertTrue(initiator.peer.sameAs(crypto, bob.public))
            assertTrue(r.peer.sameAs(crypto, alice.public))
            assertContentEquals(initiator.channelBinding, r.channelBinding)
            assertEquals("peer", r.candidateRef)

            initiator.send("hello bob".encodeToByteArray())
            assertEquals("hello bob", r.receive()!!.decodeToString())
            r.send("hi alice".encodeToByteArray())
            assertEquals("hi alice", initiator.receive()!!.decodeToString())
        }
    }

    @Test
    fun unknownPskGetsNoReplyAtAll() = runTest {
        val (a, b) = pipe()
        coroutineScope {
            val responder = async {
                SecureChannel.respond(b, crypto, pq, bob) { listOf(trusted(alice)) }
            }
            val wrong = crypto.randomBytes(PSK_LEN)
            assertFailsWith<ProtocolException> {
                SecureChannel.initiate(a, crypto, pq, alice, HandshakeMode.Trusted, wrong, bob.public.fingerprint(crypto))
            }
            assertNull(responder.await())
            assertEquals(0, b.sent.size, "responder must not reveal anything to a prober")
        }
    }

    @Test
    fun responderRejectsAnInitiatorThatIsNotThePairedDevice() = runTest {
        val (a, b) = pipe()
        coroutineScope {
            val responder = async {
                runCatching { SecureChannel.respond(b, crypto, pq, bob) { listOf(trusted(alice)) } }
            }
            runCatching {
                SecureChannel.initiate(a, crypto, pq, mallory, HandshakeMode.Trusted, psk, bob.public.fingerprint(crypto))
            }
            val failure = responder.await().exceptionOrNull()
            assertTrue(failure is ProtocolException, "got $failure")
        }
    }

    @Test
    fun initiatorRejectsAnUnexpectedResponder() = runTest {
        val (a, b) = pipe()
        coroutineScope {
            val responder = async {
                runCatching { SecureChannel.respond(b, crypto, pq, mallory) { listOf(trusted(alice)) } }
            }
            val e = assertFailsWith<ProtocolException> {
                SecureChannel.initiate(a, crypto, pq, alice, HandshakeMode.Trusted, psk, bob.public.fingerprint(crypto))
            }
            assertTrue(e.message!!.contains("expected device"))
            responder.await()
        }
    }

    @Test
    fun tamperedReplyIsRejected() = runTest {
        val (a, b) = pipe()
        b.tamper = { frame -> frame.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() } }
        coroutineScope {
            val responder = async {
                runCatching { SecureChannel.respond(b, crypto, pq, bob) { listOf(trusted(alice)) } }
            }
            assertFailsWith<ProtocolException> {
                SecureChannel.initiate(a, crypto, pq, alice, HandshakeMode.Trusted, psk, bob.public.fingerprint(crypto))
            }
            responder.await()
        }
    }

    @Test
    fun modeIsBoundIntoTheHint() {
        val init = HandshakeInitiator(crypto, pq, alice, HandshakeMode.Pairing, psk, bob.public.fingerprint(crypto))
        val hello = init.hello()
        val responder = HandshakeResponder(crypto, pq, bob)
        assertNull(responder.onHello(hello, listOf(trusted(alice))))
    }

    @Test
    fun replayedAndReorderedFramesAreRejected() {
        val k1 = crypto.randomBytes(32)
        val k2 = crypto.randomBytes(32)
        val tx = SessionCipher(crypto, k1, k2)
        val rx = SessionCipher(crypto, k2, k1)
        val f0 = tx.seal("zero".encodeToByteArray())
        val f1 = tx.seal("one".encodeToByteArray())
        assertFailsWith<ProtocolException> { rx.open(f1) }
        assertEquals("zero", rx.open(f0).decodeToString())
        assertFailsWith<ProtocolException> { rx.open(f0) }
        assertEquals("one", rx.open(f1).decodeToString())
    }

    @Test
    fun forgedFrameIsRejected() {
        val k = crypto.randomBytes(32)
        val tx = SessionCipher(crypto, k, k)
        val rx = SessionCipher(crypto, k, k)
        val f = tx.seal("data".encodeToByteArray())
        f[10] = (f[10].toInt() xor 0x40).toByte()
        assertFailsWith<ProtocolException> { rx.open(f) }
    }

    @Test
    fun dualSignatureNeedsBothHalves() {
        val msg = "statement".encodeToByteArray()
        val sig = alice.sign(crypto, pq, msg)
        assertTrue(alice.public.verify(crypto, pq, msg, sig))
        val edBroken = sig.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        val mlBroken = sig.copyOf().also { it[100] = (it[100].toInt() xor 1).toByte() }
        assertTrue(!alice.public.verify(crypto, pq, msg, edBroken))
        assertTrue(!alice.public.verify(crypto, pq, msg, mlBroken))
        assertTrue(!bob.public.verify(crypto, pq, msg, sig))
    }

    @Test
    fun identitySurvivesExportAndImport() {
        val copy = Identity.importSecret(alice.exportSecret())
        val msg = "x".encodeToByteArray()
        assertTrue(alice.public.verify(crypto, pq, msg, copy.sign(crypto, pq, msg)))
        assertEquals(alice.public.beemId(crypto), copy.public.beemId(crypto))
    }

    @Test
    fun beemIdHasTheDocumentedShape() {
        val id = alice.public.beemId(crypto)
        assertTrue(Regex("BEEM-[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}").matches(id), id)
    }

    @Test
    fun pairingRunsEndToEndAndBothSidesDeriveTheSamePsk() = runTest {
        val (a, b) = pipe()
        val invitePsk = crypto.randomBytes(PSK_LEN)
        val onionA = crypto.randomBytes(ONION_KEY_LEN)
        val onionB = crypto.randomBytes(ONION_KEY_LEN)
        coroutineScope {
            val shower = async {
                val ch = SecureChannel.respond(b, crypto, pq, bob) {
                    listOf(PskCandidate("invite", HandshakeMode.Pairing, invitePsk, null))
                }!!
                var sasSeen = ""
                val result = PairingSession(crypto).run(ch, PairKind.OwnDevice, DeviceInfo("Mac", "macos", onionB), 0) { sas, _, _ ->
                    sasSeen = sas; true
                }
                result to sasSeen
            }
            val ch = SecureChannel.initiate(a, crypto, pq, alice, HandshakeMode.Pairing, invitePsk, bob.public.fingerprint(crypto))
            var mySas = ""
            val mine = PairingSession(crypto).run(ch, PairKind.OwnDevice, DeviceInfo("Phone", "android", onionA), 0) { sas, label, _ ->
                assertEquals("Mac", label)
                mySas = sas; true
            }
            val (theirs, theirSas) = shower.await()
            assertEquals(mySas, theirSas)
            val p1 = (mine as PairingResult.Paired).peer
            val p2 = (theirs as PairingResult.Paired).peer
            assertContentEquals(p1.psk, p2.psk)
            assertContentEquals(onionB, p1.onionKey)
            assertContentEquals(onionA, p2.onionKey)
            assertTrue(p1.identity.sameAs(crypto, bob.public))
        }
    }

    @Test
    fun pairingDeclinedOnOneSideIsDeclinedOnBoth() = runTest {
        val (a, b) = pipe()
        val invitePsk = crypto.randomBytes(PSK_LEN)
        val onion = crypto.randomBytes(ONION_KEY_LEN)
        coroutineScope {
            val shower = async {
                val ch = SecureChannel.respond(b, crypto, pq, bob) {
                    listOf(PskCandidate("invite", HandshakeMode.Pairing, invitePsk, null))
                }!!
                PairingSession(crypto).run(ch, PairKind.Contact, DeviceInfo("B", "linux", onion), 0) { _, _, _ -> false }
            }
            val ch = SecureChannel.initiate(a, crypto, pq, alice, HandshakeMode.Pairing, invitePsk, bob.public.fingerprint(crypto))
            val mine = PairingSession(crypto).run(ch, PairKind.Contact, DeviceInfo("A", "linux", onion), 0) { _, _, _ -> true }
            assertEquals(PairingResult.PeerDeclined, mine)
            assertEquals(PairingResult.Declined, shower.await())
        }
    }

    @Test
    fun invitesRoundTripAndRejectGarbage() {
        val inv = PairingInvite(PairKind.OwnDevice, crypto.randomBytes(32), crypto.randomBytes(32), crypto.randomBytes(32), 1_900_000_000)
        val code = inv.encode()
        assertTrue(code.all { it in "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567:1" }, "must fit QR alphanumeric mode: $code")
        val back = assertNotNull(PairingInvite.decode(code.lowercase()))
        assertContentEquals(inv.psk, back.psk)
        assertEquals(inv.expiresAtEpochSec, back.expiresAtEpochSec)
        assertNull(PairingInvite.decode(code.dropLast(3)))
        assertNull(PairingInvite.decode("BEEMIO:B1:" + code.substringAfter("P1:")))
        assertNull(PairingInvite.decode("hello"))

        val link = BeamLink(crypto.randomBytes(32), crypto.randomBytes(32), crypto.randomBytes(32), crypto.randomBytes(32), 5)
        assertContentEquals(link.clientAuthKey, BeamLink.decode(link.encode())!!.clientAuthKey)
    }

    @Test
    fun onionAddressesRoundTripWithChecksum() {
        val key = crypto.randomBytes(32)
        val addr = OnionAddress.fromPublicKey(crypto, key)
        assertEquals(62, addr.length)
        assertContentEquals(key, OnionAddress.toPublicKey(crypto, addr))
        val broken = addr.replaceRange(10, 11, if (addr[10] == 'a') "b" else "a")
        assertNull(OnionAddress.toPublicKey(crypto, broken))
    }

    @Test
    fun knownOnionVector() {
        val addr = "2gzyxa5ihm7nsggfxnu52rck2vv4rvmdlkiu3zzui5du4xyclen53wid.onion"
        val key = assertNotNull(OnionAddress.toPublicKey(crypto, addr))
        assertEquals(addr, OnionAddress.fromPublicKey(crypto, key))
    }
}
