package dev.stade.beemio.crypto

import dev.stade.core.Blake2b256Stream
import dev.stade.core.blake2b256

import java.nio.file.Files
import java.security.MessageDigest

private object PackagedCoreNative {
    private const val OVERRIDE = "uniffi.component.stade_core_ffi.libraryOverride"
    private const val RESOURCE_ROOT = "/stade-core-native"

    val loaded: Unit by lazy {
        val expected = PackagedCoreNative::class.java.getResourceAsStream("$RESOURCE_ROOT/sha256.txt")
            ?.bufferedReader(Charsets.US_ASCII)?.use { it.readText().trim() }
            ?: error("Stade Core native checksum missing")
        require(expected.matches(Regex("[0-9a-f]{64}")))
        val libraryName = System.mapLibraryName("stade_core_ffi")
        val input = PackagedCoreNative::class.java.getResourceAsStream("$RESOURCE_ROOT/$libraryName")
            ?: error("Stade Core native library missing")
        val directory = Files.createTempDirectory("beemio-core-")
        val library = directory.resolve(libraryName)
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            input.use { native ->
                Files.newOutputStream(library, java.nio.file.StandardOpenOption.CREATE_NEW).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = native.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= 128L * 1024 * 1024)
                        hash.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            val actual = hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            check(actual == expected) { "Stade Core native checksum mismatch" }
            System.load(library.toString())
            System.setProperty(OVERRIDE, library.toString())
            directory.toFile().deleteOnExit()
            library.toFile().deleteOnExit()
        } catch (failure: Throwable) {
            runCatching { Files.deleteIfExists(library) }.onFailure(failure::addSuppressed)
            runCatching { Files.deleteIfExists(directory) }.onFailure(failure::addSuppressed)
            throw failure
        }
    }
}

private class CoreDesktopCrypto : CryptoApi by JvmCrypto() {
    override fun hash(data: ByteArray): ByteArray {
        PackagedCoreNative.loaded
        if (data.size <= CHUNK_LIMIT) return blake2b256(data)
        Blake2b256Stream().use { stream ->
            updateStream(stream, data, 0, data.size)
            return stream.digestAndReset()
        }
    }

    override fun newHash(): IncrementalHash {
        PackagedCoreNative.loaded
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
