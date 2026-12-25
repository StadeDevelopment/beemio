package dev.stade.beemio.transfer

import dev.stade.beemio.alice
import dev.stade.beemio.bob
import dev.stade.beemio.core.HandshakeMode
import dev.stade.beemio.core.PskCandidate
import dev.stade.beemio.core.SecureChannel
import dev.stade.beemio.crypto
import dev.stade.beemio.pipe
import dev.stade.beemio.pq
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

private class EndlessFile(override val path: String) : OutgoingFile {
    override val size: Long get() = 1L shl 40
    override suspend fun open(): FileStream = object : FileStream {
        override suspend fun read(buffer: ByteArray): Int {
            kotlinx.coroutines.delay(1)
            return buffer.size
        }
        override fun close() {}
    }
}

class CancelTest {

    private val psk = crypto.randomBytes(32)
    private val files = listOf(EndlessFile("film.mkv"))
    private val hashes = listOf(ByteArray(32))
    private val acceptAll: suspend (IncomingOffer) -> OfferDecision = { offer -> OfferDecision.Accept(offer.entries.map { it.index }.toSet()) }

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

    @Test
    fun aSenderWhoCancelsTellsTheReceiver() = runBlocking<Unit>(Dispatchers.Default) {
        withTimeout(20_000) {
            val (tx, rx) = channels()
            val store = MemoryStore()
            val moving = CompletableDeferred<Unit>()
            val receiver = async {
                runCatching {
                    TransferReceiver(crypto, ResumeCache { 0 }).receive(rx, store, acceptAll) { moving.complete(Unit) }
                }.also { rx.close() }
            }
            val sender = launch {
                try { TransferSender(crypto).send(tx, files, hashes) } finally { tx.close() }
            }
            moving.await()
            sender.cancel(TransferCancelledByUser())
            assertEquals(ReceiveOutcome.Cancelled(CancelReason.User), receiver.await().getOrThrow())
            assertEquals(1, store.discarded)
            assertTrue(store.committed.isEmpty())
        }
    }

    @Test
    fun aReceiverWhoCancelsTellsTheSender() = runBlocking<Unit>(Dispatchers.Default) {
        withTimeout(20_000) {
            val (tx, rx) = channels()
            val store = MemoryStore()
            val moving = CompletableDeferred<Unit>()
            val receiver = launch {
                try { TransferReceiver(crypto, ResumeCache { 0 }).receive(rx, store, acceptAll) { moving.complete(Unit) } } finally { rx.close() }
            }
            val sender = async { TransferSender(crypto).send(tx, files, hashes).also { tx.close() } }
            moving.await()
            receiver.cancel(TransferCancelledByUser())
            assertEquals(SendOutcome.Cancelled(CancelReason.User), sender.await())
            receiver.join()
            assertEquals(1, store.discarded)
        }
    }

    @Test
    fun aReceiverWhoCancelsBeforeDecidingTellsTheSender() = runBlocking<Unit>(Dispatchers.Default) {
        withTimeout(20_000) {
            val (tx, rx) = channels()
            val asked = CompletableDeferred<Unit>()
            val receiver = launch {
                try {
                    TransferReceiver(crypto).receive(rx, MemoryStore(), { asked.complete(Unit); awaitCancellation() })
                } finally { rx.close() }
            }
            val sender = async { runCatching { TransferSender(crypto).send(tx, files, hashes) }.also { tx.close() } }
            asked.await()
            receiver.cancel(TransferCancelledByUser())
            assertEquals(SendOutcome.Cancelled(CancelReason.User), sender.await().getOrThrow())
        }
    }

    @Test
    fun aSenderWhoCancelsWhileWaitingTellsTheReceiver() = runBlocking<Unit>(Dispatchers.Default) {
        withTimeout(20_000) {
            val (tx, rx) = channels()
            val asked = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<OfferDecision>()
            val receiver = async {
                runCatching {
                    TransferReceiver(crypto).receive(rx, MemoryStore(), { asked.complete(Unit); answer.await() })
                }.also { rx.close() }
            }
            val sender = launch {
                try { TransferSender(crypto).send(tx, files, hashes) } finally { tx.close() }
            }
            asked.await()
            sender.cancel(TransferCancelledByUser())
            answer.complete(OfferDecision.Accept(setOf(0)))
            assertEquals(ReceiveOutcome.Cancelled(CancelReason.User), receiver.await().getOrThrow())
        }
    }

    @Test
    fun aShutdownStaysResumableAndSendsNoCancel() = runBlocking<Unit>(Dispatchers.Default) {
        withTimeout(20_000) {
            val (tx, rx) = channels()
            val moving = CompletableDeferred<Unit>()
            val receiver = async {
                runCatching {
                    TransferReceiver(crypto, ResumeCache { 0 }).receive(rx, MemoryStore(), acceptAll) { moving.complete(Unit) }
                }.also { rx.close() }
            }
            val sender = launch {
                try { TransferSender(crypto).send(tx, files, hashes) } finally { tx.close() }
            }
            moving.await()
            sender.cancel(CancellationException("shutdown"))
            assertIs<TransferParkedException>(receiver.await().exceptionOrNull())
        }
    }
}
