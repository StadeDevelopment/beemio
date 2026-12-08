package dev.stade.beemio.crypto

internal actual fun platformCryptoProvider(): CryptoApi = JvmCrypto()
