package dev.stade.beemio.crypto

import dev.stade.beemio.core.Identity
import dev.stade.core.SdkException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CoreDesktopCryptoTest {
    @Test
    fun coreHashPreservesExistingIdentityAndFingerprint() {
        val bouncyCastle = JvmCrypto()
        val core = platformCrypto()
        val source = Identity.generate(bouncyCastle, platformPq())
        try {
            val stored = source.exportSecret()
            try {
                val restored = Identity.importSecret(stored)
                try {
                    assertContentEquals(stored, restored.exportSecret())
                    assertEquals(source.public.beemId(bouncyCastle), restored.public.beemId(core))
                    assertContentEquals(source.public.fingerprint(bouncyCastle), restored.public.fingerprint(core))
                    assertContentEquals(bouncyCastle.hash(ByteArray(0)), core.hash(ByteArray(0)))
                } finally {
                    restored.wipe()
                }
            } finally {
                stored.zero()
            }
        } finally {
            source.wipe()
        }
    }

    @Test
    fun coreHashStreamsInputBeyondTheSingleCallLimit() {
        val input = ByteArray(3 * 1024 * 1024 + 17) { (it * 31 + 7).toByte() }
        assertContentEquals(JvmCrypto().hash(input), platformCrypto().hash(input))
    }

    @Test
    fun coreStreamingHashRejectsAnOversizedSingleChunk() {
        assertFailsWith<SdkException> { dev.stade.core.blake2b256(ByteArray(1024 * 1024 + 1)) }
    }
}
