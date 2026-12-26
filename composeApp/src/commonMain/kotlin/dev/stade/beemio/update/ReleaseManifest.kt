package dev.stade.beemio.update

import dev.stade.beemio.crypto.CryptoApi
import dev.stade.beemio.crypto.PqCrypto

const val RELEASE_REPO = "StadeDevelopment/beemio"
const val RELEASE_MANIFEST_NAME = "beemio-release.txt"
const val RELEASE_SIGNATURE_NAME = "beemio-release.sig"
const val MAX_MANIFEST_BYTES = 64L * 1024
const val MAX_SIGNATURE_BYTES = 8L * 1024
const val MAX_ASSET_BYTES = 800L * 1024 * 1024
const val ED25519_SIG_LEN = 64

private const val MANIFEST_HEADER = "beemio-release 1"
private val SIGNING_CONTEXT = "Beemio release manifest v1\u0000".encodeToByteArray()
private val ASSET_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._+-]{0,127}$")
private val VERSION = Regex("^[0-9]+(\\.[0-9]+){1,3}$")

const val INTEL_MAC_INSTALLER_MARKER = "-intel-"

fun isIntelMac(osName: String, osArch: String): Boolean =
    osName.lowercase().let { it.contains("mac") || it.contains("darwin") } && osArch.lowercase() in setOf("x86_64", "amd64")

class ReleaseAsset(val name: String, val size: Long, val hash: String)

class ReleaseManifest(val version: String, val assets: List<ReleaseAsset>) {

    fun render(): String = buildString {
        append(MANIFEST_HEADER).append('\n')
        append("version ").append(version).append('\n')
        assets.forEach { append("asset ").append(it.name).append(' ').append(it.size).append(' ').append(it.hash).append('\n') }
    }

    fun assetFor(suffix: String, intelMac: Boolean = false): ReleaseAsset? = assets.firstOrNull {
        val name = it.name.lowercase()
        name.endsWith(suffix) && (suffix != ".dmg" || name.contains(INTEL_MAC_INSTALLER_MARKER) == intelMac)
    }

    companion object {
        fun parse(text: String): ReleaseManifest? {
            val lines = text.split('\n').filter { it.isNotEmpty() }
            if (lines.firstOrNull() != MANIFEST_HEADER) return null
            var version: String? = null
            val assets = mutableListOf<ReleaseAsset>()
            for (line in lines.drop(1)) {
                val parts = line.split(' ')
                when {
                    parts.size == 2 && parts[0] == "version" && version == null && VERSION.matches(parts[1]) -> version = parts[1]
                    parts.size == 4 && parts[0] == "asset" -> {
                        val size = parts[2].toLongOrNull() ?: return null
                        if (!ASSET_NAME.matches(parts[1]) || size !in 1..MAX_ASSET_BYTES) return null
                        if (parts[3].length != 64 || parts[3].any { it !in "0123456789abcdef" }) return null
                        if (assets.any { it.name == parts[1] }) return null
                        assets += ReleaseAsset(parts[1], size, parts[3])
                    }
                    else -> return null
                }
            }
            return ReleaseManifest(version ?: return null, assets)
        }
    }
}

object ReleaseSignature {

    fun signedBytes(manifest: ByteArray): ByteArray = SIGNING_CONTEXT + manifest

    fun sign(crypto: CryptoApi, pq: PqCrypto, keys: ReleaseSigningKeys, manifest: ByteArray): ByteArray {
        val data = signedBytes(manifest)
        return crypto.sign(keys.ed25519Private, data) + pq.signMlDsa(keys.mldsaPrivate, keys.mldsaPublic, data)
    }

    fun verify(crypto: CryptoApi, pq: PqCrypto, manifest: ByteArray, signature: ByteArray,
               ed25519Public: ByteArray = hexToBytes(RELEASE_ED25519_PUBLIC), mldsaPublic: ByteArray = hexToBytes(RELEASE_MLDSA_PUBLIC)): Boolean {
        if (signature.size <= ED25519_SIG_LEN || ed25519Public.isEmpty() || mldsaPublic.isEmpty()) return false
        val data = signedBytes(manifest)
        val classical = crypto.verify(ed25519Public, data, signature.copyOfRange(0, ED25519_SIG_LEN))
        val quantum = pq.verifyMlDsa(mldsaPublic, data, signature.copyOfRange(ED25519_SIG_LEN, signature.size))
        return classical && quantum
    }
}

class ReleaseSigningKeys(val ed25519Private: ByteArray, val ed25519Public: ByteArray, val mldsaPrivate: ByteArray, val mldsaPublic: ByteArray)

fun hexToBytes(hex: String): ByteArray {
    val clean = hex.trim()
    require(clean.length % 2 == 0) { "hex length" }
    return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

fun bytesToHex(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

fun normalizeVersion(raw: String): String = raw.trim().removePrefix("v").removePrefix("V")

fun isNewerVersion(current: String, candidate: String): Boolean {
    val a = normalizeVersion(current).split('.').map { it.toIntOrNull() ?: 0 }
    val b = normalizeVersion(candidate).split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrElse(i) { 0 }
        val y = b.getOrElse(i) { 0 }
        if (x != y) return y > x
    }
    return false
}
