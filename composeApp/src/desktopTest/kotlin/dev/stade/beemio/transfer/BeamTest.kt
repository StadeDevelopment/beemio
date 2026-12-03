package dev.stade.beemio.transfer

import dev.stade.beemio.alice
import dev.stade.beemio.bob
import dev.stade.beemio.core.BeamLink
import dev.stade.beemio.core.HandshakeMode
import dev.stade.beemio.core.Identity
import dev.stade.beemio.core.ProtocolException
import dev.stade.beemio.core.PskCandidate
import dev.stade.beemio.core.SecureChannel
import dev.stade.beemio.crypto
import dev.stade.beemio.pipe
import dev.stade.beemio.pq
import dev.stade.beemio.service.clampX25519
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BeamTest {

    private val psk = crypto.randomBytes(32)

    @Test
    fun beamUsesThrowawayIdentitiesOnBothSides() = runBlocking<Unit> {
        val senderBeam = Identity.generate(crypto, pq)
        val receiverBeam = Identity.generate(crypto, pq)
        val (a, b) = pipe()
        coroutineScope {
            val responder = async {
                SecureChannel.respond(b, crypto, pq, alice) {
                    listOf(PskCandidate("beam", HandshakeMode.Beam, psk, null, senderBeam))
                }!!
            }
            val ch = SecureChannel.initiate(a, crypto, pq, receiverBeam, HandshakeMode.Beam, psk, senderBeam.public.fingerprint(crypto))
            val r = responder.await()
            assertTrue(ch.peer.sameAs(crypto, senderBeam.public))
            assertFalse(ch.peer.sameAs(crypto, alice.public))
            assertTrue(r.peer.sameAs(crypto, receiverBeam.public))
            assertEquals(HandshakeMode.Beam, r.mode)
        }
    }

    @Test
    fun theLinkPinsTheBeamIdentityNotTheDeviceIdentity() = runBlocking<Unit> {
        val senderBeam = Identity.generate(crypto, pq)
        val (a, b) = pipe()
        coroutineScope {
            val responder = async {
                runCatching { SecureChannel.respond(b, crypto, pq, alice) { listOf(PskCandidate("beam", HandshakeMode.Beam, psk, null)) } }
            }
            assertFailsWith<ProtocolException> {
                SecureChannel.initiate(a, crypto, pq, bob, HandshakeMode.Beam, psk, senderBeam.public.fingerprint(crypto))
            }
            responder.await()
        }
    }

    @Test
    fun filesFlowFromTheServiceToWhoeverOpenedTheLink() = runBlocking<Unit> {
        val senderBeam = Identity.generate(crypto, pq)
        val receiverBeam = Identity.generate(crypto, pq)
        val files = listOf(MemoryFile("report.pdf", crypto.randomBytes(200_000)))
        val store = MemoryStore()
        val (a, b) = pipe()
        coroutineScope {
            val sender = async {
                val ch = SecureChannel.respond(b, crypto, pq, alice) {
                    listOf(PskCandidate("beam", HandshakeMode.Beam, psk, null, senderBeam))
                }!!
                TransferSender(crypto).send(ch, files, files.map { hashFile(crypto, it) })
            }
            val ch = SecureChannel.initiate(a, crypto, pq, receiverBeam, HandshakeMode.Beam, psk, senderBeam.public.fingerprint(crypto))
            val got = TransferReceiver(crypto).receive(ch, store, { OfferDecision.Accept(setOf(0)) })
            assertIs<ReceiveOutcome.Completed>(got)
            assertEquals(SendOutcome.Completed(setOf(0), emptySet()), sender.await())
        }
        assertContentEquals(files[0].data, store.committed["report.pdf"])
    }

    @Test
    fun beamLinkCarriesAClampedClientAuthKey() {
        val kp = crypto.generateAgreementKeyPair()
        clampX25519(kp.privateKey)
        assertEquals(0, kp.privateKey[0].toInt() and 7)
        assertEquals(64, kp.privateKey[31].toInt() and 0xC0)
        val link = BeamLink(crypto.randomBytes(32), kp.privateKey, psk, crypto.randomBytes(32), 1_900_000_000)
        val back = assertNotNull(BeamLink.decode(link.encode()))
        assertContentEquals(kp.privateKey, back.clientAuthKey)
        assertTrue(link.encode().all { it in "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567:1" })
    }
}
