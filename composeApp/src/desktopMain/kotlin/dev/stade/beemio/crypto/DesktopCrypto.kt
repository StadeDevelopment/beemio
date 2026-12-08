package dev.stade.beemio.crypto

import dev.stade.core.blake2b256

private class CoreDesktopCrypto : CryptoApi by JvmCrypto() {
    override fun hash(data: ByteArray): ByteArray = blake2b256(data)
}

internal actual fun platformCryptoProvider(): CryptoApi = CoreDesktopCrypto()
