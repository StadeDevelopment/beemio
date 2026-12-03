package dev.stade.beemio.security

import dev.stade.beemio.service.writePrivately
import java.io.File
import java.security.SecureRandom

const val DEVICE_SECRET_LEN = 32

enum class DeviceKeyKind(val id: String) {
    AndroidKeystore("android-keystore"),
    MacKeychain("macos-keychain"),
    WindowsDpapi("windows-dpapi"),
    SecretService("secret-service"),
    File("file");

    companion object {
        fun of(id: String): DeviceKeyKind? = entries.firstOrNull { it.id == id }
    }
}

interface DeviceKeyStore {
    val kind: DeviceKeyKind
    fun load(): ByteArray?
    fun create(): ByteArray
    fun delete()
}

internal fun freshDeviceSecret(): ByteArray = ByteArray(DEVICE_SECRET_LEN).also { SecureRandom().nextBytes(it) }

class FileDeviceKeyStore(private val file: File) : DeviceKeyStore {
    override val kind = DeviceKeyKind.File

    override fun load(): ByteArray? = file.takeIf { it.isFile }?.readBytes()?.takeIf { it.size == DEVICE_SECRET_LEN }

    override fun create(): ByteArray {
        val secret = freshDeviceSecret()
        writePrivately(file, secret)
        return secret
    }

    override fun delete() {
        if (file.exists()) {
            runCatching { file.writeBytes(ByteArray(file.length().toInt())) }
            file.delete()
        }
    }
}

expect fun platformDeviceKeyStores(appDir: File): List<DeviceKeyStore>
