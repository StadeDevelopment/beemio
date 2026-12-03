package dev.stade.beemio.core

import dev.stade.beemio.crypto.CryptoApi
import dev.stade.beemio.crypto.PqCrypto
import dev.stade.beemio.crypto.zero

const val HANDSHAKE_VERSION = 1
const val X25519_LEN = 32
const val MLKEM768_EK_LEN = 1184
const val MLKEM768_CT_LEN = 1088
const val HINT_LEN = 16
const val HS_NONCE_LEN = 32
const val PSK_LEN = 32
private const val AEAD_TAG_LEN = 16
private const val KEY_LEN = 32

const val HELLO_LEN = 2 + 1 + HINT_LEN + X25519_LEN + MLKEM768_EK_LEN + HS_NONCE_LEN
private const val SEALED_AUTH_LEN = PUBLIC_IDENTITY_LEN + DUAL_SIG_LEN + AEAD_TAG_LEN
const val REPLY_LEN = X25519_LEN + MLKEM768_CT_LEN + SEALED_AUTH_LEN
const val FINISH_LEN = SEALED_AUTH_LEN

private val HS_TAG = "beemio-hs-v1\u0000".encodeToByteArray()
private val AUTH_TAG = "beemio-auth-v1\u0000".encodeToByteArray()
private val HINT_INFO = "beemio psk hint v1".encodeToByteArray()
private val HS_R = "beemio hs responder".encodeToByteArray()
private val HS_I = "beemio hs initiator".encodeToByteArray()
private val SESSION_I2R = "beemio session initiator to responder".encodeToByteArray()
private val SESSION_R2I = "beemio session responder to initiator".encodeToByteArray()
private val BINDING = "beemio channel binding".encodeToByteArray()
private val SAS_INFO = "beemio sas v1".encodeToByteArray()

enum class HandshakeMode(val code: Int) {
    Trusted(1),
    Pairing(2),
    Beam(3);

    companion object {
        fun of(code: Int): HandshakeMode =
            entries.firstOrNull { it.code == code } ?: throw ProtocolException("unknown handshake mode")
    }
}

class PskCandidate(
    val ref: String,
    val mode: HandshakeMode,
    val psk: ByteArray,
    val expectedPeer: PublicIdentity?,
    val responderIdentity: Identity? = null
) {
    init {
        require(psk.size == PSK_LEN) { "psk length" }
        require(mode != HandshakeMode.Trusted || expectedPeer != null) { "trusted psk needs a peer" }
    }
}

class SessionKeys(
    val send: ByteArray,
    val receive: ByteArray,
    val channelBinding: ByteArray,
    val peer: PublicIdentity,
    val mode: HandshakeMode,
    val candidateRef: String?
) {
    fun wipe() {
        send.zero()
        receive.zero()
        channelBinding.zero()
    }
}

fun shortAuthString(crypto: CryptoApi, channelBinding: ByteArray): String {
    val d = crypto.hkdf(channelBinding, ByteArray(0), SAS_INFO, 8)
    var v = 0L
    for (b in d) v = (v shl 8) or (b.toLong() and 0xFF)
    val n = (v ushr 1) % 1_000_000L
    val s = n.toString().padStart(6, '0')
    return s.substring(0, 3) + " " + s.substring(3)
}

private fun pskHint(crypto: CryptoApi, psk: ByteArray, mode: HandshakeMode, nonce: ByteArray, ephemeral: ByteArray) =
    crypto.hkdf(psk, nonce + ephemeral, HINT_INFO + byteArrayOf(mode.code.toByte()), HINT_LEN)

private fun authMessage(role: Char, transcript: ByteArray) = AUTH_TAG + byteArrayOf(role.code.toByte()) + transcript

class HandshakeInitiator(
    private val crypto: CryptoApi,
    private val pq: PqCrypto,
    private val identity: Identity,
    private val mode: HandshakeMode,
    psk: ByteArray,
    private val expectedResponderFingerprint: ByteArray
) {
    private val psk = psk.copyOf()
    private val x = crypto.generateAgreementKeyPair()
    private val kem = pq.generateMlKemKeyPair()
    private var helloBytes: ByteArray? = null
    private var ikm: ByteArray? = null
    private var keys: SessionKeys? = null

    init {
        require(psk.size == PSK_LEN) { "psk length" }
        require(expectedResponderFingerprint.size == FINGERPRINT_LEN) { "fingerprint length" }
    }

    fun hello(): ByteArray {
        check(helloBytes == null) { "hello already sent" }
        val nonce = crypto.randomBytes(HS_NONCE_LEN)
        val out = ByteWriter(HELLO_LEN)
            .u16(HANDSHAKE_VERSION)
            .u8(mode.code)
            .bytes(pskHint(crypto, psk, mode, nonce, x.publicKey))
            .bytes(x.publicKey)
            .bytes(kem.publicKey)
            .bytes(nonce)
            .toByteArray()
        helloBytes = out
        return out
    }

    fun onReply(reply: ByteArray): ByteArray {
        val hello = checkNotNull(helloBytes) { "hello not sent" }
        check(ikm == null) { "reply already processed" }
        protocol(reply.size == REPLY_LEN) { "reply length" }
        val r = ByteReader(reply)
        val eR = r.bytes(X25519_LEN)
        val ct = r.bytes(MLKEM768_CT_LEN)
        val sealedR = r.rest()

        val ssX = runCatching { crypto.keyAgreement(x.privateKey, eR) }
            .getOrElse { throw ProtocolException("bad responder ephemeral") }
        val ssK = pq.mlkemDecapsulate(kem.privateKey, ct)
        val material = concat(ssX, ssK, psk)
        ssX.zero(); ssK.zero(); x.privateKey.zero(); kem.privateKey.zero(); psk.zero()
        ikm = material

        val th1 = crypto.hash(HS_TAG + hello)
        val th2 = crypto.hash(concat(th1, eR, ct))
        val kR = crypto.hkdf(material, th2, HS_R, KEY_LEN)
        val kI = crypto.hkdf(material, th2, HS_I, KEY_LEN)
        try {
            val authR = crypto.aeadOpen(kR, ZERO_NONCE, sealedR, th2)
                ?: throw ProtocolException("responder authentication failed")
            val ar = ByteReader(authR)
            val responder = PublicIdentity.decode(ar.bytes(PUBLIC_IDENTITY_LEN))
            val sigR = ar.bytes(DUAL_SIG_LEN)
            ar.end()
            protocol(responder.verify(crypto, pq, authMessage('R', th2), sigR)) { "responder signature invalid" }
            protocol(crypto.constantTimeEquals(responder.fingerprint(crypto), expectedResponderFingerprint)) {
                "responder is not the expected device"
            }

            val th3 = crypto.hash(th2 + sealedR)
            val sigI = identity.sign(crypto, pq, authMessage('I', th3))
            val finish = crypto.aeadSeal(kI, ZERO_NONCE, identity.public.encoded() + sigI, th3)
            val th4 = crypto.hash(th3 + finish)
            keys = SessionKeys(
                send = crypto.hkdf(material, th4, SESSION_I2R, KEY_LEN),
                receive = crypto.hkdf(material, th4, SESSION_R2I, KEY_LEN),
                channelBinding = crypto.hkdf(material, th4, BINDING, KEY_LEN),
                peer = responder,
                mode = mode,
                candidateRef = null
            )
            return finish
        } finally {
            kR.zero(); kI.zero(); material.zero()
        }
    }

    fun keys(): SessionKeys = checkNotNull(keys) { "handshake incomplete" }
}

class HandshakeResponder(
    private val crypto: CryptoApi,
    private val pq: PqCrypto,
    private val identity: Identity
) {
    private var candidate: PskCandidate? = null
    private var ikm: ByteArray? = null
    private var th3: ByteArray? = null
    private var kI: ByteArray? = null

    fun onHello(hello: ByteArray, candidates: List<PskCandidate>): ByteArray? {
        check(candidate == null) { "hello already processed" }
        if (hello.size != HELLO_LEN) return null
        val r = ByteReader(hello)
        if (r.u16() != HANDSHAKE_VERSION) return null
        val mode = runCatching { HandshakeMode.of(r.u8()) }.getOrNull() ?: return null
        val hint = r.bytes(HINT_LEN)
        val eI = r.bytes(X25519_LEN)
        val ek = r.bytes(MLKEM768_EK_LEN)
        val nonce = r.bytes(HS_NONCE_LEN)

        var match: PskCandidate? = null
        for (c in candidates) {
            if (c.mode != mode) continue
            val ok = crypto.constantTimeEquals(pskHint(crypto, c.psk, mode, nonce, eI), hint)
            if (ok && match == null) match = c
        }
        val chosen = match ?: return null

        val x = crypto.generateAgreementKeyPair()
        val ssX = runCatching { crypto.keyAgreement(x.privateKey, eI) }.getOrNull() ?: return null
        val enc = runCatching { pq.mlkemEncapsulate(ek) }.getOrNull() ?: return null
        val material = concat(ssX, enc.sharedSecret, chosen.psk)
        ssX.zero(); enc.sharedSecret.zero(); x.privateKey.zero()

        val th1 = crypto.hash(HS_TAG + hello)
        val th2 = crypto.hash(concat(th1, x.publicKey, enc.ciphertext))
        val kR = crypto.hkdf(material, th2, HS_R, KEY_LEN)
        val me = chosen.responderIdentity ?: identity
        val sigR = me.sign(crypto, pq, authMessage('R', th2))
        val sealedR = crypto.aeadSeal(kR, ZERO_NONCE, me.public.encoded() + sigR, th2)
        kR.zero()

        candidate = chosen
        ikm = material
        kI = crypto.hkdf(material, th2, HS_I, KEY_LEN)
        th3 = crypto.hash(th2 + sealedR)
        return concat(x.publicKey, enc.ciphertext, sealedR)
    }

    fun onFinish(finish: ByteArray): SessionKeys {
        val chosen = checkNotNull(candidate) { "hello not processed" }
        val material = checkNotNull(ikm)
        val transcript = checkNotNull(th3)
        val key = checkNotNull(kI)
        try {
            protocol(finish.size == FINISH_LEN) { "finish length" }
            val authI = crypto.aeadOpen(key, ZERO_NONCE, finish, transcript)
                ?: throw ProtocolException("initiator authentication failed")
            val ar = ByteReader(authI)
            val initiator = PublicIdentity.decode(ar.bytes(PUBLIC_IDENTITY_LEN))
            val sigI = ar.bytes(DUAL_SIG_LEN)
            ar.end()
            protocol(initiator.verify(crypto, pq, authMessage('I', transcript), sigI)) { "initiator signature invalid" }
            chosen.expectedPeer?.let { expected ->
                protocol(initiator.sameAs(crypto, expected)) { "initiator is not the paired device" }
            }
            val th4 = crypto.hash(transcript + finish)
            return SessionKeys(
                send = crypto.hkdf(material, th4, SESSION_R2I, KEY_LEN),
                receive = crypto.hkdf(material, th4, SESSION_I2R, KEY_LEN),
                channelBinding = crypto.hkdf(material, th4, BINDING, KEY_LEN),
                peer = initiator,
                mode = chosen.mode,
                candidateRef = chosen.ref
            )
        } finally {
            material.zero(); key.zero()
            ikm = null; kI = null
        }
    }
}
