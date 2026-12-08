package dev.stade.beemio.crypto

import dev.stade.beemio.core.Identity
import dev.stade.beemio.service.LocalSnapshot
import dev.stade.beemio.service.LocalState
import dev.stade.beemio.service.OpaqueLocalIdentity
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OpaqueIdentityMigrationTest {
    @Test
    fun authenticatedLegacyStateMigratesWithoutChangingTheIdentity() {
        val crypto = JvmCrypto()
        val pq = JvmPqCrypto()
        val original = Identity.generate(crypto, pq)
        val legacy = Base64.getEncoder().encodeToString(original.exportSecret())
        val before = """{"identity":"$legacy","label":"fixture"}""".encodeToByteArray()
        val key = ByteArray(32) { 19 }
        val transcript = "beemio-v1 fixture transcript".encodeToByteArray()
        val migrated = LocalState.decode(before, key)
        try {
            assertContentEquals(original.public.encoded(), migrated.identity.public.encoded())
            assertFails { migrated.identity.exportSecret() }
            val bytes = LocalState.encode(migrated, key)
            assertFalse(bytes.decodeToString().contains(legacy))
            assertFails { LocalState.decode(bytes, ByteArray(32) { 21 }) }
            val opened = LocalState.decode(bytes, key)
            try {
                assertContentEquals(original.public.encoded(), opened.identity.public.encoded())
                assertTrue(original.public.verify(crypto, pq, transcript, opened.identity.sign(crypto, pq, transcript)))
            } finally {
                opened.identity.wipe()
            }
        } finally {
            migrated.identity.wipe()
            original.wipe()
        }
    }

    @Test
    fun newOpaqueIdentityDoesNotAllowPrivateExport() {
        val identity = OpaqueLocalIdentity.generate()
        try {
            assertFails { identity.exportSecret() }
            val key = ByteArray(32) { 8 }
            val encoded = LocalState.encode(LocalSnapshot(identity, "new", emptyList()), key)
            val reopened = LocalState.decode(encoded, key)
            try {
                assertContentEquals(identity.public.encoded(), reopened.identity.public.encoded())
            } finally {
                reopened.identity.wipe()
            }
        } finally {
            identity.wipe()
        }
    }
}
