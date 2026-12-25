package dev.stade.beemio.core

object DeviceLabel {

    const val MAX_UNITS = 32
    const val MAX_PAIRING_BYTES = 64
    const val MAX_RING_BYTES = 128

    fun fit(text: String, maxBytes: Int = MAX_PAIRING_BYTES): String {
        val out = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val pair = c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()
            if (c.isSurrogate() && !pair) {
                i++
                continue
            }
            val units = if (pair) 2 else 1
            val width = when {
                pair -> 4
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                else -> 3
            }
            if (out.length + units > MAX_UNITS || bytes + width > maxBytes) break
            out.append(text, i, i + units)
            bytes += width
            i += units
        }
        return out.toString()
    }
}
