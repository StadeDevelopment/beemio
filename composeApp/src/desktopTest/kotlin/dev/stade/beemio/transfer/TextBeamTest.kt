package dev.stade.beemio.transfer

import dev.stade.beemio.core.ProtocolException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TextBeamTest {

    @Test
    fun textRoundTrips() {
        val text = "https://stade.dev/şifre?q=1\nikinci satır\tsekme"
        val wire = TextBeam.encode(text)
        assertTrue(TextBeam.isText(wire))
        assertEquals(text, TextBeam.decode(wire))
    }

    @Test
    fun controlCharactersAreStripped() {
        assertEquals("ab\nc", TextBeam.decode(TextBeam.encode("a\u0007b\n\u001bc")))
    }

    @Test
    fun malformedTextIsRejected() {
        val wire = TextBeam.encode("hello")
        assertFailsWith<ProtocolException> { TextBeam.decode(wire + byteArrayOf(0)) }
        assertFailsWith<ProtocolException> { TextBeam.decode(wire.copyOf(wire.size - 1)) }
        val badUtf8 = byteArrayOf(0x30, 0, 0, 0, 2, 0xC3.toByte(), 0x28)
        assertFailsWith<ProtocolException> { TextBeam.decode(badUtf8) }
        val huge = byteArrayOf(0x30, 0x7F, 0, 0, 0)
        assertFailsWith<ProtocolException> { TextBeam.decode(huge) }
        assertFailsWith<IllegalArgumentException> { TextBeam.encode("") }
    }

    @Test
    fun textIsNotMistakenForOtherMessages() {
        assertFalse(TextBeam.isText(byteArrayOf(0x01)))
        assertFalse(TextBeam.isText(byteArrayOf(0x20)))
        assertTrue(TextBeam.isReceipt(TextBeam.received))
        assertFalse(TextBeam.isReceipt(null))
    }
}
