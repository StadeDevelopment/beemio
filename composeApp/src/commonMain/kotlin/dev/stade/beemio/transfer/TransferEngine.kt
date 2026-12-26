package dev.stade.beemio.transfer

import dev.stade.beemio.core.MAX_PLAINTEXT_FRAME
import dev.stade.beemio.core.ProtocolException
import dev.stade.beemio.core.PublicIdentity
import dev.stade.beemio.core.SecureChannel
import dev.stade.beemio.core.protocol
import dev.stade.beemio.crypto.CryptoApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val DECISION_TIMEOUT_MS = 5 * 60_000L
private const val RESULT_TIMEOUT_MS = 120_000L
private const val FAREWELL_TIMEOUT_MS = 15_000L
const val IDLE_TIMEOUT_MS = 90_000L

private class Received(val bytes: ByteArray?)

private suspend fun <T> storing(step: suspend () -> T): T = try {
    step()
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    throw IncomingStoreException(e)
}

private class Answer(val decision: OfferDecision?)

private class Inbox(private val scope: CoroutineScope, private val channel: SecureChannel) {
    private var ahead: Deferred<Result<ByteArray?>>? = null

    fun lookAhead(): Deferred<Result<ByteArray?>> =
        ahead ?: scope.async { runCatching { channel.receive() } }.also { ahead = it }

    suspend fun next(): ByteArray? {
        val waiting = ahead ?: return channel.receive()
        return waiting.await().also { ahead = null }.getOrThrow()
    }

    fun close() {
        ahead?.cancel()
    }
}

private fun ByteArray.hex(): String = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

interface OutgoingFile {
    val path: String
    val size: Long
    suspend fun open(): FileStream
}

interface FileStream {
    suspend fun read(buffer: ByteArray): Int
    fun close()
}

class IncomingEntry(
    val index: Int,
    val segments: List<String>,
    val size: Long,
    val hash: ByteArray,
    val risky: Boolean
) {
    val displayPath: String get() = segments.joinToString("/")
}

class IncomingOffer(
    val transferId: ByteArray,
    val sender: PublicIdentity,
    val entries: List<IncomingEntry>,
    val note: String,
    val resumed: Boolean = false
) {
    val totalBytes: Long get() = entries.sumOf { it.size }
}

sealed interface OfferDecision {
    class Accept(val indices: Set<Int>) : OfferDecision
    class Decline(val reason: DeclineReason = DeclineReason.User) : OfferDecision
}

interface IncomingStore {
    fun hasSpaceFor(bytes: Long): Boolean
    suspend fun begin(transferId: ByteArray, entry: IncomingEntry): IncomingFile
}

interface IncomingFile {
    suspend fun write(data: ByteArray)
    suspend fun commit(): String
    suspend fun discard()
}

data class TransferProgress(val bytesDone: Long, val totalBytes: Long, val fileIndex: Int)

sealed interface SendOutcome {
    data class Completed(val delivered: Set<Int>, val failed: Set<Int>) : SendOutcome
    data class Declined(val reason: DeclineReason) : SendOutcome
    data class Cancelled(val reason: CancelReason) : SendOutcome
    data class Interrupted(val delivered: Set<Int>, val failed: Set<Int>) : SendOutcome
}

class ConnectionLostException(message: String) : Exception(message)

class IncomingStoreException(cause: Throwable) : Exception(cause.message, cause)

class TransferParkedException(message: String, val key: String) : Exception(message)

class TransferCancelledByUser : CancellationException("cancelled by the user") {
    @kotlin.concurrent.Volatile
    var announced = false
        internal set
}

fun Throwable.userCancel(): TransferCancelledByUser? =
    generateSequence(this) { it.cause }.filterIsInstance<TransferCancelledByUser>().lastOrNull()

private suspend fun SecureChannel.sendCancelAndAwaitClose(reason: CancelReason = CancelReason.User): Boolean {
    send(TransferCodec.encode(TransferMessage.Cancel(reason)))
    return withTimeoutOrNull(FAREWELL_TIMEOUT_MS) {
        while (receive() != null) Unit
        true
    } ?: false
}

private suspend fun <T> announcingUserCancel(channel: SecureChannel, exchange: suspend () -> T): T = try {
    exchange()
} catch (e: CancellationException) {
    e.userCancel()?.let { cancel ->
        withContext(NonCancellable) {
            cancel.announced = runCatching { channel.sendCancelAndAwaitClose() }.getOrDefault(false)
        }
    }
    throw e
}

sealed interface ReceiveOutcome {
    data class Completed(val saved: Map<Int, String>, val failed: Set<Int>) : ReceiveOutcome
    data object Declined : ReceiveOutcome
    data class Cancelled(val reason: CancelReason) : ReceiveOutcome
}

suspend fun hashFile(crypto: CryptoApi, file: OutgoingFile): ByteArray {
    val h = crypto.newHash()
    val stream = file.open()
    try {
        val buf = ByteArray(CHUNK_SIZE)
        var total = 0L
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            h.update(buf, 0, n)
            total += n
        }
        check(total == file.size) { "file changed while reading" }
    } finally {
        stream.close()
    }
    return h.digest()
}

class TransferSender(private val crypto: CryptoApi) {

    fun offerBytes(files: List<OutgoingFile>, hashes: List<ByteArray>, note: String, transferId: ByteArray): ByteArray =
        TransferCodec.encode(
            TransferMessage.OfferMsg(
                Offer(
                    transferId = transferId,
                    entries = files.mapIndexed { i, f -> ManifestEntry(f.path, f.size, hashes[i]) },
                    note = note.take(500)
                )
            )
        )

    suspend fun withdraw(channel: SecureChannel, offer: ByteArray) {
        channel.send(offer)
        channel.sendCancelAndAwaitClose()
    }

    suspend fun send(
        channel: SecureChannel,
        files: List<OutgoingFile>,
        hashes: List<ByteArray>,
        note: String = "",
        transferId: ByteArray = crypto.randomBytes(TRANSFER_ID_LEN),
        onProgress: (TransferProgress) -> Unit = {}
    ): SendOutcome {
        require(files.isNotEmpty() && files.size <= MAX_FILES) { "file count" }
        require(files.size == hashes.size) { "hash count" }
        require(transferId.size == TRANSFER_ID_LEN) { "transfer id length" }
        val offer = offerBytes(files, hashes, note, transferId)
        require(offer.size <= MAX_PLAINTEXT_FRAME) { "too many files for one transfer" }
        channel.send(offer)
        return announcingUserCancel(channel) { exchange(channel, files, onProgress) }
    }

    private suspend fun exchange(
        channel: SecureChannel,
        files: List<OutgoingFile>,
        onProgress: (TransferProgress) -> Unit
    ): SendOutcome {
        val answer = withTimeoutOrNull(DECISION_TIMEOUT_MS) { receive(channel) }
            ?: return SendOutcome.Cancelled(CancelReason.Failure)
        val decisions = when (answer) {
            is TransferMessage.Decline -> return SendOutcome.Declined(answer.reason)
            is TransferMessage.Cancel -> return SendOutcome.Cancelled(answer.reason)
            is TransferMessage.Accept -> {
                protocol(answer.decisions.size == files.size) { "decision count mismatch" }
                answer.decisions.forEachIndexed { i, d -> protocol(d.offset <= files[i].size) { "resume offset beyond the file" } }
                answer.decisions
            }
            else -> throw ProtocolException("unexpected reply to offer")
        }
        val toSend = decisions.indices.filter { decisions[it].state == EntryState.Send }.toSet()
        val delivered = decisions.indices.filter { decisions[it].state == EntryState.Delivered }.toMutableSet()
        val failed = decisions.indices.filter { decisions[it].state == EntryState.Failed }.toMutableSet()
        if (toSend.isEmpty() && delivered.isEmpty() && failed.isEmpty()) return SendOutcome.Declined(DeclineReason.User)

        val total = (toSend + delivered).sumOf { files[it].size }
        var done = delivered.sumOf { files[it].size } + toSend.sumOf { decisions[it].offset }
        val reported = mutableSetOf<Int>()
        val cancelled = CompletableDeferred<CancelReason?>()
        val allResults = CompletableDeferred<Unit>()
        var lost = false

        fun snapshot() = SendOutcome.Interrupted(delivered.toSet(), failed.toSet())

        return coroutineScope {
            val reader = launch {
                try {
                    while (reported.size < toSend.size) {
                        when (val m = receive(channel)) {
                            is TransferMessage.FileResult -> {
                                protocol(m.index in toSend && m.index !in reported) { "unexpected file result" }
                                reported += m.index
                                if (m.ok) delivered += m.index else failed += m.index
                            }
                            is TransferMessage.Cancel -> {
                                cancelled.complete(m.reason)
                                return@launch
                            }
                            else -> throw ProtocolException("unexpected message from receiver")
                        }
                    }
                    allResults.complete(Unit)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ProtocolException) {
                    cancelled.complete(CancelReason.Failure)
                } catch (e: Throwable) {
                    lost = true
                    cancelled.complete(CancelReason.Failure)
                }
            }

            try {
                val buf = ByteArray(CHUNK_SIZE)
                for (index in toSend.sorted()) {
                    if (cancelled.isCompleted) break
                    val file = files[index]
                    val stream = file.open()
                    try {
                        var offset = decisions[index].offset
                        var skip = offset
                        while (skip > 0) {
                            val want = minOf(buf.size.toLong(), skip).toInt()
                            val n = stream.read(if (want == buf.size) buf else ByteArray(want))
                            check(n > 0) { "file shrank while sending" }
                            skip -= n
                        }
                        while (offset < file.size && !cancelled.isCompleted) {
                            val n = stream.read(buf)
                            check(n > 0) { "file shrank while sending" }
                            check(offset + n <= file.size) { "file grew while sending" }
                            val chunk = TransferCodec.encode(TransferMessage.Chunk(index, offset, buf.copyOf(n)))
                            withTimeoutOrNull(IDLE_TIMEOUT_MS) { channel.send(chunk); true }
                                ?: throw ConnectionLostException("transfer stalled: the other device stopped reading")
                            offset += n
                            done += n
                            onProgress(TransferProgress(done, total, index))
                        }
                    } finally {
                        stream.close()
                    }
                    if (!cancelled.isCompleted) channel.send(TransferCodec.encode(TransferMessage.FileEnd(index)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                reader.cancel()
                runCatching { channel.send(TransferCodec.encode(TransferMessage.Cancel(CancelReason.Failure))) }
                throw e
            } catch (e: Throwable) {
                reader.cancel()
                return@coroutineScope snapshot()
            }

            val earlyCancel = if (cancelled.isCompleted) cancelled.await() else null
            if (earlyCancel != null) {
                reader.cancel()
                return@coroutineScope if (lost) snapshot() else SendOutcome.Cancelled(earlyCancel)
            }
            val sentDone = runCatching { channel.send(TransferCodec.encode(TransferMessage.Done)) }.isSuccess
            val finished = if (!sentDone) CancelReason.Failure else withTimeoutOrNull(RESULT_TIMEOUT_MS) {
                select<CancelReason?> {
                    allResults.onAwait { null }
                    cancelled.onAwait { it }
                }
            }
            reader.cancel()
            when {
                !sentDone || lost -> snapshot()
                finished != null -> SendOutcome.Cancelled(finished)
                reported.size < toSend.size -> snapshot()
                else -> SendOutcome.Completed(delivered.toSet(), failed.toSet())
            }
        }
    }

    private suspend fun receive(channel: SecureChannel): TransferMessage {
        val bytes = channel.receive() ?: throw ConnectionLostException("connection closed")
        return TransferCodec.decode(bytes)
    }
}

class TransferReceiver(private val crypto: CryptoApi, private val resume: ResumeCache? = null) {

    suspend fun receive(
        channel: SecureChannel,
        store: IncomingStore,
        decide: suspend (IncomingOffer) -> OfferDecision,
        firstMessage: ByteArray? = null,
        onProgress: (TransferProgress) -> Unit = {}
    ): ReceiveOutcome {
        val first = firstMessage ?: channel.receive() ?: throw ProtocolException("connection closed")
        val offer = (TransferCodec.decode(first) as? TransferMessage.OfferMsg)?.offer
            ?: throw ProtocolException("expected an offer")
        val key = crypto.newHash().also { it.update(channel.peer.encoded()); it.update(first) }.digest().hex()
        if (resume?.isRefused(key) == true) {
            channel.send(TransferCodec.encode(TransferMessage.Cancel(CancelReason.User)))
            return ReceiveOutcome.Cancelled(CancelReason.User)
        }
        return try {
            if (resume == null) receiveOffer(channel, store, offer, key, decide, onProgress)
            else resume.replacingEarlierConnection(key, channel) { receiveOffer(channel, store, offer, key, decide, onProgress) }
        } catch (e: CancellationException) {
            if (e.userCancel() != null) withContext(NonCancellable) { resume?.refuse(key) }
            throw e
        }
    }

    private suspend fun receiveOffer(
        channel: SecureChannel,
        store: IncomingStore,
        offer: Offer,
        key: String,
        decide: suspend (IncomingOffer) -> OfferDecision,
        onProgress: (TransferProgress) -> Unit
    ): ReceiveOutcome = announcingUserCancel(channel) {
        coroutineScope {
            val inbox = Inbox(this, channel)
            try {
                exchange(channel, inbox, store, offer, key, decide, onProgress)
            } finally {
                inbox.close()
            }
        }
    }

    private suspend fun answerUnlessWithdrawn(inbox: Inbox, decide: suspend () -> OfferDecision): OfferDecision? = coroutineScope {
        val answer = async { decide() }
        val firstToSpeak = select<OfferDecision?> {
            answer.onAwait { it }
            inbox.lookAhead().onAwait { null }
        }
        if (firstToSpeak == null) answer.cancel()
        firstToSpeak
    }

    private suspend fun withdrawnOffer(inbox: Inbox): ReceiveOutcome {
        val bytes = inbox.next() ?: throw ConnectionLostException("the sender left before an answer")
        val message = TransferCodec.decode(bytes) as? TransferMessage.Cancel
            ?: throw ProtocolException("unexpected message before an answer")
        return ReceiveOutcome.Cancelled(message.reason)
    }

    private suspend fun exchange(
        channel: SecureChannel,
        inbox: Inbox,
        store: IncomingStore,
        offer: Offer,
        key: String,
        decide: suspend (IncomingOffer) -> OfferDecision,
        onProgress: (TransferProgress) -> Unit
    ): ReceiveOutcome {
        val parked = resume?.take(key)

        val incoming = IncomingOffer(
            transferId = offer.transferId,
            sender = channel.peer,
            entries = offer.entries.mapIndexed { i, e ->
                val segments = FileNames.sanitizeRelativePath(e.path)
                IncomingEntry(i, segments, e.size, e.hash, FileNames.isRisky(segments.last()))
            },
            note = offer.note.filter { it == '\n' || it.code >= 0x20 }.take(500),
            resumed = parked != null
        )

        val timedOut = OfferDecision.Decline(DeclineReason.TimedOut)
        val answered = withTimeoutOrNull(DECISION_TIMEOUT_MS) {
            Answer(if (parked != null) decide(incoming) else answerUnlessWithdrawn(inbox) { decide(incoming) })
        } ?: Answer(timedOut)
        val decision = answered.decision ?: return withdrawnOffer(inbox)
        if (decision is OfferDecision.Decline) {
            parked?.current?.let { runCatching { it.discard() } }
            channel.send(TransferCodec.encode(TransferMessage.Decline(decision.reason)))
            return ReceiveOutcome.Declined
        }

        val accepted: List<Int>
        val saved = mutableMapOf<Int, String>()
        val failed = mutableSetOf<Int>()
        var cursor: Int
        var current: IncomingFile?
        var written: Long
        var hasher = crypto.newHash()
        var done: Long
        val total: Long

        if (parked != null) {
            accepted = parked.accepted
            saved += parked.saved
            failed += parked.failed
            cursor = parked.cursor
            current = parked.current
            written = parked.written
            hasher = parked.hasher
            done = parked.done
            total = parked.total
            val pending = accepted.drop(cursor).toSet()
            channel.send(TransferCodec.encode(TransferMessage.Accept(incoming.entries.indices.map { i ->
                when {
                    i in saved -> EntryDecision(EntryState.Delivered)
                    i in failed -> EntryDecision(EntryState.Failed)
                    i == accepted[cursor] -> EntryDecision(EntryState.Send, written)
                    i in pending -> EntryDecision.send
                    else -> EntryDecision.skip
                }
            })))
        } else {
            accepted = (decision as OfferDecision.Accept).indices.filter { it in incoming.entries.indices }.sorted()
            if (accepted.isEmpty()) {
                channel.send(TransferCodec.encode(TransferMessage.Decline(DeclineReason.User)))
                return ReceiveOutcome.Declined
            }
            total = accepted.sumOf { incoming.entries[it].size }
            if (!store.hasSpaceFor(total)) {
                channel.send(TransferCodec.encode(TransferMessage.Decline(DeclineReason.TooLarge)))
                return ReceiveOutcome.Declined
            }
            channel.send(TransferCodec.encode(TransferMessage.Accept(incoming.entries.indices.map {
                if (it in accepted) EntryDecision.send else EntryDecision.skip
            })))
            cursor = 0
            current = null
            written = 0L
            done = 0L
        }

        suspend fun openCurrent(): IncomingFile =
            current ?: storing { store.begin(incoming.transferId, incoming.entries[accepted[cursor]]) }.also { current = it }

        try {
            while (true) {
                val bytes = (withTimeoutOrNull(IDLE_TIMEOUT_MS) { Received(inbox.next()) }
                    ?: throw ConnectionLostException("transfer stalled: nothing arrived for ${IDLE_TIMEOUT_MS / 1000}s"))
                    .bytes ?: throw ConnectionLostException("connection closed mid-transfer")
                when (val m = TransferCodec.decode(bytes)) {
                    is TransferMessage.Chunk -> {
                        protocol(cursor < accepted.size && m.index == accepted[cursor]) { "chunk for unexpected file" }
                        val entry = incoming.entries[m.index]
                        protocol(m.offset == written) { "chunk offset mismatch" }
                        protocol(written + m.data.size <= entry.size) { "file exceeds declared size" }
                        val file = openCurrent()
                        hasher.update(m.data)
                        storing { file.write(m.data) }
                        written += m.data.size
                        done += m.data.size
                        onProgress(TransferProgress(done, total, m.index))
                    }
                    is TransferMessage.FileEnd -> {
                        protocol(cursor < accepted.size && m.index == accepted[cursor]) { "end for unexpected file" }
                        val entry = incoming.entries[m.index]
                        protocol(written == entry.size) { "file shorter than declared" }
                        val file = openCurrent()
                        val ok = crypto.constantTimeEquals(hasher.digest(), entry.hash)
                        if (ok) saved[m.index] = storing { file.commit() } else { file.discard(); failed += m.index }
                        current = null
                        cursor++
                        written = 0L
                        hasher = crypto.newHash()
                        channel.send(TransferCodec.encode(TransferMessage.FileResult(m.index, ok)))
                    }
                    is TransferMessage.Cancel -> {
                        current?.discard()
                        current = null
                        return ReceiveOutcome.Cancelled(m.reason)
                    }
                    TransferMessage.Done -> {
                        protocol(cursor == accepted.size) { "transfer ended early" }
                        return ReceiveOutcome.Completed(saved.toMap(), failed.toSet())
                    }
                    else -> throw ProtocolException("unexpected message from sender")
                }
            }
        } catch (e: Throwable) {
            val cache = resume
            if (cache != null && cursor < accepted.size && e !is ProtocolException && e !is CancellationException && e !is IncomingStoreException) {
                cache.park(ParkedTransfer(key, accepted, cursor, saved.toMap(), failed.toSet(), current, written, hasher, done, total, cache.now()))
                throw TransferParkedException(e.message ?: "connection lost", key)
            }
            withContext(NonCancellable) {
                current?.let { runCatching { it.discard() } }
                if (e is ProtocolException || e is IncomingStoreException) {
                    inbox.close()
                    runCatching { channel.sendCancelAndAwaitClose(CancelReason.Failure) }
                }
            }
            throw e
        }
    }
}
