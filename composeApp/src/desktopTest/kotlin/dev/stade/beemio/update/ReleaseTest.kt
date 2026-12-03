package dev.stade.beemio.update

import dev.stade.beemio.crypto
import dev.stade.beemio.pq
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReleaseTest {

    private val keys by lazy {
        val ed = crypto.generateSigningKeyPair()
        val ml = pq.generateMlDsaKeyPair()
        ReleaseSigningKeys(ed.privateKey, ed.publicKey, ml.privateKey, ml.publicKey)
    }

    private val manifest = ReleaseManifest(
        "0.2.0",
        listOf(
            ReleaseAsset("Beemio-0.2.0.apk", 31_000_000, "a".repeat(64)),
            ReleaseAsset("Beemio-0.2.0.dmg", 120_000_000, "b".repeat(64))
        )
    )

    private fun verify(bytes: ByteArray, sig: ByteArray) =
        ReleaseSignature.verify(crypto, pq, bytes, sig, keys.ed25519Public, keys.mldsaPublic)

    @Test
    fun aSignedManifestVerifiesAndParses() {
        val bytes = manifest.render().encodeToByteArray()
        val sig = ReleaseSignature.sign(crypto, pq, keys, bytes)
        assertTrue(verify(bytes, sig))
        val parsed = assertNotNull(ReleaseManifest.parse(bytes.decodeToString()))
        assertEquals("0.2.0", parsed.version)
        assertEquals("Beemio-0.2.0.dmg", parsed.assetFor(".dmg")?.name)
        assertNull(parsed.assetFor(".exe"))
    }

    @Test
    fun bothSignaturesAreRequired() {
        val bytes = manifest.render().encodeToByteArray()
        val sig = ReleaseSignature.sign(crypto, pq, keys, bytes)
        val badClassical = sig.copyOf().also { it[3] = (it[3].toInt() xor 1).toByte() }
        val badQuantum = sig.copyOf().also { it[200] = (it[200].toInt() xor 1).toByte() }
        assertFalse(verify(bytes, badClassical))
        assertFalse(verify(bytes, badQuantum))
        assertFalse(verify(bytes, sig.copyOf(ED25519_SIG_LEN)))
        val tampered = manifest.render().replace("0.2.0", "9.9.9").encodeToByteArray()
        assertFalse(verify(tampered, sig))
    }

    @Test
    fun anotherKeyIsRejected() {
        val bytes = manifest.render().encodeToByteArray()
        val ed = crypto.generateSigningKeyPair()
        val ml = pq.generateMlDsaKeyPair()
        val other = ReleaseSignature.sign(crypto, pq, ReleaseSigningKeys(ed.privateKey, ed.publicKey, ml.privateKey, ml.publicKey), bytes)
        assertFalse(verify(bytes, other))
    }

    @Test
    fun theAppCarriesRealReleaseKeys() {
        assertEquals(64, RELEASE_ED25519_PUBLIC.length)
        assertEquals(1952 * 2, RELEASE_MLDSA_PUBLIC.length)
        val bytes = manifest.render().encodeToByteArray()
        assertFalse(ReleaseSignature.verify(crypto, pq, bytes, ReleaseSignature.sign(crypto, pq, keys, bytes)))
    }

    @Test
    fun hostileManifestsAreRejected() {
        val ok = manifest.render()
        assertNull(ReleaseManifest.parse(ok.replace("beemio-release 1", "beemio-release 2")))
        assertNull(ReleaseManifest.parse(ok.replace("Beemio-0.2.0.apk", "../../evil.apk")))
        assertNull(ReleaseManifest.parse(ok.replace("Beemio-0.2.0.apk", ".hidden")))
        assertNull(ReleaseManifest.parse(ok.replace("31000000", "-1")))
        assertNull(ReleaseManifest.parse(ok.replace("31000000", "900000000000")))
        assertNull(ReleaseManifest.parse(ok.replace("a".repeat(64), "A".repeat(64))))
        assertNull(ReleaseManifest.parse(ok + "asset Beemio-0.2.0.apk 1 " + "c".repeat(64) + "\n"))
        assertNull(ReleaseManifest.parse(ok.replace("version 0.2.0", "version 0.2.0-beta")))
        assertNull(ReleaseManifest.parse(ok + "extra line\n"))
    }

    @Test
    fun versionsCompareNumerically() {
        assertTrue(isNewerVersion("0.1.0", "0.2.0"))
        assertTrue(isNewerVersion("0.9.0", "0.10.0"))
        assertTrue(isNewerVersion("1.0", "1.0.1"))
        assertFalse(isNewerVersion("0.2.0", "0.2.0"))
        assertFalse(isNewerVersion("0.2.0", "0.1.9"))
        assertFalse(isNewerVersion("v1.2.3", "1.2.3"))
    }
}
