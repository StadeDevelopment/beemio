package dev.stade.beemio.release

import dev.stade.beemio.crypto.platformCrypto
import dev.stade.beemio.crypto.platformPq
import dev.stade.beemio.update.RELEASE_MANIFEST_NAME
import dev.stade.beemio.update.RELEASE_SIGNATURE_NAME
import dev.stade.beemio.update.ReleaseAsset
import dev.stade.beemio.update.ReleaseManifest
import dev.stade.beemio.update.ReleaseSignature
import dev.stade.beemio.update.ReleaseSigningKeys
import dev.stade.beemio.update.bytesToHex
import dev.stade.beemio.update.hexToBytes
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.system.exitProcess

private val crypto = platformCrypto()
private val pq = platformPq()

fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "keygen" -> keygen(File(args.getOrNull(1) ?: usage()), File(args.getOrNull(2) ?: usage()))
        "sign" -> sign(args.getOrNull(1) ?: usage(), File(args.getOrNull(2) ?: usage()))
        "verify" -> verify(File(args.getOrNull(1) ?: usage()))
        else -> usage()
    }
}

private fun usage(): Nothing {
    System.err.println("releaseTool keygen <private-key-file> <ReleaseKeys.kt>")
    System.err.println("releaseTool sign <version> <dir>      (key from BEEMIO_RELEASE_KEY)")
    System.err.println("releaseTool verify <dir>")
    exitProcess(2)
}

private fun keygen(keyFile: File, keysSource: File) {
    if (keyFile.exists()) {
        System.err.println("$keyFile already exists; refusing to overwrite a release key")
        exitProcess(1)
    }
    val ed = crypto.generateSigningKeyPair()
    val ml = pq.generateMlDsaKeyPair()
    keyFile.parentFile?.mkdirs()
    keyFile.writeText(listOf(ed.privateKey, ed.publicKey, ml.privateKey, ml.publicKey).joinToString(":") { bytesToHex(it) })
    runCatching { Files.setPosixFilePermissions(keyFile.toPath(), PosixFilePermissions.fromString("rw-------")) }
    keysSource.writeText(
        "package dev.stade.beemio.update\n\n" +
            "const val RELEASE_ED25519_PUBLIC = \"${bytesToHex(ed.publicKey)}\"\n\n" +
            "const val RELEASE_MLDSA_PUBLIC = \"${bytesToHex(ml.publicKey)}\"\n"
    )
    println("private key: ${keyFile.absolutePath}")
    println("public keys: ${keysSource.absolutePath}")
}

private fun loadKeys(): ReleaseSigningKeys {
    val raw = System.getenv("BEEMIO_RELEASE_KEY")?.trim()
    if (raw.isNullOrEmpty()) {
        System.err.println("BEEMIO_RELEASE_KEY is not set")
        exitProcess(1)
    }
    val parts = raw.split(':').map { hexToBytes(it) }
    require(parts.size == 4) { "BEEMIO_RELEASE_KEY has the wrong format" }
    return ReleaseSigningKeys(parts[0], parts[1], parts[2], parts[3])
}

private fun blake(file: File): String {
    val h = crypto.newHash()
    file.inputStream().use { input ->
        val buf = ByteArray(1 shl 20)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            h.update(buf, 0, n)
        }
    }
    return bytesToHex(h.digest())
}

private fun assetsIn(dir: File): List<File> =
    dir.listFiles().orEmpty().filter { it.isFile && it.name != RELEASE_MANIFEST_NAME && it.name != RELEASE_SIGNATURE_NAME }.sortedBy { it.name }

private fun sign(version: String, dir: File) {
    val keys = loadKeys()
    val manifest = ReleaseManifest(version.removePrefix("v"), assetsIn(dir).map { ReleaseAsset(it.name, it.length(), blake(it)) })
    val text = manifest.render()
    check(ReleaseManifest.parse(text) != null) { "manifest does not parse back; check the asset names" }
    val bytes = text.encodeToByteArray()
    val signature = ReleaseSignature.sign(crypto, pq, keys, bytes)
    check(ReleaseSignature.verify(crypto, pq, bytes, signature, keys.ed25519Public, keys.mldsaPublic)) { "signature does not verify" }
    File(dir, RELEASE_MANIFEST_NAME).writeBytes(bytes)
    File(dir, RELEASE_SIGNATURE_NAME).writeBytes(signature)
    print(text)
}

private fun verify(dir: File) {
    val bytes = File(dir, RELEASE_MANIFEST_NAME).readBytes()
    val signature = File(dir, RELEASE_SIGNATURE_NAME).readBytes()
    if (!ReleaseSignature.verify(crypto, pq, bytes, signature)) {
        System.err.println("signature does not match the keys built into the app")
        exitProcess(1)
    }
    val manifest = ReleaseManifest.parse(bytes.decodeToString()) ?: run {
        System.err.println("manifest does not parse")
        exitProcess(1)
    }
    for (asset in manifest.assets) {
        val f = File(dir, asset.name)
        check(f.length() == asset.size && blake(f) == asset.hash) { "${asset.name} does not match the manifest" }
    }
    println("ok: ${manifest.version}, ${manifest.assets.size} assets")
}
