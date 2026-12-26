package dev.stade.beemio.transfer

import dev.stade.beemio.alice
import dev.stade.beemio.bob
import dev.stade.beemio.core.HandshakeMode
import dev.stade.beemio.core.PskCandidate
import dev.stade.beemio.core.SecureChannel
import dev.stade.beemio.crypto
import dev.stade.beemio.pipe
import dev.stade.beemio.pq
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class StoreFailureTest {

    private val psk = crypto.randomBytes(32)
    private val files = listOf(MemoryFile("film.mkv", crypto.randomBytes(CHUNK_SIZE * 3)))

    private class FullDisk(private val failOnWrite: Boolean) : IncomingStore {
        override fun hasSpaceFor(bytes: Long) = true
        override suspend fun begin(transferId: ByteArray, entry: IncomingEntry) = object : IncomingFile {
            override suspend fun write(data: ByteArray) { if (failOnWrite) throw IOException("No space left on device") }
            override suspend fun commit(): String = throw IOException("No space left on device")
            override suspend fun discard() {}
        }
    }

    private suspend fun channels(): Pair<SecureChannel, SecureChannel> = coroutineScope {
        val (a, b) = pipe()
        val r = async {
            SecureChannel.respond(b, crypto, pq, bob) { listOf(PskCandidate("alice", HandshakeMode.Trusted, psk, alice.public)) }!!
        }
        SecureChannel.initiate(a, crypto, pq, alice, HandshakeMode.Trusted, psk, bob.public.fingerprint(crypto)) to r.await()
    }

    private fun failsWithoutWaiting(failOnWrite: Boolean) = runBlocking<Unit>(Dispatchers.Default) {
        withTimeout(20_000) {
            val (tx, rx) = channels()
            val cache = ResumeCache { 0 }
            val receiver = async {
                runCatching {
                    TransferReceiver(crypto, cache).receive(rx, FullDisk(failOnWrite), { OfferDecision.Accept(setOf(0)) })
                }.also { rx.close() }
            }
            val sent = TransferSender(crypto).send(tx, files, files.map { hashFile(crypto, it) })
            assertEquals(SendOutcome.Cancelled(CancelReason.Failure), sent)
            assertIs<IncomingStoreException>(assertNotNull(receiver.await().exceptionOrNull()))
            assertEquals(0, cache.size())
        }
    }

    @Test
    fun aFullDiskWhileSavingEndsTheTransferOnBothSides() = failsWithoutWaiting(failOnWrite = false)

    @Test
    fun aFullDiskWhileStagingEndsTheTransferOnBothSides() = failsWithoutWaiting(failOnWrite = true)

    @Test
    fun aSenderWhoReconnectsBeforeTheLossIsNoticedContinues() = runBlocking<Unit>(Dispatchers.Default) {
        withTimeout(30_000) {
            val cache = ResumeCache { 0 }
            val store = MemoryStore()
            val transferId = crypto.randomBytes(TRANSFER_ID_LEN)
            val big = listOf(MemoryFile("film.mkv", crypto.randomBytes(CHUNK_SIZE * 6)))
            val hashes = big.map { hashFile(crypto, it) }
            val (tx, rx) = channels()
            val first = async { runCatching { TransferReceiver(crypto, cache).receive(rx, store, { OfferDecision.Accept(setOf(0)) }) } }
            val halfway = object : OutgoingFile by big[0] {
                override suspend fun open(): FileStream {
                    val source = big[0].open()
                    var reads = 0
                    return object : FileStream {
                        override suspend fun read(buffer: ByteArray): Int {
                            if (reads++ == 3) kotlinx.coroutines.awaitCancellation()
                            return source.read(buffer)
                        }
                        override fun close() = source.close()
                    }
                }
            }
            val stalled = async { TransferSender(crypto).send(tx, listOf(halfway), hashes, transferId = transferId) }
            delay(500)
            stalled.cancel()

            val (tx2, rx2) = channels()
            var resumed = false
            val second = async {
                TransferReceiver(crypto, cache).receive(rx2, store, { resumed = it.resumed; OfferDecision.Accept(setOf(0)) })
            }
            assertIs<SendOutcome.Completed>(TransferSender(crypto).send(tx2, big, hashes, transferId = transferId))
            assertIs<ReceiveOutcome.Completed>(second.await())
            assertEquals(true, resumed)
            assertIs<TransferParkedException>(first.await().exceptionOrNull())
        }
    }
}
