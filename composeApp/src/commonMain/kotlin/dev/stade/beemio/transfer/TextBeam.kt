package dev.stade.beemio.transfer

import dev.stade.beemio.core.ByteReader
import dev.stade.beemio.core.ByteWriter
import dev.stade.beemio.core.ProtocolException
import dev.stade.beemio.core.protocol

const val MAX_TEXT_BYTES = 64 * 1024

object TextBeam {

    private const val TEXT = 0x30
    private const val RECEIVED = 0x31

    val received: ByteArray get() = byteArrayOf(RECEIVED.toByte())

    fun isText(first: ByteArray): Boolean = first.isNotEmpty() && first[0].toInt() == TEXT

    fun isReceipt(bytes: ByteArray?): Boolean = bytes != null && bytes.size == 1 && bytes[0].toInt() == RECEIVED

    fun encode(text: String): ByteArray {
        val bytes = text.encodeToByteArray()
        require(bytes.isNotEmpty() && bytes.size <= MAX_TEXT_BYTES) { "text length" }
        return ByteWriter(5 + bytes.size).u8(TEXT).u32(bytes.size.toLong()).bytes(bytes).toByteArray()
    }

    fun decode(bytes: ByteArray): String {
        val r = ByteReader(bytes)
        protocol(r.u8() == TEXT) { "not a text message" }
        val len = r.u32()
        protocol(len in 1..MAX_TEXT_BYTES.toLong()) { "text length" }
        val raw = r.bytes(len.toInt())
        r.end()
        val text = runCatching { raw.decodeToString(throwOnInvalidSequence = true) }
            .getOrElse { throw ProtocolException("text is not UTF-8") }
        return text.filter { it == '\n' || it == '\t' || it.code >= 0x20 }
    }
}
