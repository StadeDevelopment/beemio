package dev.stade.beemio.fuzz

import dev.stade.beemio.alice
import dev.stade.beemio.bob
import dev.stade.beemio.core.BeamLink
import dev.stade.beemio.core.HandshakeMode
import dev.stade.beemio.core.PairKind
import dev.stade.beemio.core.PairingInvite
import dev.stade.beemio.core.ProtocolException
import dev.stade.beemio.core.PskCandidate
import dev.stade.beemio.core.PublicIdentity
import dev.stade.beemio.core.Ring
import dev.stade.beemio.core.RingKey
import dev.stade.beemio.core.RingRecord
import dev.stade.beemio.core.RingState
import dev.stade.beemio.core.SecureChannel
import dev.stade.beemio.crypto
import dev.stade.beemio.pq
import dev.stade.beemio.transfer.EntryDecision
import dev.stade.beemio.transfer.EntryState
import dev.stade.beemio.transfer.ManifestEntry
import dev.stade.beemio.transfer.Offer
import dev.stade.beemio.transfer.TextBeam
import dev.stade.beemio.transfer.TransferCodec
import dev.stade.beemio.transfer.TransferMessage
import dev.stade.beemio.transport.Connection
import dev.stade.beemio.transport.LanLink
import dev.stade.beemio.update.ReleaseAsset
import dev.stade.beemio.update.ReleaseManifest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetAddress
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.fail

private const val ROUNDS = 4000

class ParserFuzzTest {

    private val random = Random(0xBEE410)

    private fun mutate(seed: ByteArray): ByteArray {
        val b = seed.toMutableList()
        repeat(1 + random.nextInt(4)) {
            when (random.nextInt(6)) {
                0 -> if (b.isNotEmpty()) { val i = random.nextInt(b.size); b[i] = (b[i].toInt() xor (1 shl random.nextInt(8))).toByte() }
                1 -> if (b.isNotEmpty()) repeat(random.nextInt(1, minOf(b.size, 64) + 1)) { b.removeAt(b.size - 1) }
                2 -> repeat(random.nextInt(1, 32)) { b.add(random.nextInt(b.size + 1), random.nextInt(256).toByte()) }
                3 -> if (b.isNotEmpty()) b[random.nextInt(b.size)] = listOf(0x00, 0x7F, 0x80, 0xFF).random(random).toByte()
                4 -> if (b.size > 4) { val i = random.nextInt(b.size - 4); repeat(4) { k -> b[i + k] = 0xFF.toByte() } }
                else -> if (b.size > 2) { val i = random.nextInt(b.size); b.add(i, b[random.nextInt(b.size)]) }
            }
        }
        return b.toByteArray()
    }

    private fun inputs(seeds: List<ByteArray>): Sequence<ByteArray> = sequence {
        repeat(ROUNDS) { i ->
            yield(if (i % 4 == 0) random.nextBytes(random.nextInt(0, 300)) else mutate(seeds.random(random)))
        }
    }

    private fun <T> fuzz(name: String, seeds: List<ByteArray>, parse: (ByteArray) -> T) {
        seeds.forEach { parse(it) }
        for (input in inputs(seeds)) {
            try {
                parse(input)
            } catch (e: ProtocolException) {
            } catch (e: Throwable) {
                fail("$name threw ${e::class.simpleName}: ${e.message} on ${input.joinToString("") { "%02x".format(it) }.take(400)}")
            }
        }
    }

    @Test
    fun transferMessages() {
        val seeds = listOf(
            TransferCodec.encode(TransferMessage.OfferMsg(Offer(ByteArray(16) { 1 }, listOf(
                ManifestEntry("photos/beach.jpg", 123456, ByteArray(32) { 2 }),
                ManifestEntry("a.txt", 0, ByteArray(32))
            ), "note"))),
            TransferCodec.encode(TransferMessage.Accept(listOf(EntryDecision(EntryState.Send, 99), EntryDecision.skip, EntryDecision(EntryState.Delivered)))),
            TransferCodec.encode(TransferMessage.Chunk(3, 65536, ByteArray(100) { 7 })),
            TransferCodec.encode(TransferMessage.FileEnd(2)),
            TransferCodec.encode(TransferMessage.FileResult(1, true)),
            TransferCodec.encode(TransferMessage.Done)
        )
        fuzz("TransferCodec", seeds) { TransferCodec.decode(it) }
    }

    @Test
    fun textMessages() {
        fuzz("TextBeam", listOf(TextBeam.encode("merhaba https://stade.dev ğüşiöç"), TextBeam.encode("x"))) { TextBeam.decode(it) }
    }

    @Test
    fun ringStates() {
        val fp = alice.public.fingerprint(crypto).let { it.joinToString("") { b -> "%02x".format(b) } }
        val record = RingRecord(alice.public, fp, "Mac", "macos", ByteArray(32) { 4 }, 3, 1_000, fp, false)
        val state = RingState(RingKey(ByteArray(32) { 9 }, 2, 1_000, fp), RingKey(ByteArray(32) { 8 }, 1, 900, fp), mapOf(fp to record))
        fuzz("Ring", listOf(Ring.encode(state))) { Ring.decode(crypto, it) }
    }

    @Test
    fun identities() {
        fuzz("PublicIdentity", listOf(alice.public.encoded())) { PublicIdentity.decode(it) }
    }

    @Test
    fun invitesAndLinks() {
        val invite = PairingInvite(PairKind.OwnDevice, ByteArray(32) { 1 }, ByteArray(32) { 2 }, ByteArray(32) { 3 }, 1_900_000_000).encode()
        val link = BeamLink(ByteArray(32) { 1 }, ByteArray(32) { 2 }, ByteArray(32) { 3 }, ByteArray(32) { 4 }, 1_900_000_000).encode()
        val alphabet = (('A'..'Z') + ('a'..'z') + ('0'..'9') + listOf(':', '-', '_', '=', '/', '+', 'ğ', ' ')).toList()
        val texts = sequence {
            yield(invite); yield(link)
            repeat(ROUNDS) {
                val base = if (random.nextBoolean()) invite else link
                val chars = base.toMutableList()
                repeat(1 + random.nextInt(4)) {
                    when (random.nextInt(3)) {
                        0 -> if (chars.isNotEmpty()) chars[random.nextInt(chars.size)] = alphabet.random(random)
                        1 -> if (chars.size > 1) chars.removeAt(random.nextInt(chars.size))
                        else -> chars.add(random.nextInt(chars.size + 1), alphabet.random(random))
                    }
                }
                yield(chars.joinToString(""))
            }
        }
        for (t in texts) {
            try {
                PairingInvite.decode(t)
                BeamLink.decode(t)
            } catch (e: Throwable) {
                fail("invite/link parser threw ${e::class.simpleName}: ${e.message} on $t")
            }
        }
    }

    @Test
    fun invalidUtf8TextIsAProtocolError() {
        val bytes = byteArrayOf(0, 2, 0xC3.toByte(), 0x28)
        kotlin.test.assertFailsWith<ProtocolException> { dev.stade.beemio.core.ByteReader(bytes).text() }
    }

    @Test
    fun lanOffers() {
        val seed = LanLink.encodeOffer(40123, listOf(InetAddress.getByName("192.168.1.2"), InetAddress.getByName("fd00::5")))
        fuzz("LanLink", listOf(seed)) { LanLink.decodeOffer(it) }
    }

    @Test
    fun releaseManifests() {
        val seed = ReleaseManifest("1.2.3", listOf(ReleaseAsset("Beemio-1.2.3.apk", 1000, "a".repeat(64)))).render().encodeToByteArray()
        fuzz("ReleaseManifest", listOf(seed)) { ReleaseManifest.parse(it.decodeToString()) }
    }

    @Test
    fun handshakeResponderSurvivesGarbage() = runBlocking<Unit> {
        val psk = crypto.randomBytes(32)
        repeat(300) { round ->
            val frames = ArrayDeque(List(random.nextInt(1, 4)) { random.nextBytes(random.nextInt(0, if (round % 3 == 0) 5000 else 200)) })
            val conn = object : Connection {
                override val remoteAddress = "fuzz"
                override suspend fun send(frame: ByteArray) {}
                override suspend fun receive(): ByteArray? = frames.removeFirstOrNull()
                override suspend fun close() {}
            }
            try {
                withTimeout(5_000) {
                    val ch = SecureChannel.respond(conn, crypto, pq, bob) { listOf(PskCandidate("a", HandshakeMode.Trusted, psk, alice.public)) }
                    if (ch != null) fail("garbage completed a handshake")
                }
            } catch (e: ProtocolException) {
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                fail("responder hung on garbage")
            }
        }
    }
}
