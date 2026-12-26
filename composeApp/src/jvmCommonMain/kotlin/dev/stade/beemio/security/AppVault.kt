package dev.stade.beemio.security

import dev.stade.beemio.crypto.CryptoApi
import dev.stade.beemio.crypto.KdfParams
import dev.stade.beemio.crypto.hexToBytes
import dev.stade.beemio.crypto.toHex
import dev.stade.beemio.crypto.zero
import dev.stade.beemio.service.writePrivately
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

private const val META_VERSION = 1
private const val SALT_LEN = 16
private const val NONCE_LEN = 12
private const val KEY_LEN = 32
private val WRAP_INFO = "beemio vault wrap v1".encodeToByteArray()
private val DURESS_INFO = "beemio duress v1".encodeToByteArray()
private val DEK_AAD = "beemio-dek-v1".encodeToByteArray()
private val STATE_AAD = "beemio-state-v1".encodeToByteArray()
private val BIO_INFO = "beemio vault bio v1".encodeToByteArray()
private val BIO_AAD = "beemio-dek-bio-v1".encodeToByteArray()
const val PIN_REQUIRED_AFTER_MILLIS = 72L * 3600 * 1000
private const val CLOCK_TOLERANCE_MILLIS = 60_000L


@Serializable
private data class Kdf(val memoryKib: Int, val iterations: Int, val parallelism: Int, val salt: String) {
    fun params() = KdfParams(memoryKib, iterations, parallelism)
}

@Serializable
private data class Sealed(val nonce: String, val ciphertext: String)

@Serializable
private data class Duress(val kdf: Kdf, val tag: String)

@Serializable
private data class Meta(
    val version: Int = META_VERSION,
    val deviceKey: String,
    val kdf: Kdf,
    val wrappedDek: Sealed,
    val duress: Duress? = null,
    val failedAttempts: Int = 0,
    val lockoutUntilMillis: Long = 0,
    val biometric: Biometric? = null,
    val lastPinUnlockMillis: Long = 0
)

@Serializable
private data class Biometric(val salt: String, val wrappedDek: Sealed)

sealed interface UnlockResult {
    data object Success : UnlockResult
    data class Wrong(val lockoutUntilMillis: Long) : UnlockResult
    data class LockedOut(val untilMillis: Long) : UnlockResult
    data object Duress : UnlockResult
    data object DeviceKeyMissing : UnlockResult
    data object NotSetUp : UnlockResult
    data object PinRequired : UnlockResult
    data object BiometricRejected : UnlockResult
}

class AppVault(
    private val dir: File,
    private val crypto: CryptoApi,
    private val stores: List<DeviceKeyStore>,
    private val kdfParams: KdfParams,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val metaFile = File(dir, "vault.meta")
    private val stateFile = File(dir, "vault.bin")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()

    @Volatile private var dek: ByteArray? = null

    fun isSetUp(): Boolean = metaFile.isFile && metaFile.length() > 0

    fun isUnlocked(): Boolean = dek != null

    fun deviceKeyKind(): DeviceKeyKind? = readMeta()?.let { DeviceKeyKind.of(it.deviceKey) }

    fun lockoutUntilMillis(): Long = synchronized(lock) {
        runCatching { readSettledMeta() }.getOrElse { readMeta() }?.lockoutUntilMillis ?: 0L
    }

    private fun readSettledMeta(): Meta? {
        val meta = readMeta() ?: return null
        val longest = clock() + PinRules.lockoutSecondsAfter(meta.failedAttempts) * 1000
        if (meta.lockoutUntilMillis <= longest) return meta
        return meta.copy(lockoutUntilMillis = longest).also { writeMeta(it) }
    }

    private fun pinIsTooOld(meta: Meta): Boolean =
        clock() - meta.lastPinUnlockMillis !in -CLOCK_TOLERANCE_MILLIS..PIN_REQUIRED_AFTER_MILLIS

    fun hasDuressPin(): Boolean = readMeta()?.duress != null

    fun setup(pin: String) = synchronized(lock) {
        require(PinRules.check(pin) == null) { "pin rejected" }
        stores.forEach { runCatching { it.delete() } }
        var secret: ByteArray? = null
        var chosen: DeviceKeyStore? = null
        for (store in stores) {
            secret = runCatching { store.create() }.getOrNull()
            if (secret != null) {
                chosen = store
                break
            }
        }
        val device = checkNotNull(secret) { "no device key store is available" }
        val newDek = crypto.randomBytes(KEY_LEN)
        val salt = crypto.randomBytes(SALT_LEN)
        val wrap = wrapKey(device, pin, salt, kdfParams)
        try {
            writeMeta(
                Meta(
                    deviceKey = chosen!!.kind.id,
                    kdf = Kdf(kdfParams.memoryKib, kdfParams.iterations, kdfParams.parallelism, salt.toHex()),
                    wrappedDek = seal(wrap, newDek, DEK_AAD),
                    lastPinUnlockMillis = clock()
                )
            )
            stateFile.delete()
            dek = newDek.copyOf()
        } finally {
            wrap.zero(); device.zero(); newDek.zero()
        }
    }

    fun unlock(pin: String): UnlockResult = synchronized(lock) {
        val meta = readSettledMeta() ?: return UnlockResult.NotSetUp
        val now = clock()
        if (meta.lockoutUntilMillis > now) return UnlockResult.LockedOut(meta.lockoutUntilMillis)
        val device = deviceSecret(meta) ?: return UnlockResult.DeviceKeyMissing
        try {
            if (meta.duress != null && matchesDuress(device, pin, meta.duress)) {
                wipeLocked()
                return UnlockResult.Duress
            }
            val opened = verify(meta, device, pin) ?: return UnlockResult.Wrong(readMeta()?.lockoutUntilMillis ?: 0L)
            readMeta()?.let { writeMeta(it.copy(lastPinUnlockMillis = clock())) }
            dek?.zero()
            dek = opened
            return UnlockResult.Success
        } finally {
            device.zero()
        }
    }

    fun lock() = synchronized(lock) {
        dek?.zero()
        dek = null
    }

    fun changePin(current: String, new: String): PinProblem? = synchronized(lock) {
        PinRules.check(new)?.let { return it }
        val meta = readSettledMeta() ?: return PinProblem.WrongPin
        if (meta.lockoutUntilMillis > clock()) return PinProblem.LockedOut
        val device = deviceSecret(meta) ?: return PinProblem.WrongPin
        try {
            val key = verify(meta, device, current) ?: return PinProblem.WrongPin
            try {
                if (meta.duress != null && matchesDuress(device, new, meta.duress)) return PinProblem.SameAsPin
                val salt = crypto.randomBytes(SALT_LEN)
                val wrap = wrapKey(device, new, salt, kdfParams)
                try {
                    writeMeta(
                        meta.copy(
                            kdf = Kdf(kdfParams.memoryKib, kdfParams.iterations, kdfParams.parallelism, salt.toHex()),
                            wrappedDek = seal(wrap, key, DEK_AAD),
                            failedAttempts = 0,
                            lockoutUntilMillis = 0
                        )
                    )
                } finally {
                    wrap.zero()
                }
                return null
            } finally {
                key.zero()
            }
        } finally {
            device.zero()
        }
    }

    fun setDuressPin(currentPin: String, duressPin: String): PinProblem? = synchronized(lock) {
        PinRules.check(duressPin)?.let { return it }
        if (duressPin == currentPin) return PinProblem.SameAsPin
        val meta = readSettledMeta() ?: return PinProblem.WrongPin
        if (meta.lockoutUntilMillis > clock()) return PinProblem.LockedOut
        val device = deviceSecret(meta) ?: return PinProblem.WrongPin
        try {
            verify(meta, device, currentPin)?.zero() ?: return PinProblem.WrongPin
            val salt = crypto.randomBytes(SALT_LEN)
            val kdf = Kdf(kdfParams.memoryKib, kdfParams.iterations, kdfParams.parallelism, salt.toHex())
            val tag = duressTag(device, duressPin, kdf)
            writeMeta(readMeta()!!.copy(duress = Duress(kdf, tag.toHex())))
            tag.zero()
            return null
        } finally {
            device.zero()
        }
    }

    private fun verify(meta: Meta, device: ByteArray, pin: String): ByteArray? {
        val wrap = wrapKey(device, pin, meta.kdf.salt.hexToBytes(), meta.kdf.params())
        val opened = try { open(wrap, meta.wrappedDek, DEK_AAD) } finally { wrap.zero() }
        if (opened == null) {
            val failures = meta.failedAttempts + 1
            val wait = PinRules.lockoutSecondsAfter(failures)
            writeMeta(meta.copy(failedAttempts = failures, lockoutUntilMillis = if (wait > 0) clock() + wait * 1000 else 0L))
        } else if (meta.failedAttempts != 0 || meta.lockoutUntilMillis != 0L) {
            writeMeta(meta.copy(failedAttempts = 0, lockoutUntilMillis = 0))
        }
        return opened
    }

    private fun matchesDuress(device: ByteArray, pin: String, d: Duress): Boolean {
        val tag = duressTag(device, pin, d.kdf)
        try {
            return crypto.constantTimeEquals(tag, d.tag.hexToBytes())
        } finally {
            tag.zero()
        }
    }

    fun hasBiometric(): Boolean = readMeta()?.biometric != null

    fun biometricNeedsPin(): Boolean {
        val meta = readMeta() ?: return true
        return pinIsTooOld(meta) || meta.lockoutUntilMillis > clock()
    }

    fun enableBiometric(secret: ByteArray): Boolean = synchronized(lock) {
        val key = dek ?: return false
        val meta = readMeta() ?: return false
        val device = deviceSecret(meta) ?: return false
        val salt = crypto.randomBytes(SALT_LEN)
        val wrap = bioKey(device, secret, salt)
        try {
            writeMeta(meta.copy(biometric = Biometric(salt.toHex(), seal(wrap, key, BIO_AAD))))
            return true
        } finally {
            wrap.zero(); device.zero()
        }
    }

    fun disableBiometric() = synchronized(lock) {
        readMeta()?.let { if (it.biometric != null) writeMeta(it.copy(biometric = null)) }
    }

    fun unlockWithBiometric(secret: ByteArray): UnlockResult = synchronized(lock) {
        val meta = readSettledMeta() ?: return UnlockResult.NotSetUp
        if (meta.lockoutUntilMillis > clock()) return UnlockResult.LockedOut(meta.lockoutUntilMillis)
        val bio = meta.biometric ?: return UnlockResult.BiometricRejected
        if (pinIsTooOld(meta)) return UnlockResult.PinRequired
        val device = deviceSecret(meta) ?: return UnlockResult.DeviceKeyMissing
        val wrap = bioKey(device, secret, bio.salt.hexToBytes())
        try {
            val opened = open(wrap, bio.wrappedDek, BIO_AAD) ?: return UnlockResult.BiometricRejected
            dek?.zero()
            dek = opened
            return UnlockResult.Success
        } finally {
            wrap.zero(); device.zero()
        }
    }

    private fun bioKey(device: ByteArray, secret: ByteArray, salt: ByteArray): ByteArray {
        val ikm = device + secret
        try {
            return crypto.hkdf(ikm, salt, BIO_INFO, KEY_LEN)
        } finally {
            ikm.zero()
        }
    }

    fun clearDuressPin() = synchronized(lock) {
        readMeta()?.let { writeMeta(it.copy(duress = null)) }
    }

    internal fun <T> withIdentityWrappingKey(block: (ByteArray) -> T): T = synchronized(lock) {
        val key = dek ?: error("vault is locked")
        val wrapping = crypto.hkdf(key, ByteArray(0), "beemio opaque identity wrap v2".encodeToByteArray(), KEY_LEN)
        try {
            block(wrapping)
        } finally {
            wrapping.zero()
        }
    }

    fun writeState(plain: ByteArray) = synchronized(lock) {
        val key = dek ?: throw IllegalStateException("vault is locked")
        val sealed = seal(key, plain, STATE_AAD)
        writePrivately(stateFile, json.encodeToString(Sealed.serializer(), sealed).encodeToByteArray(), requireAtomic = true)
    }

    fun readState(): ByteArray? = synchronized(lock) {
        val key = dek ?: throw IllegalStateException("vault is locked")
        if (!stateFile.isFile) return null
        val sealed = json.decodeFromString(Sealed.serializer(), stateFile.readText())
        open(key, sealed, STATE_AAD) ?: throw IllegalStateException("vault state failed authentication")
    }

    fun wipe() = synchronized(lock) { wipeLocked() }

    private fun wipeLocked() {
        dek?.zero()
        dek = null
        stores.forEach { runCatching { it.delete() } }
        for (f in listOf(stateFile, metaFile)) {
            if (f.exists()) {
                runCatching { f.writeBytes(ByteArray(f.length().toInt())) }
                f.delete()
            }
        }
    }

    private fun deviceSecret(meta: Meta): ByteArray? {
        val kind = DeviceKeyKind.of(meta.deviceKey) ?: return null
        return stores.firstOrNull { it.kind == kind }?.let { runCatching { it.load() }.getOrNull() }
    }

    private fun wrapKey(device: ByteArray, pin: String, salt: ByteArray, params: KdfParams): ByteArray {
        val stretched = crypto.argon2id(pin.encodeToByteArray(), salt, params, KEY_LEN)
        val ikm = device + stretched
        try {
            return crypto.hkdf(ikm, salt, WRAP_INFO, KEY_LEN)
        } finally {
            stretched.zero(); ikm.zero()
        }
    }

    private fun duressTag(device: ByteArray, pin: String, kdf: Kdf): ByteArray {
        val salt = kdf.salt.hexToBytes()
        val stretched = crypto.argon2id(pin.encodeToByteArray(), salt, kdf.params(), KEY_LEN)
        val ikm = device + stretched
        try {
            return crypto.hkdf(ikm, salt, DURESS_INFO, KEY_LEN)
        } finally {
            stretched.zero(); ikm.zero()
        }
    }

    private fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray): Sealed {
        val nonce = crypto.randomBytes(NONCE_LEN)
        return Sealed(nonce.toHex(), crypto.aeadSeal(key, nonce, plain, aad).toHex())
    }

    private fun open(key: ByteArray, sealed: Sealed, aad: ByteArray): ByteArray? = runCatching {
        crypto.aeadOpen(key, sealed.nonce.hexToBytes(), sealed.ciphertext.hexToBytes(), aad)
    }.getOrNull()

    private fun readMeta(): Meta? = runCatching {
        if (!metaFile.isFile) null else json.decodeFromString(Meta.serializer(), metaFile.readText())
    }.getOrNull()

    private fun writeMeta(meta: Meta) {
        writePrivately(metaFile, json.encodeToString(Meta.serializer(), meta).encodeToByteArray())
    }
}
