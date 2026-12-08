package dev.stade.beemio.crypto

import dev.stade.beemio.requireAppContext
import java.io.File

private object AndroidCoreNative {
    val loaded: Unit by lazy<Unit> {
        val directory = requireAppContext().applicationInfo.nativeLibraryDir
        val library = File(directory, System.mapLibraryName("stade_core_ffi"))
        check(library.isFile) { "Beemio packaged Stade Core binary missing" }
        System.load(library.absolutePath)
        System.setProperty("uniffi.component.stade_core_ffi.libraryOverride", library.absolutePath)
    }
}

internal actual fun ensureCoreNative() { AndroidCoreNative.loaded }

internal actual fun platformCryptoProvider(): CryptoApi = CoreCrypto()

internal actual fun platformPqProvider(): PqCrypto = CorePq()
