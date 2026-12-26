package dev.stade.beemio.transport

import java.net.Socket
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LanLinkTest {

    private fun ip(s: String) = InetAddress.getByName(s)

    @Test
    fun offersRoundTrip() {
        val wire = LanLink.encodeOffer(40123, listOf(ip("192.168.1.20"), ip("10.0.0.5"), ip("fd12:3456::1")))
        val offer = assertNotNull(LanLink.decodeOffer(wire))
        assertEquals(40123, offer.port)
        assertEquals(listOf(ip("192.168.1.20"), ip("10.0.0.5"), ip("fd12:3456::1")), offer.addresses)
    }

    @Test
    fun publicAddressesAreNeverDialled() {
        assertFalse(LanLink.isPrivate(ip("8.8.8.8")))
        assertFalse(LanLink.isPrivate(ip("127.0.0.1")))
        assertFalse(LanLink.isPrivate(ip("2001:db8::1")))
        assertTrue(LanLink.isPrivate(ip("172.16.4.4")))
        val onlyPublic = LanLink.encodeOffer(40123, listOf(ip("8.8.8.8"), ip("1.1.1.1")))
        assertNull(LanLink.decodeOffer(onlyPublic))
        val mixed = LanLink.encodeOffer(40123, listOf(ip("8.8.8.8"), ip("192.168.0.2")))
        assertEquals(listOf(ip("192.168.0.2")), LanLink.decodeOffer(mixed)!!.addresses)
    }

    @Test
    fun malformedOffersAreIgnored() {
        val ok = LanLink.encodeOffer(40123, listOf(ip("192.168.1.20")))
        assertNull(LanLink.decodeOffer(ok + byteArrayOf(0)))
        assertNull(LanLink.decodeOffer(ok.copyOf(ok.size - 1)))
        assertNull(LanLink.decodeOffer(LanLink.encodeOffer(80, listOf(ip("192.168.1.20")))))
        assertNull(LanLink.decodeOffer(byteArrayOf(0x41, 0x9c.toByte(), 0x00, 0)))
        assertNull(LanLink.decodeOffer(LanLink.none))
        assertTrue(LanLink.isProbe(LanLink.probe))
        assertFalse(LanLink.isProbe(byteArrayOf(0x01)))
    }

    @Test
    fun theListenerAnswersBothAddressFamiliesItOffers() = runBlocking<Unit> {
        val server = LanLink.listen()
        try {
            for (address in listOf("127.0.0.1", "::1")) {
                Socket().use { it.connect(InetSocketAddress(ip(address), LanLink.portOf(server)), 5_000) }
            }
        } finally {
            server.close()
        }
    }
}
