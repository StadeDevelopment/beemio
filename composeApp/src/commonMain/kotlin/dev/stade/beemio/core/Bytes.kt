package dev.stade.beemio.core

class ProtocolException(message: String) : Exception(message)

internal fun protocol(condition: Boolean, message: () -> String) {
    if (!condition) throw ProtocolException(message())
}

class ByteWriter(initial: Int = 64) {
    private var buf = ByteArray(initial)
    var size = 0
        private set

    private fun ensure(extra: Int) {
        if (size + extra <= buf.size) return
        var cap = buf.size * 2
        while (cap < size + extra) cap *= 2
        buf = buf.copyOf(cap)
    }

    fun u8(v: Int): ByteWriter {
        ensure(1)
        buf[size++] = v.toByte()
        return this
    }

    fun u16(v: Int): ByteWriter {
        require(v in 0..0xFFFF) { "u16 out of range" }
        ensure(2)
        buf[size++] = (v ushr 8).toByte()
        buf[size++] = v.toByte()
        return this
    }

    fun u32(v: Long): ByteWriter {
        require(v in 0..0xFFFF_FFFFL) { "u32 out of range" }
        ensure(4)
        for (i in 3 downTo 0) buf[size++] = (v ushr (8 * i)).toByte()
        return this
    }

    fun u64(v: Long): ByteWriter {
        ensure(8)
        for (i in 7 downTo 0) buf[size++] = (v ushr (8 * i)).toByte()
        return this
    }

    fun bytes(b: ByteArray, offset: Int = 0, length: Int = b.size): ByteWriter {
        ensure(length)
        b.copyInto(buf, size, offset, offset + length)
        size += length
        return this
    }

    fun shortBytes(b: ByteArray): ByteWriter = u16(b.size).bytes(b)

    fun text(s: String): ByteWriter = shortBytes(s.encodeToByteArray())

    fun toByteArray(): ByteArray = buf.copyOf(size)
}

class ByteReader(private val buf: ByteArray, private var pos: Int = 0, private val end: Int = buf.size) {

    val remaining: Int get() = end - pos

    private fun need(n: Int) = protocol(n >= 0 && remaining >= n) { "truncated message" }

    fun u8(): Int {
        need(1)
        return buf[pos++].toInt() and 0xFF
    }

    fun u16(): Int {
        need(2)
        val v = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
        pos += 2
        return v
    }

    fun u32(): Long {
        need(4)
        var v = 0L
        repeat(4) { v = (v shl 8) or (buf[pos++].toLong() and 0xFF) }
        return v
    }

    fun u64(): Long {
        need(8)
        var v = 0L
        repeat(8) { v = (v shl 8) or (buf[pos++].toLong() and 0xFF) }
        return v
    }

    fun bytes(n: Int): ByteArray {
        need(n)
        val out = buf.copyOfRange(pos, pos + n)
        pos += n
        return out
    }

    fun rest(): ByteArray = bytes(remaining)

    fun shortBytes(): ByteArray = bytes(u16())

    fun text(): String = shortBytes().let { raw ->
        runCatching { raw.decodeToString(throwOnInvalidSequence = true) }.getOrElse { throw ProtocolException("text is not UTF-8") }
    }

    fun end() = protocol(remaining == 0) { "trailing bytes" }
}

internal fun longToBytes(v: Long): ByteArray = ByteWriter(8).u64(v).toByteArray()

internal fun concat(vararg parts: ByteArray): ByteArray {
    val out = ByteArray(parts.sumOf { it.size })
    var at = 0
    for (p in parts) {
        p.copyInto(out, at)
        at += p.size
    }
    return out
}

internal val ZERO_NONCE = ByteArray(12)
