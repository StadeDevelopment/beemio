package dev.stade.beemio.transfer

import dev.stade.beemio.core.ByteReader
import dev.stade.beemio.core.ByteWriter
import dev.stade.beemio.core.ProtocolException
import dev.stade.beemio.core.protocol

const val TRANSFER_ID_LEN = 16
const val FILE_HASH_LEN = 32
const val CHUNK_SIZE = 64 * 1024
const val MAX_FILES = 4096
const val MAX_WIRE_PATH_BYTES = 4096
const val MAX_NOTE_BYTES = 2000
const val MAX_FILE_SIZE = 1L shl 46

internal object Tag {
    const val OFFER = 0x01
    const val ACCEPT = 0x02
    const val DECLINE = 0x03
    const val CHUNK = 0x04
    const val FILE_END = 0x05
    const val FILE_RESULT = 0x06
    const val CANCEL = 0x07
    const val DONE = 0x08
}

class ManifestEntry(val path: String, val size: Long, val hash: ByteArray)

class Offer(val transferId: ByteArray, val entries: List<ManifestEntry>, val note: String) {
    val totalBytes: Long get() = entries.sumOf { it.size }
}

enum class DeclineReason(val code: Int) { User(1), TooLarge(2), Busy(3), TimedOut(4), Invalid(5);
    companion object { fun of(code: Int) = entries.firstOrNull { it.code == code } ?: Invalid }
}

enum class CancelReason(val code: Int) { User(1), Failure(2);
    companion object { fun of(code: Int) = entries.firstOrNull { it.code == code } ?: Failure }
}

enum class EntryState(val code: Int) { Skip(0), Send(1), Delivered(2), Failed(3) }

class EntryDecision(val state: EntryState, val offset: Long = 0) {
    companion object {
        val skip = EntryDecision(EntryState.Skip)
        val send = EntryDecision(EntryState.Send)
    }
}

internal sealed interface TransferMessage {
    class OfferMsg(val offer: Offer) : TransferMessage
    class Accept(val decisions: List<EntryDecision>) : TransferMessage
    class Decline(val reason: DeclineReason) : TransferMessage
    class Chunk(val index: Int, val offset: Long, val data: ByteArray) : TransferMessage
    class FileEnd(val index: Int) : TransferMessage
    class FileResult(val index: Int, val ok: Boolean) : TransferMessage
    class Cancel(val reason: CancelReason) : TransferMessage
    data object Done : TransferMessage
}

internal object TransferCodec {

    fun encode(m: TransferMessage): ByteArray = when (m) {
        is TransferMessage.OfferMsg -> {
            val w = ByteWriter(256).u8(Tag.OFFER).bytes(m.offer.transferId).u32(m.offer.entries.size.toLong())
            for (e in m.offer.entries) w.text(e.path).u64(e.size).bytes(e.hash)
            w.text(m.offer.note).toByteArray()
        }
        is TransferMessage.Accept -> {
            val w = ByteWriter(8 + m.decisions.size * 9).u8(Tag.ACCEPT).u32(m.decisions.size.toLong())
            for (d in m.decisions) w.u8(d.state.code).u64(d.offset)
            w.toByteArray()
        }
        is TransferMessage.Decline -> ByteWriter(2).u8(Tag.DECLINE).u8(m.reason.code).toByteArray()
        is TransferMessage.Chunk -> ByteWriter(13 + m.data.size).u8(Tag.CHUNK).u32(m.index.toLong())
            .u64(m.offset).bytes(m.data).toByteArray()
        is TransferMessage.FileEnd -> ByteWriter(5).u8(Tag.FILE_END).u32(m.index.toLong()).toByteArray()
        is TransferMessage.FileResult -> ByteWriter(6).u8(Tag.FILE_RESULT).u32(m.index.toLong())
            .u8(if (m.ok) 1 else 0).toByteArray()
        is TransferMessage.Cancel -> ByteWriter(2).u8(Tag.CANCEL).u8(m.reason.code).toByteArray()
        TransferMessage.Done -> byteArrayOf(Tag.DONE.toByte())
    }

    fun decode(bytes: ByteArray): TransferMessage {
        val r = ByteReader(bytes)
        val msg = when (r.u8()) {
            Tag.OFFER -> {
                val id = r.bytes(TRANSFER_ID_LEN)
                val count = r.u32()
                protocol(count in 1..MAX_FILES.toLong()) { "file count out of range" }
                val entries = ArrayList<ManifestEntry>(count.toInt())
                repeat(count.toInt()) {
                    val pathBytes = r.shortBytes()
                    protocol(pathBytes.size in 1..MAX_WIRE_PATH_BYTES) { "path length" }
                    val path = runCatching { pathBytes.decodeToString(throwOnInvalidSequence = true) }
                        .getOrElse { throw ProtocolException("path is not UTF-8") }
                    val size = r.u64()
                    protocol(size in 0..MAX_FILE_SIZE) { "file size out of range" }
                    entries.add(ManifestEntry(path, size, r.bytes(FILE_HASH_LEN)))
                }
                val note = r.shortBytes()
                protocol(note.size <= MAX_NOTE_BYTES) { "note too long" }
                TransferMessage.OfferMsg(Offer(id, entries, note.decodeToString()))
            }
            Tag.ACCEPT -> {
                val count = r.u32()
                protocol(count in 1..MAX_FILES.toLong()) { "decision count" }
                TransferMessage.Accept(List(count.toInt()) {
                    val code = r.u8()
                    val state = EntryState.entries.firstOrNull { s -> s.code == code }
                        ?: throw ProtocolException("decision value")
                    val offset = r.u64()
                    protocol(offset in 0..MAX_FILE_SIZE) { "resume offset out of range" }
                    protocol(offset == 0L || state == EntryState.Send) { "offset on a file that is not sent" }
                    EntryDecision(state, offset)
                })
            }
            Tag.DECLINE -> TransferMessage.Decline(DeclineReason.of(r.u8()))
            Tag.CHUNK -> {
                val index = r.u32()
                val offset = r.u64()
                val data = r.rest()
                protocol(data.isNotEmpty() && data.size <= CHUNK_SIZE) { "chunk size" }
                return TransferMessage.Chunk(index.toIntChecked(), offset, data)
            }
            Tag.FILE_END -> TransferMessage.FileEnd(r.u32().toIntChecked())
            Tag.FILE_RESULT -> TransferMessage.FileResult(r.u32().toIntChecked(), r.u8() == 1)
            Tag.CANCEL -> TransferMessage.Cancel(CancelReason.of(r.u8()))
            Tag.DONE -> TransferMessage.Done
            else -> throw ProtocolException("unknown message")
        }
        r.end()
        return msg
    }

    private fun Long.toIntChecked(): Int {
        protocol(this in 0 until MAX_FILES) { "file index out of range" }
        return toInt()
    }
}
