package dev.stade.beemio.transfer

import dev.stade.beemio.PipeEnd
import dev.stade.beemio.alice
import dev.stade.beemio.bob
import dev.stade.beemio.core.HandshakeMode
import dev.stade.beemio.core.Identity
import dev.stade.beemio.core.ProtocolException
import dev.stade.beemio.core.PskCandidate
import dev.stade.beemio.core.SecureChannel
import dev.stade.beemio.crypto
import dev.stade.beemio.mallory
import dev.stade.beemio.pipe
import dev.stade.beemio.pq
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ResumeTest {

    private val psk = crypto.randomBytes(32)

    private class Link(val tx: SecureChannel, val rx: SecureChannel, val rxPipe: PipeEnd)

    private suspend fun link(sender: Identity = alice): Link = coroutineScope {
        val (a, b) = pipe()
        val r = async {
            SecureChannel.respond(b, crypto, pq, bob) {
                listOf(PskCandidate("peer", HandshakeMode.Trusted, psk, sender.public))
            }!!
        }
        val i = SecureChannel.initiate(a, crypto, pq, sender, HandshakeMode.Trusted, psk, bob.public.fingerprint(crypto))
        Link(i, r.await(), b)
    }

    private val files = listOf(
        MemoryFile("first.bin", crypto.randomBytes(CHUNK_SIZE * 2 + 5)),
        MemoryFile("video.mp4", crypto.randomBytes(CHUNK_SIZE * 10 + 123)),
        MemoryFile("last.txt", "end".encodeToByteArray())
    )

    private suspend fun cutSession(cache: ResumeCache, store: MemoryStore, transferId: ByteArray, cutAfter: Long, sender: Identity = alice): SendOutcome =
        coroutineScope {
            val l = link(sender)
            val hashes = files.map { hashFile(crypto, it) }
            val receiver = async {
                runCatching {
                    TransferReceiver(crypto, cache).receive(l.rx, store, { OfferDecision.Accept(setOf(0, 1, 2)) }) { p ->
                        if (p.bytesDone >= cutAfter) l.rxPipe.cut()
                    }
                }
            }
            val sent = TransferSender(crypto).send(l.tx, files, hashes, transferId = transferId)
            assertIs<TransferParkedException>(receiver.await().exceptionOrNull())
            sent
        }

    @Test
    fun aDroppedTransferContinuesFromWhereItStopped() = runBlocking<Unit> {
        val cache = ResumeCache { System.currentTimeMillis() }
        val store = MemoryStore()
        val transferId = crypto.randomBytes(TRANSFER_ID_LEN)
        val cut = files[0].size + CHUNK_SIZE * 4L
        val first = assertIs<SendOutcome.Interrupted>(cutSession(cache, store, transferId, cut))
        assertEquals(1, cache.size())
        assertEquals(setOf("first.bin"), store.committed.keys)

        val l = link()
        var resumedOffer: IncomingOffer? = null
        var firstProgress = -1L
        coroutineScope {
            val receiver = async {
                TransferReceiver(crypto, cache).receive(l.rx, store, { offer ->
                    resumedOffer = offer
                    OfferDecision.Accept(emptySet())
                }) { p -> if (firstProgress < 0) firstProgress = p.bytesDone }
            }
            val sent = TransferSender(crypto).send(l.tx, files, files.map { hashFile(crypto, it) }, transferId = transferId)
            assertEquals(SendOutcome.Completed(setOf(0, 1, 2), emptySet()), sent)
            assertIs<ReceiveOutcome.Completed>(receiver.await())
        }
        assertTrue(resumedOffer!!.resumed)
        assertTrue(firstProgress > cut, "resumed at $firstProgress, cut at $cut")
        assertTrue(first.delivered.contains(0) || first.delivered.isEmpty())
        files.forEach { assertContentEquals(it.data, store.committed[it.path]) }
        assertEquals(0, cache.size())
    }

    @Test
    fun anotherSenderCannotPickUpAParkedTransfer() = runBlocking<Unit> {
        val cache = ResumeCache { System.currentTimeMillis() }
        val store = MemoryStore()
        val transferId = crypto.randomBytes(TRANSFER_ID_LEN)
        cutSession(cache, store, transferId, CHUNK_SIZE * 5L)

        val l = link(mallory)
        var offerSeen: IncomingOffer? = null
        coroutineScope {
            val receiver = async {
                TransferReceiver(crypto, cache).receive(l.rx, store, { offerSeen = it; OfferDecision.Decline() })
            }
            assertEquals(SendOutcome.Declined(DeclineReason.User),
                TransferSender(crypto).send(l.tx, files, files.map { hashFile(crypto, it) }, transferId = transferId))
            receiver.await()
        }
        assertFalse(offerSeen!!.resumed)
        assertEquals(1, cache.size())
    }

    @Test
    fun aChangedManifestStartsOver() = runBlocking<Unit> {
        val cache = ResumeCache { System.currentTimeMillis() }
        val store = MemoryStore()
        val transferId = crypto.randomBytes(TRANSFER_ID_LEN)
        cutSession(cache, store, transferId, CHUNK_SIZE * 5L)
        val l = link()
        var offerSeen: IncomingOffer? = null
        val other = listOf(MemoryFile("other.bin", crypto.randomBytes(100)))
        coroutineScope {
            val receiver = async { TransferReceiver(crypto, cache).receive(l.rx, store, { offerSeen = it; OfferDecision.Accept(setOf(0)) }) }
            TransferSender(crypto).send(l.tx, other, other.map { hashFile(crypto, it) }, transferId = transferId)
            receiver.await()
        }
        assertFalse(offerSeen!!.resumed)
    }

    @Test
    fun parkedTransfersExpire() = runBlocking<Unit> {
        var clock = 0L
        val cache = ResumeCache { clock }
        val store = MemoryStore()
        cutSession(cache, store, crypto.randomBytes(TRANSFER_ID_LEN), CHUNK_SIZE * 5L)
        assertEquals(1, cache.size())
        clock += 31 * 60_000L
        cache.sweep()
        assertEquals(0, cache.size())
        assertTrue(store.discarded >= 1)
    }

    @Test
    fun aProtocolViolationIsNeverParked() = runBlocking<Unit> {
        val cache = ResumeCache { System.currentTimeMillis() }
        val l = link()
        coroutineScope {
            val receiver = async {
                runCatching { TransferReceiver(crypto, cache).receive(l.rx, MemoryStore(), { OfferDecision.Accept(setOf(0)) }) }
            }
            l.tx.send(TransferCodec.encode(TransferMessage.OfferMsg(Offer(ByteArray(16), listOf(ManifestEntry("x", 100, ByteArray(32))), ""))))
            l.tx.receive()
            l.tx.send(TransferCodec.encode(TransferMessage.Chunk(0, 50, ByteArray(10))))
            assertIs<ProtocolException>(receiver.await().exceptionOrNull())
        }
        assertEquals(0, cache.size())
    }

    @Test
    fun resumeOffsetsAreOnlyValidOnFilesBeingSent() {
        val ok = TransferCodec.encode(TransferMessage.Accept(listOf(EntryDecision(EntryState.Send, 77), EntryDecision(EntryState.Delivered))))
        val decoded = assertIs<TransferMessage.Accept>(TransferCodec.decode(ok))
        assertEquals(77, decoded.decisions[0].offset)
        assertEquals(EntryState.Delivered, decoded.decisions[1].state)
        val bad = TransferCodec.encode(TransferMessage.Accept(listOf(EntryDecision(EntryState.Skip, 5))))
        assertFailsWith<ProtocolException> { TransferCodec.decode(bad) }
        val unknown = byteArrayOf(0x02, 0, 0, 0, 1, 9) + ByteArray(8)
        assertFailsWith<ProtocolException> { TransferCodec.decode(unknown) }
    }
}
