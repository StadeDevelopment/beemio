package dev.stade.beemio.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.stade.beemio.service.writePrivately
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val ALIAS = "beemio.device.v1"
private const val IV_LEN = 12

private class AndroidKeystoreStore(private val file: File) : DeviceKeyStore {
    override val kind = DeviceKeyKind.AndroidKeystore

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun existingKey(): SecretKey? = (keyStore().getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey

    private fun generate(strongBox: Boolean): SecretKey {
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .apply { if (strongBox && Build.VERSION.SDK_INT >= 28) setIsStrongBoxBacked(true) }
            .build()
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(spec)
        return gen.generateKey()
    }

    override fun load(): ByteArray? {
        val key = runCatching { existingKey() }.getOrNull() ?: return null
        val blob = file.takeIf { it.isFile }?.readBytes() ?: return null
        if (blob.size <= IV_LEN) return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob.copyOfRange(0, IV_LEN)))
            cipher.doFinal(blob.copyOfRange(IV_LEN, blob.size))
        }.getOrNull()?.takeIf { it.size == DEVICE_SECRET_LEN }
    }

    override fun create(): ByteArray {
        runCatching { keyStore().deleteEntry(ALIAS) }
        val key = runCatching { generate(strongBox = true) }.getOrElse { generate(strongBox = false) }
        val secret = freshDeviceSecret()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val sealed = cipher.iv + cipher.doFinal(secret)
        writePrivately(file, sealed)
        check(load()?.contentEquals(secret) == true) { "keystore did not return the device key" }
        return secret
    }

    override fun delete() {
        runCatching { keyStore().deleteEntry(ALIAS) }
        file.delete()
    }
}

actual fun platformDeviceKeyStores(appDir: File): List<DeviceKeyStore> =
    listOf(AndroidKeystoreStore(File(appDir, "device.sealed")), FileDeviceKeyStore(File(appDir, "device.key")))
