package dev.stade.beemio.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreWireCompatibilityTest {
    private val message = "synthetic Beemio transcript".encodeToByteArray()
    private val changed = message.copyOf().also { it[0] = 0 }
    private val native = platformCrypto()
    private val legacy = JvmCrypto()

    @Test
    fun digestProfilesAndAeadFramesAreCompatible() {
        val key = ByteArray(32) { it.toByte() }
        val nonce = ByteArray(12) { (it + 8).toByte() }
        val salt = "existing salt".encodeToByteArray()
        val aad = "existing header".encodeToByteArray()
        for (hmacKey in listOf(byteArrayOf(), key, ByteArray(129) { 17 })) {
            assertContentEquals(legacy.hmac(hmacKey, message), native.hmac(hmacKey, message))
        }
        for (hkdfSalt in listOf(byteArrayOf(), salt)) {
            assertContentEquals(legacy.hkdf(key, hkdfSalt, aad, 96), native.hkdf(key, hkdfSalt, aad, 96))
        }
        for (data in listOf(byteArrayOf(), message, ByteArray(2_400_000) { it.toByte() })) {
            val rust = native.aeadSeal(key, nonce, data, aad)
            val bc = legacy.aeadSeal(key, nonce, data, aad)
            assertContentEquals(bc, rust)
            assertContentEquals(data, legacy.aeadOpen(key, nonce, rust, aad))
            assertContentEquals(data, native.aeadOpen(key, nonce, bc, aad))
            assertNull(native.aeadOpen(key, nonce, bc, changed))
        }
    }

    @Test
    fun ed25519AndX25519AcceptExistingAndNewKeys() {
        for (owner in listOf(native.generateSigningKeyPair(), legacy.generateSigningKeyPair())) {
            val rust = native.sign(owner.privateKey, message)
            assertContentEquals(legacy.sign(owner.privateKey, message), rust)
            assertTrue(legacy.verify(owner.publicKey, message, rust))
            assertTrue(native.verify(owner.publicKey, message, rust))
            assertFalse(native.verify(owner.publicKey, changed, rust))
        }
        val first = native.generateAgreementKeyPair()
        val second = legacy.generateAgreementKeyPair()
        assertContentEquals(
            legacy.keyAgreement(second.privateKey, first.publicKey),
            native.keyAgreement(first.privateKey, second.publicKey)
        )
        assertFails { native.keyAgreement(first.privateKey, ByteArray(32)) }
    }

    @Test
    fun mlKemAcceptsExpandedKeysFromBothProviders() {
        val rust = platformPq()
        val bc = JvmPqCrypto()
        for (owner in listOf(rust.generateMlKemKeyPair(), bc.generateMlKemKeyPair())) {
            val rustOutbound = rust.mlkemEncapsulate(owner.publicKey)
            val bcOutbound = bc.mlkemEncapsulate(owner.publicKey)
            assertContentEquals(rustOutbound.sharedSecret, bc.mlkemDecapsulate(owner.privateKey, rustOutbound.ciphertext))
            assertContentEquals(bcOutbound.sharedSecret, rust.mlkemDecapsulate(owner.privateKey, bcOutbound.ciphertext))
            assertFails { rust.mlkemDecapsulate(owner.privateKey, bcOutbound.ciphertext.copyOf(12)) }
            val corrupted = owner.privateKey.copyOf().also { it[0] = -1; it[1] = -1 }
            assertFails { rust.mlkemDecapsulate(corrupted, bcOutbound.ciphertext) }
        }
    }

    @Test
    fun mlDsaAcceptsExpandedKeysAndPreservesExistingTranscript() {
        val rust = platformPq()
        val bc = JvmPqCrypto()
        for (owner in listOf(rust.generateMlDsaKeyPair(), bc.generateMlDsaKeyPair())) {
            val rustSignature = rust.signMlDsa(owner.privateKey, owner.publicKey, message)
            val bcSignature = bc.signMlDsa(owner.privateKey, owner.publicKey, message)
            assertTrue(bc.verifyMlDsa(owner.publicKey, message, rustSignature))
            assertTrue(rust.verifyMlDsa(owner.publicKey, message, bcSignature))
            assertFalse(rust.verifyMlDsa(owner.publicKey, changed, bcSignature))
            val other = bc.generateMlDsaKeyPair()
            assertFails { rust.signMlDsa(owner.privateKey, other.publicKey, message) }
        }
    }
}
