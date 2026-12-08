package dev.stade.beemio.crypto

internal actual fun platformCryptoProvider(): CryptoApi = JvmCrypto()

internal actual fun platformPqProvider(): PqCrypto = JvmPqCrypto()
