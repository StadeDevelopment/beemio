package dev.stade.beemio.security

import com.sun.jna.platform.win32.Crypt32Util
import dev.stade.beemio.crypto.hexToBytes
import dev.stade.beemio.crypto.toHex
import dev.stade.beemio.platformName
import dev.stade.beemio.service.writePrivately
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

private const val SERVICE = "dev.stade.beemio"

private class CommandResult(val code: Int, val out: String)

private fun run(command: List<String>, stdin: String? = null): CommandResult? = runCatching {
    val process = ProcessBuilder(command).redirectErrorStream(false).start()
    process.outputStream.use { os -> if (stdin != null) os.write(stdin.toByteArray()) }
    val out = process.inputStream.bufferedReader().readText()
    process.errorStream.close()
    if (!process.waitFor(15, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        return@runCatching null
    }
    CommandResult(process.exitValue(), out)
}.getOrNull()

private fun accountFor(appDir: File): String =
    MessageDigest.getInstance("SHA-256").digest(appDir.canonicalPath.toByteArray()).copyOf(12).toHex()

private class MacKeychainStore(private val account: String) : DeviceKeyStore {
    override val kind = DeviceKeyKind.MacKeychain

    override fun load(): ByteArray? {
        val r = run(listOf("/usr/bin/security", "find-generic-password", "-a", account, "-s", SERVICE, "-w")) ?: return null
        if (r.code != 0) return null
        return runCatching { r.out.trim().hexToBytes() }.getOrNull()?.takeIf { it.size == DEVICE_SECRET_LEN }
    }

    override fun create(): ByteArray {
        val secret = freshDeviceSecret()
        val script = "add-generic-password -U -a $account -s $SERVICE -l Beemio -w ${secret.toHex()}\n"
        val r = run(listOf("/usr/bin/security", "-i"), stdin = script)
        check(r != null && r.code == 0) { "keychain refused the device key" }
        val back = load()
        check(back != null && back.contentEquals(secret)) { "keychain did not return the device key" }
        return secret
    }

    override fun delete() {
        run(listOf("/usr/bin/security", "delete-generic-password", "-a", account, "-s", SERVICE))
    }
}

private class SecretServiceStore(private val account: String) : DeviceKeyStore {
    override val kind = DeviceKeyKind.SecretService

    override fun load(): ByteArray? {
        val r = run(listOf("secret-tool", "lookup", "service", SERVICE, "account", account)) ?: return null
        if (r.code != 0) return null
        return runCatching { r.out.trim().hexToBytes() }.getOrNull()?.takeIf { it.size == DEVICE_SECRET_LEN }
    }

    override fun create(): ByteArray {
        val secret = freshDeviceSecret()
        val r = run(
            listOf("secret-tool", "store", "--label=Beemio", "service", SERVICE, "account", account),
            stdin = secret.toHex()
        )
        check(r != null && r.code == 0) { "secret service refused the device key" }
        val back = load()
        check(back != null && back.contentEquals(secret)) { "secret service did not return the device key" }
        return secret
    }

    override fun delete() {
        run(listOf("secret-tool", "clear", "service", SERVICE, "account", account))
    }
}

private class DpapiStore(private val file: File) : DeviceKeyStore {
    override val kind = DeviceKeyKind.WindowsDpapi

    override fun load(): ByteArray? {
        val blob = file.takeIf { it.isFile }?.readBytes() ?: return null
        return runCatching { Crypt32Util.cryptUnprotectData(blob) }.getOrNull()?.takeIf { it.size == DEVICE_SECRET_LEN }
    }

    override fun create(): ByteArray {
        val secret = freshDeviceSecret()
        writePrivately(file, Crypt32Util.cryptProtectData(secret))
        check(load()?.contentEquals(secret) == true) { "DPAPI did not return the device key" }
        return secret
    }

    override fun delete() {
        file.delete()
    }
}

actual fun platformDeviceKeyStores(appDir: File): List<DeviceKeyStore> {
    val account = accountFor(appDir)
    val fallback = FileDeviceKeyStore(File(appDir, "device.key"))
    return when (platformName) {
        "macos" -> listOf(MacKeychainStore(account), fallback)
        "windows" -> listOf(DpapiStore(File(appDir, "device.dpapi")), fallback)
        else -> listOf(SecretServiceStore(account), fallback)
    }
}
