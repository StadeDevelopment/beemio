package dev.stade.beemio.service

import dev.stade.beemio.core.HandshakeMode
import dev.stade.beemio.core.Identity
import dev.stade.beemio.core.ProtocolException
import dev.stade.beemio.core.PskCandidate
import dev.stade.beemio.core.Ring
import dev.stade.beemio.core.RingKey
import dev.stade.beemio.core.RingRecord
import dev.stade.beemio.core.RingState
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class Device(val name: String, var now: Long = 1_000) {
    val identity: Identity = Identity.generate(crypto, pq)
    val ring = RingManager(crypto)
    val fp: String get() = ring.fingerprintOf(identity.public)
    init { ring.start(identity.public, null, name, "linux", ByteArray(32) { name[0].code.toByte() }, now) }
    fun derivedPskFor(other: Device) = ring.derivedPeers(emptySet()).first { ring.fingerprintOf(it.identity) == other.fp }.psk
}

class RingTest {

    private val psk = crypto.randomBytes(32)

    private suspend fun sync(initiator: Device, responder: Device) = coroutineScope {
        val (a, b) = pipe()
        val r = async {
            val ch = SecureChannel.respond(b, crypto, pq, responder.identity) {
                listOf(PskCandidate("x", HandshakeMode.Trusted, psk, initiator.identity.public))
            }!!
            val first = ch.receive()!!
            responder.ring.adopt(Ring.exchangeAsResponder(ch, crypto, first, responder.ring.state!!, responder.fp, responder.now), responder.now)
        }
        val ch = SecureChannel.initiate(a, crypto, pq, initiator.identity, HandshakeMode.Trusted, psk, responder.identity.public.fingerprint(crypto))
        initiator.ring.adopt(Ring.exchangeAsInitiator(ch, crypto, initiator.ring.state!!, initiator.fp, initiator.now), initiator.now)
        r.await()
    }

    private fun assertConverged(vararg devices: Device) {
        val first = devices.first().ring.state!!
        for (d in devices.drop(1)) {
            val s = d.ring.state!!
            assertContentEquals(first.current.key, s.current.key, d.name)
            assertEquals(first.records.keys, s.records.keys, d.name)
            for ((k, r) in first.records) assertEquals(r.removed, s.records[k]!!.removed)
        }
    }

    @Test
    fun devicesLearnEachOtherThroughAMutualDevice() = runBlocking<Unit> {
        val a = Device("A"); val b = Device("B"); val c = Device("C")
        sync(b, a)
        sync(c, a)
        sync(b, a)
        assertConverged(a, b, c)
        assertTrue(b.ring.isMember(c.fp))
        assertTrue(c.ring.isMember(b.fp))
        assertContentEquals(b.derivedPskFor(c), c.derivedPskFor(b))
        assertFalse(b.derivedPskFor(c).contentEquals(b.derivedPskFor(a)))
    }

    @Test
    fun derivedPskOpensATrustedChannelBetweenDevicesThatNeverMet() = runBlocking<Unit> {
        val a = Device("A"); val b = Device("B"); val c = Device("C")
        sync(b, a); sync(c, a); sync(b, a)
        val (x, y) = pipe()
        coroutineScope {
            val responder = async {
                SecureChannel.respond(y, crypto, pq, c.identity) {
                    c.ring.derivedPeers(emptySet()).map { PskCandidate(c.ring.fingerprintOf(it.identity), HandshakeMode.Trusted, it.psk, it.identity) }
                }
            }
            val ch = SecureChannel.initiate(x, crypto, pq, b.identity, HandshakeMode.Trusted, b.derivedPskFor(c), c.identity.public.fingerprint(crypto))
            assertEquals(b.fp, responder.await()!!.candidateRef)
            assertTrue(ch.peer.sameAs(crypto, c.identity.public))
        }
    }

    @Test
    fun removalRotatesTheKeyAndLocksTheDeviceOut() = runBlocking<Unit> {
        val a = Device("A"); val b = Device("B"); val c = Device("C")
        sync(b, a); sync(c, a); sync(b, a)
        val oldKey = a.ring.state!!.current.key.copyOf()
        val oldPskBC = b.derivedPskFor(c)

        a.now = 2_000
        assertTrue(a.ring.remove(c.fp, a.now))
        assertFalse(a.ring.state!!.current.key.contentEquals(oldKey))
        sync(b, a)
        assertTrue(b.ring.isRemoved(c.fp))
        assertTrue(b.ring.derivedPeers(emptySet()).none { b.ring.fingerprintOf(it.identity) == c.fp })

        val (x, y) = pipe()
        coroutineScope {
            val responder = async {
                SecureChannel.respond(y, crypto, pq, b.identity) {
                    b.ring.derivedPeers(emptySet()).flatMap { p ->
                        val key = b.ring.fingerprintOf(p.identity)
                        listOfNotNull(
                            PskCandidate(key, HandshakeMode.Trusted, p.psk, p.identity),
                            b.ring.previousPsk(key)?.let { PskCandidate(key, HandshakeMode.Trusted, it, p.identity) }
                        )
                    }
                }
            }
            assertFailsWith<ProtocolException> {
                SecureChannel.initiate(x, crypto, pq, c.identity, HandshakeMode.Trusted, oldPskBC, b.identity.public.fingerprint(crypto))
            }
            assertNull(responder.await())
        }
    }

    @Test
    fun aRemovedDeviceCannotResurrectItself() {
        val a = Device("A"); val c = Device("C")
        runBlocking { sync(c, a) }
        a.now = 2_000
        a.ring.remove(c.fp, a.now)
        val forged = c.ring.state!!.let { s ->
            val mine = s.records[c.fp]!!
            RingState(
                s.current, null,
                s.records + (c.fp to RingRecord(mine.identity, c.fp, "C", "linux", mine.onionKey, 1_000_000, 9_999_999, c.fp, false))
            )
        }
        a.ring.adopt(forged, a.now)
        assertTrue(a.ring.isRemoved(c.fp))
    }

    @Test
    fun aKeyPlantedByARemovedDeviceIsReplaced() {
        val a = Device("A"); val b = Device("B"); val c = Device("C")
        runBlocking { sync(b, a); sync(c, a); sync(b, a) }
        val planted = c.ring.state!!.let { s ->
            RingState(RingKey(ByteArray(32) { 9 }, 100, 5_000, c.fp), null, s.records)
        }
        b.ring.adopt(planted, b.now)
        assertEquals(100, b.ring.state!!.current.generation)
        a.now = 6_000
        a.ring.remove(c.fp, a.now)
        b.now = 7_000
        runBlocking { sync(b, a) }
        val current = b.ring.state!!.current
        assertEquals(101, current.generation)
        assertFalse(current.key.contentEquals(ByteArray(32) { 9 }))
        assertContentEquals(current.key, a.ring.state!!.current.key)
    }

    @Test
    fun previousGenerationStillReachesALaggingDevice() {
        val a = Device("A"); val b = Device("B"); val c = Device("C"); val d = Device("D")
        runBlocking { sync(b, a); sync(c, a); sync(d, a); sync(b, a); sync(c, a) }
        val cSeesB = c.derivedPskFor(b)
        b.now = 9_000
        b.ring.remove(d.fp, b.now)
        assertContentEquals(cSeesB, b.ring.previousPsk(c.fp))
        assertFalse(cSeesB.contentEquals(b.derivedPskFor(c)))
    }

    @Test
    fun renamingPropagates() = runBlocking<Unit> {
        val a = Device("A"); val b = Device("B")
        sync(b, a)
        b.now = 5_000
        assertTrue(b.ring.updateSelf(b.identity.public, "Work laptop", "linux", null, b.now))
        assertFalse(b.ring.updateSelf(b.identity.public, "Work laptop", "linux", null, b.now))
        sync(b, a)
        assertEquals("Work laptop", a.ring.recordOf(b.fp)!!.label)
    }

    @Test
    fun learningYouWereRemovedIsDetected() = runBlocking<Unit> {
        val a = Device("A"); val b = Device("B")
        sync(b, a)
        a.now = 3_000
        a.ring.remove(b.fp, a.now)
        b.ring.adopt(a.ring.state!!, b.now)
        assertTrue(b.ring.selfRemoved())
    }

    @Test
    fun codecRoundTripsAndRejectsGarbage() {
        val a = Device("A"); val b = Device("B")
        runBlocking { sync(b, a) }
        val bytes = Ring.encode(a.ring.state!!)
        val back = Ring.decode(crypto, bytes)
        assertEquals(a.ring.state!!.records.keys, back.records.keys)
        assertContentEquals(a.ring.state!!.current.key, back.current.key)
        assertFailsWith<ProtocolException> { Ring.decode(crypto, bytes + byteArrayOf(0)) }
        assertFailsWith<ProtocolException> { Ring.decode(crypto, bytes.copyOf(bytes.size - 5)) }
        assertFailsWith<ProtocolException> { Ring.decode(crypto, byteArrayOf(0x01) + bytes.copyOfRange(1, bytes.size)) }
        assertNotNull(Ring.isRingMessage(bytes).takeIf { it })
        assertFalse(Ring.isRingMessage(byteArrayOf(0x01)))
    }

    private fun RingState.withKey(generation: Long, updatedAt: Long) =
        RingState(RingKey(current.key, generation, updatedAt, current.updatedBy), previous, records)

    @Test
    fun countersThatWouldOverflowAreRefused() {
        val state = Device("A").ring.state!!
        for (hostile in listOf(Long.MAX_VALUE, Long.MIN_VALUE, -1L)) {
            assertFailsWith<ProtocolException>("generation $hostile") { Ring.decode(crypto, Ring.encode(state.withKey(hostile, 1))) }
            assertFailsWith<ProtocolException>("time $hostile") { Ring.decode(crypto, Ring.encode(state.withKey(1, hostile))) }
            val records = state.records.mapValues { (_, r) ->
                RingRecord(r.identity, r.fingerprint, r.label, r.platform, r.onionKey, hostile, r.updatedAt, r.updatedBy, r.removed)
            }
            assertFailsWith<ProtocolException>("revision $hostile") {
                Ring.decode(crypto, Ring.encode(RingState(state.current, null, records)))
            }
        }
        assertEquals(1_000L, Ring.decode(crypto, Ring.encode(state.withKey(7, 1_000))).current.updatedAt)
    }

    @Test
    fun aMergeNeverGrowsPastWhatOtherDevicesAccept() {
        val state = Device("A").ring.state!!
        val sample = state.records.values.first()
        fun many(prefix: String) = RingState(state.current, null, (0 until 200).associate {
            val fp = prefix + it.toString(16).padStart(62, '0')
            fp to RingRecord(sample.identity, fp, "x", "linux", sample.onionKey, 1, 1, fp, false)
        })
        assertFailsWith<ProtocolException> { Ring.merge(crypto, many("aa"), many("bb"), sample.fingerprint, 1) }
    }
}
