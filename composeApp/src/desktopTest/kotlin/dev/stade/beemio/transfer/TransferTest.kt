package dev.stade.beemio.transfer

import dev.stade.beemio.alice
import dev.stade.beemio.bob
import dev.stade.beemio.core.HandshakeMode
import dev.stade.beemio.core.ProtocolException
import dev.stade.beemio.core.PskCandidate
import dev.stade.beemio.core.SecureChannel
import dev.stade.beemio.crypto
import dev.stade.beemio.pipe
import dev.stade.beemio.pq
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MemoryFile(override val path: String, val data: ByteArray) : OutgoingFile {
    override val size: Long get() = data.size.toLong()
    override suspend fun open(): FileStream = object : FileStream {
        var pos = 0
        override suspend fun read(buffer: ByteArray): Int {
            if (pos >= data.size) return -1
            val n = minOf(buffer.size, data.size - pos)
            data.copyInto(buffer, 0, pos, pos + n)
            pos += n
            return n
        }
        override fun close() {}
    }
}

class MemoryStore : IncomingStore {
    val committed = mutableMapOf<String, ByteArray>()
    var discarded = 0
    override fun hasSpaceFor(bytes: Long) = true
    override suspend fun begin(transferId: ByteArray, entry: IncomingEntry): IncomingFile = object : IncomingFile {
        val buf = java.io.ByteArrayOutputStream()
        override suspend fun write(data: ByteArray) = buf.write(data)
        override suspend fun commit(): String = entry.displayPath.also { committed[it] = buf.toByteArray() }
        override suspend fun discard() { discarded++ }
    }
}

class TransferTest {

    private val psk = crypto.randomBytes(32)

    private suspend fun channels(): Pair<SecureChannel, SecureChannel> = coroutineScope {
        val (a, b) = pipe()
        val r = async {
            SecureChannel.respond(b, crypto, pq, bob) {
                listOf(PskCandidate("alice", HandshakeMode.Trusted, psk, alice.public))
            }!!
        }
        val i = SecureChannel.initiate(a, crypto, pq, alice, HandshakeMode.Trusted, psk, bob.public.fingerprint(crypto))
        i to r.await()
    }

    private suspend fun hashes(files: List<OutgoingFile>) = files.map { hashFile(crypto, it) }

    @Test
    fun filesArriveIntactAndInOrder() = runBlocking<Unit> {
        val (tx, rx) = channels()
        val files = listOf(
            MemoryFile("photos/beach.jpg", crypto.randomBytes(CHUNK_SIZE * 3 + 17)),
            MemoryFile("empty.txt", ByteArray(0)),
            MemoryFile("notes.md", "hello".encodeToByteArray())
        )
        val store = MemoryStore()
        coroutineScope {
            val receiver = async {
                TransferReceiver(crypto).receive(rx, store, { offer ->
                    assertEquals(3, offer.entries.size)
                    assertTrue(offer.sender.sameAs(crypto, alice.public))
                    OfferDecision.Accept(offer.entries.map { it.index }.toSet())
                })
            }
            val sent = TransferSender(crypto).send(tx, files, hashes(files))
            assertEquals(SendOutcome.Completed(setOf(0, 1, 2), emptySet()), sent)
            val got = assertIs<ReceiveOutcome.Completed>(receiver.await())
            assertEquals(3, got.saved.size)
        }
        assertContentEquals(files[0].data, store.committed["photos/beach.jpg"])
        assertContentEquals(ByteArray(0), store.committed["empty.txt"])
        assertContentEquals("hello".encodeToByteArray(), store.committed["notes.md"])
    }

    @Test
    fun receiverCanAcceptASubset() = runBlocking<Unit> {
        val (tx, rx) = channels()
        val files = listOf(MemoryFile("a", byteArrayOf(1)), MemoryFile("b", byteArrayOf(2)))
        val store = MemoryStore()
        coroutineScope {
            val receiver = async { TransferReceiver(crypto).receive(rx, store, { OfferDecision.Accept(setOf(1)) }) }
            assertEquals(SendOutcome.Completed(setOf(1), emptySet()), TransferSender(crypto).send(tx, files, hashes(files)))
            receiver.await()
        }
        assertEquals(setOf("b"), store.committed.keys)
    }

    @Test
    fun declineReachesTheSender() = runBlocking<Unit> {
        val (tx, rx) = channels()
        val files = listOf(MemoryFile("a", byteArrayOf(1)))
        coroutineScope {
            val receiver = async { TransferReceiver(crypto).receive(rx, MemoryStore(), { OfferDecision.Decline() }) }
            assertEquals(SendOutcome.Declined(DeclineReason.User), TransferSender(crypto).send(tx, files, hashes(files)))
            assertEquals(ReceiveOutcome.Declined, receiver.await())
        }
    }

    @Test
    fun hashMismatchDiscardsTheFile() = runBlocking<Unit> {
        val (tx, rx) = channels()
        val files = listOf(MemoryFile("a.bin", crypto.randomBytes(1000)))
        val store = MemoryStore()
        coroutineScope {
            val receiver = async { TransferReceiver(crypto).receive(rx, store, { OfferDecision.Accept(setOf(0)) }) }
            val lie = listOf(crypto.randomBytes(32))
            assertEquals(SendOutcome.Completed(emptySet(), setOf(0)), TransferSender(crypto).send(tx, files, lie))
            receiver.await()
        }
        assertTrue(store.committed.isEmpty())
        assertEquals(1, store.discarded)
    }

    @Test
    fun senderCannotExceedTheDeclaredSize() = runBlocking<Unit> {
        val (tx, rx) = channels()
        val store = MemoryStore()
        coroutineScope {
            val receiver = async {
                runCatching { TransferReceiver(crypto).receive(rx, store, { OfferDecision.Accept(setOf(0)) }) }
            }
            tx.send(TransferCodec.encode(TransferMessage.OfferMsg(Offer(ByteArray(16), listOf(ManifestEntry("x", 4, ByteArray(32))), ""))))
            tx.receive()
            tx.send(TransferCodec.encode(TransferMessage.Chunk(0, 0, ByteArray(10))))
            val failure = receiver.await().exceptionOrNull()
            assertIs<ProtocolException>(failure)
        }
        assertTrue(store.committed.isEmpty())
    }

    @Test
    fun senderCannotSkipAhead() = runBlocking<Unit> {
        val (tx, rx) = channels()
        coroutineScope {
            val receiver = async {
                runCatching { TransferReceiver(crypto).receive(rx, MemoryStore(), { OfferDecision.Accept(setOf(0)) }) }
            }
            tx.send(TransferCodec.encode(TransferMessage.OfferMsg(Offer(ByteArray(16), listOf(ManifestEntry("x", 100, ByteArray(32))), ""))))
            tx.receive()
            tx.send(TransferCodec.encode(TransferMessage.Chunk(0, 50, ByteArray(10))))
            assertIs<ProtocolException>(receiver.await().exceptionOrNull())
        }
    }

    @Test
    fun senderCannotSendFilesTheReceiverSkipped() = runBlocking<Unit> {
        val (tx, rx) = channels()
        coroutineScope {
            val receiver = async {
                runCatching { TransferReceiver(crypto).receive(rx, MemoryStore(), { OfferDecision.Accept(setOf(1)) }) }
            }
            val entries = listOf(ManifestEntry("a", 1, ByteArray(32)), ManifestEntry("b", 1, ByteArray(32)))
            tx.send(TransferCodec.encode(TransferMessage.OfferMsg(Offer(ByteArray(16), entries, ""))))
            tx.receive()
            tx.send(TransferCodec.encode(TransferMessage.Chunk(0, 0, ByteArray(1))))
            assertIs<ProtocolException>(receiver.await().exceptionOrNull())
        }
    }

    @Test
    fun malformedOffersAreRejected() {
        assertFailsWith<ProtocolException> { TransferCodec.decode(byteArrayOf(0x01)) }
        val zeroFiles = byteArrayOf(0x01) + ByteArray(16) + byteArrayOf(0, 0, 0, 0)
        assertFailsWith<ProtocolException> { TransferCodec.decode(zeroFiles) }
        assertFailsWith<ProtocolException> { TransferCodec.decode(byteArrayOf(0x7F)) }
        val trailing = TransferCodec.encode(TransferMessage.FileEnd(1)) + byteArrayOf(0)
        assertFailsWith<ProtocolException> { TransferCodec.decode(trailing) }
    }
}
