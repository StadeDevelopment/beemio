package dev.stade.beemio.core

import dev.stade.beemio.crypto.CryptoApi
import dev.stade.beemio.crypto.PqCrypto
import dev.stade.beemio.transport.Connection
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

const val MAX_PLAINTEXT_FRAME = 1 shl 20
private const val HANDSHAKE_STEP_TIMEOUT_MS = 60_000L
private const val HELLO_TIMEOUT_MS = 20_000L

class SessionCipher(private val crypto: CryptoApi, private val sendKey: ByteArray, private val recvKey: ByteArray) {
    private var sendCounter = 0L
    private var recvCounter = 0L

    fun seal(plaintext: ByteArray): ByteArray {
        require(plaintext.size <= MAX_PLAINTEXT_FRAME) { "frame too large" }
        check(sendCounter != Long.MAX_VALUE) { "counter exhausted; a new handshake is required" }
        val counter = longToBytes(sendCounter++)
        return counter + crypto.aeadSeal(sendKey, nonceFor(counter), plaintext, counter)
    }

    fun open(frame: ByteArray): ByteArray {
        protocol(frame.size >= 8 + 16) { "frame too short" }
        val counter = frame.copyOfRange(0, 8)
        val value = ByteReader(counter).u64()
        protocol(value == recvCounter) { "frame out of order or replayed" }
        protocol(recvCounter != Long.MAX_VALUE) { "counter exhausted" }
        val plain = crypto.aeadOpen(recvKey, nonceFor(counter), frame.copyOfRange(8, frame.size), counter)
            ?: throw ProtocolException("frame authentication failed")
        recvCounter++
        return plain
    }

    private fun nonceFor(counter: ByteArray): ByteArray = ByteArray(4) + counter
}

class SecureChannel internal constructor(
    private val connection: Connection,
    private val cipher: SessionCipher,
    val peer: PublicIdentity,
    val mode: HandshakeMode,
    val channelBinding: ByteArray,
    val candidateRef: String?
) {
    private val sendLock = Mutex()
    private val recvLock = Mutex()
    @kotlin.concurrent.Volatile
    private var broken = false

    val remoteAddress: String get() = connection.remoteAddress

    suspend fun send(message: ByteArray) = sendLock.withLock {
        check(!broken) { "channel closed" }
        connection.send(cipher.seal(message))
    }

    suspend fun receive(): ByteArray? = recvLock.withLock {
        if (broken) return null
        val frame = connection.receive() ?: return null
        try {
            cipher.open(frame)
        } catch (e: ProtocolException) {
            broken = true
            runCatching { connection.close() }
            throw e
        }
    }

    suspend fun close() {
        broken = true
        runCatching { connection.close() }
    }

    companion object {
        suspend fun initiate(
            connection: Connection,
            crypto: CryptoApi,
            pq: PqCrypto,
            identity: Identity,
            mode: HandshakeMode,
            psk: ByteArray,
            expectedResponderFingerprint: ByteArray
        ): SecureChannel {
            val hs = HandshakeInitiator(crypto, pq, identity, mode, psk, expectedResponderFingerprint)
            try {
                connection.send(hs.hello())
                val reply = withTimeoutOrNull(HANDSHAKE_STEP_TIMEOUT_MS) { connection.receive() }
                    ?: throw ProtocolException("no handshake reply")
                connection.send(hs.onReply(reply))
                val keys = hs.keys()
                return SecureChannel(
                    connection, SessionCipher(crypto, keys.send, keys.receive),
                    keys.peer, keys.mode, keys.channelBinding, null
                )
            } catch (e: Throwable) {
                runCatching { connection.close() }
                throw e
            }
        }

        suspend fun respond(
            connection: Connection,
            crypto: CryptoApi,
            pq: PqCrypto,
            identity: Identity,
            candidates: () -> List<PskCandidate>
        ): SecureChannel? {
            val hs = HandshakeResponder(crypto, pq, identity)
            try {
                val hello = withTimeoutOrNull(HELLO_TIMEOUT_MS) { connection.receive() }
                val reply = hello?.let { hs.onHello(it, candidates()) }
                if (reply == null) {
                    connection.close()
                    return null
                }
                connection.send(reply)
                val finish = withTimeoutOrNull(HANDSHAKE_STEP_TIMEOUT_MS) { connection.receive() }
                    ?: throw ProtocolException("no handshake finish")
                val keys = hs.onFinish(finish)
                return SecureChannel(
                    connection, SessionCipher(crypto, keys.send, keys.receive),
                    keys.peer, keys.mode, keys.channelBinding, keys.candidateRef
                )
            } catch (e: Throwable) {
                runCatching { connection.close() }
                throw e
            }
        }
    }
}
