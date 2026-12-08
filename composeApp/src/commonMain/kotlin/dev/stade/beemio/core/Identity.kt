package dev.stade.beemio.core

import dev.stade.beemio.crypto.CryptoApi
import dev.stade.beemio.crypto.PqCrypto
import dev.stade.beemio.crypto.zero

const val ED25519_PK_LEN = 32
const val ED25519_SIG_LEN = 64
const val MLDSA65_PK_LEN = 1952
const val MLDSA65_SIG_LEN = 3309
const val PUBLIC_IDENTITY_LEN = ED25519_PK_LEN + MLDSA65_PK_LEN
const val DUAL_SIG_LEN = ED25519_SIG_LEN + MLDSA65_SIG_LEN
const val FINGERPRINT_LEN = 32

private val ID_TAG = "beemio-id-v1\u0000".encodeToByteArray()
private val FP_TAG = "beemio-fp-v1\u0000".encodeToByteArray()
private const val CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

class PublicIdentity(val ed25519: ByteArray, val mldsa65: ByteArray) {

    init {
        require(ed25519.size == ED25519_PK_LEN) { "ed25519 public key length" }
        require(mldsa65.size == MLDSA65_PK_LEN) { "ml-dsa-65 public key length" }
    }

    fun encoded(): ByteArray = ed25519 + mldsa65

    fun verify(crypto: CryptoApi, pq: PqCrypto, message: ByteArray, signature: ByteArray): Boolean {
        if (signature.size != DUAL_SIG_LEN) return false
        val ed = signature.copyOfRange(0, ED25519_SIG_LEN)
        val ml = signature.copyOfRange(ED25519_SIG_LEN, DUAL_SIG_LEN)
        val edOk = crypto.verify(ed25519, message, ed)
        val mlOk = pq.verifyMlDsa(mldsa65, message, ml)
        return edOk and mlOk
    }

    fun fingerprint(crypto: CryptoApi): ByteArray = crypto.hash(FP_TAG + encoded())

    fun beemId(crypto: CryptoApi): String = beemIdOf(crypto.hash(ID_TAG + encoded()))

    fun sameAs(crypto: CryptoApi, other: PublicIdentity): Boolean =
        crypto.constantTimeEquals(encoded(), other.encoded())

    companion object {
        fun decode(bytes: ByteArray): PublicIdentity {
            protocol(bytes.size == PUBLIC_IDENTITY_LEN) { "public identity length" }
            return PublicIdentity(
                bytes.copyOfRange(0, ED25519_PK_LEN),
                bytes.copyOfRange(ED25519_PK_LEN, PUBLIC_IDENTITY_LEN)
            )
        }
    }
}

internal interface OpaqueIdentitySigner {
    fun sign(message: ByteArray): ByteArray
    fun seal(key: ByteArray): ByteArray
    fun close()
}

class Identity private constructor(
    private val ed25519Private: ByteArray?,
    private val mldsa65Private: ByteArray?,
    val public: PublicIdentity,
    private val opaque: OpaqueIdentitySigner?
) {
    constructor(ed25519Private: ByteArray, mldsa65Private: ByteArray, public: PublicIdentity) :
        this(ed25519Private, mldsa65Private, public, null)

    internal constructor(public: PublicIdentity, opaque: OpaqueIdentitySigner) :
        this(null, null, public, opaque)

    internal fun sealOpaque(key: ByteArray): ByteArray = checkNotNull(opaque).seal(key)

    fun sign(crypto: CryptoApi, pq: PqCrypto, message: ByteArray): ByteArray {
        opaque?.let { return it.sign(message) }
        val ed = crypto.sign(checkNotNull(ed25519Private), message)
        val ml = pq.signMlDsa(checkNotNull(mldsa65Private), public.mldsa65, message)
        check(ed.size == ED25519_SIG_LEN && ml.size == MLDSA65_SIG_LEN) { "unexpected signature size" }
        return ed + ml
    }

    fun exportSecret(): ByteArray =
        ByteWriter().shortBytes(checkNotNull(ed25519Private)).shortBytes(checkNotNull(mldsa65Private)).bytes(public.encoded()).toByteArray()

    fun wipe() {
        opaque?.close()
        ed25519Private?.zero()
        mldsa65Private?.zero()
    }

    companion object {
        fun generate(crypto: CryptoApi, pq: PqCrypto): Identity {
            val ed = crypto.generateSigningKeyPair()
            val ml = pq.generateMlDsaKeyPair()
            return Identity(ed.privateKey, ml.privateKey, PublicIdentity(ed.publicKey, ml.publicKey))
        }

        fun importSecret(bytes: ByteArray): Identity {
            val r = ByteReader(bytes)
            val ed = r.shortBytes()
            val ml = r.shortBytes()
            val pub = PublicIdentity.decode(r.bytes(PUBLIC_IDENTITY_LEN))
            r.end()
            return Identity(ed, ml, pub)
        }
    }
}

internal fun beemIdOf(digest: ByteArray): String {
    var bits = 0L
    for (i in 0 until 8) bits = (bits shl 8) or (digest[i].toLong() and 0xFF)
    val chars = CharArray(12)
    for (i in 0 until 12) {
        val shift = 64 - 5 * (i + 1)
        chars[i] = CROCKFORD[((bits ushr shift) and 0x1F).toInt()]
    }
    val s = chars.concatToString()
    return "BEEM-${s.substring(0, 4)}-${s.substring(4, 8)}-${s.substring(8, 12)}"
}
