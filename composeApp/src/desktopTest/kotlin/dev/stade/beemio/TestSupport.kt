package dev.stade.beemio

import dev.stade.beemio.core.Identity
import dev.stade.beemio.crypto.platformCrypto
import dev.stade.beemio.crypto.platformPq
import dev.stade.beemio.transport.Connection
import kotlinx.coroutines.channels.Channel

val crypto = platformCrypto()
val pq = platformPq()

val alice: Identity by lazy { Identity.generate(crypto, pq) }
val bob: Identity by lazy { Identity.generate(crypto, pq) }
val mallory: Identity by lazy { Identity.generate(crypto, pq) }

class PipeEnd(
    private val inbox: Channel<ByteArray>,
    private val outbox: Channel<ByteArray>,
    override val remoteAddress: String,
    var tamper: ((ByteArray) -> ByteArray?)? = null
) : Connection {
    val sent = mutableListOf<ByteArray>()
    override suspend fun send(frame: ByteArray) {
        sent += frame
        val out = tamper?.invoke(frame) ?: frame
        outbox.send(out)
    }
    override suspend fun receive(): ByteArray? = inbox.receiveCatching().getOrNull()
    override suspend fun close() {
        inbox.close(); outbox.close()
    }
    fun cut() {
        inbox.cancel(); outbox.cancel()
    }
}

fun pipe(): Pair<PipeEnd, PipeEnd> {
    val ab = Channel<ByteArray>(Channel.UNLIMITED)
    val ba = Channel<ByteArray>(Channel.UNLIMITED)
    return PipeEnd(ba, ab, "a") to PipeEnd(ab, ba, "b")
}
