package dev.stade.beemio.crypto

import dev.stade.core.BeemioV1KeyPair
import dev.stade.core.Blake2b256Stream
import dev.stade.core.CompatibilityDigest.BLAKE2B256
import dev.stade.core.PackagedCoreNative
import dev.stade.core.beemioV1Ed25519Sign
import dev.stade.core.beemioV1Ed25519Verify
import dev.stade.core.beemioV1GenerateEd25519
import dev.stade.core.beemioV1GenerateMlDsa65
import dev.stade.core.beemioV1GenerateMlKem768
import dev.stade.core.beemioV1GenerateX25519
import dev.stade.core.beemioV1MlDsa65Sign
import dev.stade.core.beemioV1MlDsa65Verify
import dev.stade.core.beemioV1MlKem768Decapsulate
import dev.stade.core.blake2b256
import dev.stade.core.compatibilityChacha20Poly1305Open
import dev.stade.core.compatibilityChacha20Poly1305Seal
import dev.stade.core.compatibilityHkdf
import dev.stade.core.compatibilityHmac
import dev.stade.core.compatibilityMlKem768Encapsulate
import dev.stade.core.compatibilityX25519Agree

private class CoreDesktopCrypto : CryptoApi by JvmCrypto() {
    init { PackagedCoreNative.loaded }

    override fun generateSigningKeyPair(): KeyPair = beemioV1GenerateEd25519().toProduct()

    override fun generateAgreementKeyPair(): KeyPair = beemioV1GenerateX25519().toProduct()

    override fun sign(privateKey: ByteArray, data: ByteArray): ByteArray =
        beemioV1Ed25519Sign(privateKey, data)

    override fun verify(publicKey: ByteArray, data: ByteArray, signature: ByteArray): Boolean =
        beemioV1Ed25519Verify(publicKey, data, signature)

    override fun keyAgreement(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray =
        compatibilityX25519Agree(privateKey, peerPublicKey)

    override fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        compatibilityHmac(BLAKE2B256, key, data)

    override fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 0..8160)
        return compatibilityHkdf(BLAKE2B256, secret, salt, info, length.toUShort())
    }

    override fun aeadSeal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, associatedData: ByteArray): ByteArray =
        compatibilityChacha20Poly1305Seal(key, nonce, plaintext, associatedData)

    override fun aeadOpen(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, associatedData: ByteArray): ByteArray? {
        if (key.size != 32 || nonce.size != 12) return null
        return compatibilityChacha20Poly1305Open(key, nonce, ciphertext, associatedData)
    }

    override fun hash(data: ByteArray): ByteArray {
        if (data.size <= CHUNK_LIMIT) return blake2b256(data)
        Blake2b256Stream().use { stream ->
            updateStream(stream, data, 0, data.size)
            return stream.digestAndReset()
        }
    }

    override fun newHash(): IncrementalHash {
        val stream = Blake2b256Stream()
        return object : IncrementalHash {
            override fun update(data: ByteArray, offset: Int, length: Int) =
                updateStream(stream, data, offset, length)

            override fun digest(): ByteArray = stream.digestAndReset()
        }
    }

    private fun updateStream(stream: Blake2b256Stream, data: ByteArray, offset: Int, length: Int) {
        require(offset >= 0 && length >= 0 && offset <= data.size - length)
        val end = offset + length
        var start = offset
        while (start < end) {
            val next = start + minOf(CHUNK_LIMIT, end - start)
            stream.update(data.copyOfRange(start, next))
            start = next
        }
    }

    private companion object {
        const val CHUNK_LIMIT = 1024 * 1024
    }
}

private fun BeemioV1KeyPair.toProduct() = KeyPair(publicKey, privateKey)

private class CoreDesktopPq : PqCrypto {
    init { PackagedCoreNative.loaded }

    override fun generateMlKemKeyPair(): KeyPair = beemioV1GenerateMlKem768().toProduct()

    override fun generateMlDsaKeyPair(): KeyPair = beemioV1GenerateMlDsa65().toProduct()

    override fun mlkemEncapsulate(peerPublicKey: ByteArray): KemResult =
        compatibilityMlKem768Encapsulate(peerPublicKey).let { KemResult(it.ciphertext, it.sharedSecret) }

    override fun mlkemDecapsulate(privateKey: ByteArray, ciphertext: ByteArray): ByteArray =
        beemioV1MlKem768Decapsulate(privateKey, ciphertext)

    override fun signMlDsa(privateKey: ByteArray, publicKey: ByteArray, data: ByteArray): ByteArray =
        beemioV1MlDsa65Sign(privateKey, publicKey, data)

    override fun verifyMlDsa(publicKey: ByteArray, data: ByteArray, signature: ByteArray): Boolean =
        beemioV1MlDsa65Verify(publicKey, data, signature)
}

internal actual fun platformPqProvider(): PqCrypto = CoreDesktopPq()

internal actual fun platformCryptoProvider(): CryptoApi = CoreDesktopCrypto()

internal fun verifyPackagedCore() {
    val crypto = platformCryptoProvider()
    val digest = crypto.hash(byteArrayOf()).joinToString("") { "%02x".format(it.toInt() and 255) }
    check(digest == "0e5751c026e543b2e8ab2eb06099daa1d1e5df47778f7787faab45cdf12fe3a8") {
        "Packaged Stade Core returned an unexpected hash"
    }
    val data = ByteArray(1024 * 1024 + 17) { (it % 251).toByte() }
    val original = JvmCrypto()
    check(crypto.hash(data).contentEquals(original.hash(data)))
    val stream = crypto.newHash()
    stream.update(data, 5, 1024 * 1024 + 3)
    check(stream.digest().contentEquals(original.hash(data.copyOfRange(5, 1024 * 1024 + 8))))
    check(stream.digest().contentEquals(original.hash(byteArrayOf())))
}
