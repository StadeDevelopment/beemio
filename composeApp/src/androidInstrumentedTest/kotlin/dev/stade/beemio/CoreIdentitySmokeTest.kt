package dev.stade.beemio

import androidx.test.platform.app.InstrumentationRegistry
import dev.stade.beemio.crypto.KdfParams
import dev.stade.beemio.crypto.platformCrypto
import dev.stade.beemio.crypto.platformPq
import dev.stade.beemio.security.AppVault
import dev.stade.beemio.security.UnlockResult
import dev.stade.beemio.security.platformDeviceKeyStores
import dev.stade.beemio.service.LocalSnapshot
import dev.stade.beemio.service.LocalState
import dev.stade.beemio.service.OpaqueLocalIdentity
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CoreIdentitySmokeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.filesDir, "synthetic-core-identity")
    private val crypto = platformCrypto()
    private val pq = platformPq()
    private val pin = "529736"

    private fun vault(): AppVault {
        check(context.packageName == "dev.stade.beemio.coresmoke")
        return AppVault(directory, crypto, platformDeviceKeyStores(directory), KdfParams.Interactive)
    }

    @Test
    fun save() {
        val vault = vault()
        check(!vault.isSetUp())
        vault.setup(pin)
        val identity = OpaqueLocalIdentity.generate()
        try {
            vault.withIdentityWrappingKey { key ->
                vault.writeState(LocalState.encode(LocalSnapshot(identity, "synthetic", emptyList()), key))
            }
            File(directory, "expected-public").writeBytes(identity.public.encoded())
        } finally {
            identity.wipe()
            vault.lock()
        }
    }

    @Test
    fun restoreAndDelete() {
        val vault = vault()
        assertEquals(UnlockResult.Success, vault.unlock(pin))
        val snapshot = vault.withIdentityWrappingKey { key -> LocalState.decode(checkNotNull(vault.readState()), key) }
        try {
            assertContentEquals(File(directory, "expected-public").readBytes(), snapshot.identity.public.encoded())
            val message = "synthetic native signing smoke".encodeToByteArray()
            val signature = snapshot.identity.sign(crypto, pq, message)
            assertTrue(snapshot.identity.public.verify(crypto, pq, message, signature))
            assertFalse(snapshot.identity.public.verify(crypto, pq, byteArrayOf(1), signature))
        } finally {
            snapshot.identity.wipe()
            vault.wipe()
        }
        assertFalse(vault.isSetUp())
        File(directory, "expected-public").delete()
    }
}
