package dev.stade.beemio.update

import dev.stade.beemio.crypto.CryptoApi
import dev.stade.beemio.crypto.PqCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

interface PlatformInstaller {
    val assetSuffix: String?
    val intelMac: Boolean get() = false
    val updatesItself: Boolean get() = true
    fun install(file: File): Boolean
}

expect fun platformInstaller(): PlatformInstaller

class UpdateRejected(message: String) : Exception(message)

class Updater(
    private val crypto: CryptoApi,
    private val pq: PqCrypto,
    private val socks: () -> Pair<String, Int>?,
    private val installer: PlatformInstaller,
    private val workDir: File,
    private val currentVersion: String,
    private val repo: String = RELEASE_REPO
) {

    private val hosts = setOf("github.com", "githubusercontent.com")

    private fun client(): TorHttps {
        val (host, port) = socks() ?: throw UpdateRejected("tor")
        return TorHttps(host, port, hosts)
    }

    suspend fun check(): ReleaseManifest? {
        val http = client()
        val base = "https://github.com/$repo/releases/latest/download/"
        val manifestBytes = http.getBytes(base + RELEASE_MANIFEST_NAME, MAX_MANIFEST_BYTES)
        val signature = http.getBytes(base + RELEASE_SIGNATURE_NAME, MAX_SIGNATURE_BYTES)
        if (!ReleaseSignature.verify(crypto, pq, manifestBytes, signature)) throw UpdateRejected("signature")
        val manifest = ReleaseManifest.parse(manifestBytes.decodeToString()) ?: throw UpdateRejected("manifest")
        return manifest.takeIf { isNewerVersion(currentVersion, it.version) }
    }

    fun assetFor(manifest: ReleaseManifest): ReleaseAsset? = installer.assetSuffix?.let { manifest.assetFor(it, installer.intelMac) }

    suspend fun download(manifest: ReleaseManifest, onProgress: (Float) -> Unit): File {
        val asset = assetFor(manifest) ?: throw UpdateRejected("asset")
        val dir = File(workDir, "update").apply { deleteRecursively(); mkdirs() }
        val target = File(dir, asset.name)
        val hasher = crypto.newHash()
        val url = "https://github.com/$repo/releases/download/v${manifest.version}/${asset.name}"
        try {
            FileOutputStream(target).use { file ->
                val sink = object : OutputStream() {
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        hasher.update(b, off, len)
                        file.write(b, off, len)
                    }
                }
                val got = client().get(url, asset.size, sink) { done, _ -> onProgress((done.toFloat() / asset.size).coerceIn(0f, 1f)) }
                if (got != asset.size) throw UpdateRejected("size")
                file.fd.sync()
            }
            if (bytesToHex(hasher.digest()) != asset.hash) throw UpdateRejected("hash")
            return target
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
    }

    suspend fun install(file: File): Boolean = withContext(Dispatchers.IO) { installer.install(file) }

    fun clear() {
        File(workDir, "update").deleteRecursively()
    }
}
