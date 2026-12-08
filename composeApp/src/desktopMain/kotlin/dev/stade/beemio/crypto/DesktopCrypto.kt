package dev.stade.beemio.crypto

import dev.stade.core.PackagedCoreNative

internal actual fun ensureCoreNative() { PackagedCoreNative.loaded }

internal actual fun platformPqProvider(): PqCrypto = CorePq()

internal actual fun platformCryptoProvider(): CryptoApi = CoreCrypto()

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
