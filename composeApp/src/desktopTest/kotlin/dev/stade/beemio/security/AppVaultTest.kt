package dev.stade.beemio.security

import dev.stade.beemio.crypto
import dev.stade.beemio.crypto.KdfParams
import dev.stade.beemio.interop.allowWritesIn
import dev.stade.beemio.interop.refuseWritesIn
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemoryDeviceStore(override val kind: DeviceKeyKind = DeviceKeyKind.MacKeychain) : DeviceKeyStore {
    var secret: ByteArray? = null
    override fun load(): ByteArray? = secret?.copyOf()
    override fun create(): ByteArray = freshDeviceSecret().also { secret = it.copyOf() }
    override fun delete() { secret = null }
}

class FailingDeviceStore : DeviceKeyStore {
    override val kind = DeviceKeyKind.SecretService
    override fun load(): ByteArray? = null
    override fun create(): ByteArray = error("no keyring")
    override fun delete() {}
}

class AppVaultTest {

    private val dir: File = Files.createTempDirectory("beem-vault").toFile()
    private val fast = KdfParams(memoryKib = 1024, iterations = 1, parallelism = 1)
    private var now = 1_000_000L
    private val device = MemoryDeviceStore()

    private fun vault(store: DeviceKeyStore = device) = AppVault(dir, crypto, listOf(store), fast) { now }

    @AfterTest
    fun cleanup() { dir.deleteRecursively() }

    @Test
    fun stateRoundTripsOnlyWithTheRightPin() {
        val v = vault()
        v.setup("482915")
        v.writeState("secret keys".encodeToByteArray())
        v.lock()
        assertFailsWith<IllegalStateException> { v.readState() }

        val reopened = vault()
        assertIs<UnlockResult.Wrong>(reopened.unlock("482916"))
        assertEquals(UnlockResult.Success, reopened.unlock("482915"))
        assertContentEquals("secret keys".encodeToByteArray(), reopened.readState())
    }

    @Test
    fun nothingReadableIsWrittenToDisk() {
        val v = vault()
        v.setup("482915")
        v.writeState("BEEM-IDENTITY-SECRET-MARKER".encodeToByteArray())
        dir.walkTopDown().filter { it.isFile }.forEach { f ->
            assertFalse(f.readText(Charsets.ISO_8859_1).contains("BEEM-IDENTITY-SECRET-MARKER"), f.name)
            assertFalse(f.readText(Charsets.ISO_8859_1).contains("482915"), f.name)
        }
    }

    @Test
    fun theDeviceSecretIsRequired() {
        vault().setup("482915")
        val copiedDisk = AppVault(dir, crypto, listOf(MemoryDeviceStore()), fast) { now }
        assertEquals(UnlockResult.DeviceKeyMissing, copiedDisk.unlock("482915"))
        val otherSecret = MemoryDeviceStore().also { it.create() }
        val foreign = AppVault(dir, crypto, listOf(otherSecret), fast) { now }
        assertIs<UnlockResult.Wrong>(foreign.unlock("482915"))
    }

    @Test
    fun lockoutFollowsStadesScheduleAndSurvivesRestart() {
        vault().setup("482915")
        val v = vault()
        assertEquals(UnlockResult.Wrong(0), v.unlock("111112"))
        assertEquals(UnlockResult.Wrong(0), v.unlock("111113"))
        assertEquals(UnlockResult.Wrong(now + 5_000), v.unlock("111114"))
        assertEquals(UnlockResult.LockedOut(now + 5_000), vault().unlock("482915"))
        now += 5_000
        assertEquals(UnlockResult.Wrong(now + 15_000), vault().unlock("111115"))
        now += 15_000
        assertEquals(UnlockResult.Success, vault().unlock("482915"))
        assertEquals(0L, vault().lockoutUntilMillis())
        repeat(2) { vault().unlock("999990") }
        assertEquals(UnlockResult.Wrong(now + 5_000), vault().unlock("999991"))
    }

    @Test
    fun scheduleTopsOutAtADay() {
        assertEquals(0L, PinRules.lockoutSecondsAfter(2))
        assertEquals(3600L, PinRules.lockoutSecondsAfter(9))
        assertEquals(86_400L, PinRules.lockoutSecondsAfter(10))
        assertEquals(86_400L, PinRules.lockoutSecondsAfter(57))
    }

    @Test
    fun duressPinWipesEverything() {
        val v = vault()
        v.setup("482915")
        v.writeState("x".encodeToByteArray())
        assertEquals(PinProblem.SameAsPin, v.setDuressPin("482915", "482915"))
        assertEquals(PinProblem.WrongPin, v.setDuressPin("000001", "739204"))
        assertNull(v.setDuressPin("482915", "739204"))
        assertTrue(v.hasDuressPin())
        v.lock()
        assertEquals(UnlockResult.Duress, vault().unlock("739204"))
        assertFalse(vault().isSetUp())
        assertNull(device.secret)
        assertFalse(File(dir, "vault.bin").exists())
    }

    @Test
    fun changingThePinReplacesTheOldOne() {
        val v = vault()
        v.setup("482915")
        v.writeState("keep me".encodeToByteArray())
        assertEquals(PinProblem.WrongPin, v.changePin("000001", "605183"))
        assertNull(v.changePin("482915", "605183"))
        v.lock()
        assertIs<UnlockResult.Wrong>(vault().unlock("482915"))
        val again = vault()
        assertEquals(UnlockResult.Success, again.unlock("605183"))
        assertContentEquals("keep me".encodeToByteArray(), again.readState())
    }

    @Test
    fun newPinMayNotEqualTheDuressPin() {
        val v = vault()
        v.setup("482915")
        v.setDuressPin("482915", "739204")
        assertEquals(PinProblem.SameAsPin, v.changePin("482915", "739204"))
    }

    @Test
    fun tamperedStateIsRefused() {
        val v = vault()
        v.setup("482915")
        v.writeState("payload".encodeToByteArray())
        val f = File(dir, "vault.bin")
        val text = f.readText()
        val i = text.indexOf("\"ciphertext\":\"") + 14
        val flipped = text.substring(0, i) + (if (text[i] == 'a') 'b' else 'a') + text.substring(i + 1)
        f.writeText(flipped)
        assertFailsWith<IllegalStateException> { v.readState() }
    }

    @Test
    fun fallsBackWhenSecureStorageIsUnavailable() {
        val fileStore = FileDeviceKeyStore(File(dir, "device.key"))
        val v = AppVault(dir, crypto, listOf(FailingDeviceStore(), fileStore), fast) { now }
        v.setup("482915")
        assertEquals(DeviceKeyKind.File, v.deviceKeyKind())
        v.lock()
        assertEquals(UnlockResult.Success, AppVault(dir, crypto, listOf(FailingDeviceStore(), fileStore), fast) { now }.unlock("482915"))
    }

    @Test
    fun onlyLengthAndDigitsAreChecked() {
        assertEquals(PinProblem.Length, PinRules.check("12345"))
        assertEquals(PinProblem.Length, PinRules.check("1".repeat(17)))
        assertEquals(PinProblem.NotDigits, PinRules.check("12a456"))
        assertNull(PinRules.check("000000"))
        assertNull(PinRules.check("123456"))
        assertFailsWith<IllegalArgumentException> { vault().setup("12345") }
    }

    @Test
    fun biometricSecretOpensTheVaultWithoutThePin() {
        val v = vault()
        v.setup("482915")
        v.writeState("state".encodeToByteArray())
        val secret = crypto.randomBytes(BIOMETRIC_SECRET_LEN)
        assertTrue(v.enableBiometric(secret))
        assertTrue(v.hasBiometric())
        v.lock()
        val again = vault()
        assertEquals(UnlockResult.Success, again.unlockWithBiometric(secret))
        assertContentEquals("state".encodeToByteArray(), again.readState())
    }

    @Test
    fun biometricNeedsTheDeviceSecretAndTheRightBiometricSecret() {
        val v = vault()
        v.setup("482915")
        val secret = crypto.randomBytes(BIOMETRIC_SECRET_LEN)
        v.enableBiometric(secret)
        v.lock()
        assertEquals(UnlockResult.BiometricRejected, vault().unlockWithBiometric(crypto.randomBytes(BIOMETRIC_SECRET_LEN)))
        val copiedDisk = AppVault(dir, crypto, listOf(MemoryDeviceStore()), fast) { now }
        assertEquals(UnlockResult.DeviceKeyMissing, copiedDisk.unlockWithBiometric(secret))
        assertEquals(0L, vault().lockoutUntilMillis())
    }

    @Test
    fun pinIsRequiredAfterSeventyTwoHours() {
        val v = vault()
        v.setup("482915")
        val secret = crypto.randomBytes(BIOMETRIC_SECRET_LEN)
        v.enableBiometric(secret)
        v.lock()
        now += PIN_REQUIRED_AFTER_MILLIS + 1
        assertTrue(vault().biometricNeedsPin())
        assertEquals(UnlockResult.PinRequired, vault().unlockWithBiometric(secret))
        assertEquals(UnlockResult.Success, vault().unlock("482915"))
        assertFalse(vault().biometricNeedsPin())
        assertEquals(UnlockResult.Success, vault().unlockWithBiometric(secret))
    }

    @Test
    fun biometricIsBlockedDuringALockout() {
        val v = vault()
        v.setup("482915")
        val secret = crypto.randomBytes(BIOMETRIC_SECRET_LEN)
        v.enableBiometric(secret)
        v.lock()
        repeat(3) { vault().unlock("000001") }
        assertIs<UnlockResult.LockedOut>(vault().unlockWithBiometric(secret))
        assertTrue(vault().biometricNeedsPin())
    }

    @Test
    fun changingThePinKeepsBiometricWorking() {
        val v = vault()
        v.setup("482915")
        val secret = crypto.randomBytes(BIOMETRIC_SECRET_LEN)
        v.enableBiometric(secret)
        assertNull(v.changePin("482915", "605183"))
        v.lock()
        assertEquals(UnlockResult.Success, vault().unlockWithBiometric(secret))
    }

    @Test
    fun disablingOrWipingRemovesTheBiometricSlot() {
        val v = vault()
        v.setup("482915")
        val secret = crypto.randomBytes(BIOMETRIC_SECRET_LEN)
        assertTrue(v.enableBiometric(secret))
        v.disableBiometric()
        assertFalse(v.hasBiometric())
        assertEquals(UnlockResult.BiometricRejected, v.unlockWithBiometric(secret))
        assertTrue(v.enableBiometric(secret))
        v.wipe()
        assertFalse(v.hasBiometric())
    }

    @Test
    fun biometricCannotBeEnabledWhileLocked() {
        val v = vault()
        v.setup("482915")
        v.lock()
        assertFalse(vault().enableBiometric(crypto.randomBytes(BIOMETRIC_SECRET_LEN)))
    }

    @Test
    fun aClockMovedBackAsksForThePinInsteadOfTrustingTheFingerprint() {
        now += 100L * 24 * 3600 * 1000
        val v = vault()
        v.setup("482915")
        val secret = crypto.randomBytes(BIOMETRIC_SECRET_LEN)
        assertTrue(v.enableBiometric(secret))
        v.lock()
        now -= 24L * 3600 * 1000
        assertTrue(v.biometricNeedsPin())
        assertEquals(UnlockResult.PinRequired, v.unlockWithBiometric(secret))
    }

    @Test
    fun aFullDiskNeverHidesTheLockout() {
        val v = vault()
        v.setup("482915")
        now += 40L * 365 * 24 * 3600 * 1000
        repeat(3) { v.unlock("111111") }
        now -= 40L * 365 * 24 * 3600 * 1000
        refuseWritesIn(dir)
        try {
            assertTrue(v.lockoutUntilMillis() > now)
        } finally {
            allowWritesIn(dir)
        }
        assertEquals(now + 5_000, v.lockoutUntilMillis())
    }

    @Test
    fun aClockMovedBackNeverStretchesTheLockout() {
        val v = vault()
        v.setup("482915")
        now += 40L * 365 * 24 * 3600 * 1000
        repeat(3) { v.unlock("111111") }
        now -= 40L * 365 * 24 * 3600 * 1000
        assertIs<UnlockResult.LockedOut>(v.unlock("482915"))
        now += 5_000
        assertEquals(UnlockResult.Success, v.unlock("482915"))
    }

    @Test
    fun thePinAndTheDuressPinCanNeverBecomeEqual() {
        val v = vault()
        v.setup("482915")
        assertEquals(PinProblem.SameAsPin, v.setDuressPin("482915", "482915"))
        assertEquals(null, v.setDuressPin("482915", "777777"))
        assertEquals(PinProblem.SameAsPin, v.changePin("482915", "777777"))
        assertEquals(UnlockResult.Success, v.unlock("482915"))
        assertEquals(null, v.changePin("482915", "505050"))
        assertEquals(PinProblem.SameAsPin, v.setDuressPin("505050", "505050"))
        v.lock()
        assertEquals(UnlockResult.Success, v.unlock("505050"))
        assertEquals(UnlockResult.Duress, v.unlock("777777"))
    }

    @Test
    fun aWrongCurrentPinNeverRevealsOrSetsADuressPin() {
        val v = vault()
        v.setup("482915")
        assertEquals(PinProblem.WrongPin, v.setDuressPin("482916", "482915"))
        assertFalse(v.hasDuressPin())
        assertEquals(UnlockResult.Success, v.unlock("482915"))
    }
}
