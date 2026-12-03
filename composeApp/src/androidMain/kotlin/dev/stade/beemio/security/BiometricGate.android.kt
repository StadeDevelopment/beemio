package dev.stade.beemio.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import dev.stade.beemio.MainActivity
import dev.stade.beemio.requireAppContext
import dev.stade.beemio.service.writePrivately
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume

private const val KEYSTORE = "AndroidKeyStore"
private const val ALIAS = "beemio.biometric.v1"
private const val AUTHENTICATORS = BiometricManager.Authenticators.BIOMETRIC_STRONG
private const val IV_LEN = 12
private const val TRANSFORMATION = "AES/GCM/NoPadding"

private class AndroidBiometricGate(private val file: File) : BiometricGate {

    override fun isAvailable(): Boolean =
        BiometricManager.from(requireAppContext()).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    override fun hasSecret(): Boolean = file.isFile && file.length() > IV_LEN && loadKey() != null

    override fun clear() {
        if (file.exists()) {
            runCatching { file.writeBytes(ByteArray(file.length().toInt())) }
            file.delete()
        }
        runCatching { keyStore().deleteEntry(ALIAS) }
    }

    override suspend fun enroll(text: BiometricPromptText): BiometricResult {
        val activity = MainActivity.currentActivity as? FragmentActivity ?: return BiometricResult.Unavailable
        if (!isAvailable() || !awaitResumed(activity)) return BiometricResult.Unavailable
        clear()
        val cipher = runCatching {
            Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, createKey()) }
        }.getOrElse { return BiometricResult.Failed(it.message ?: "key creation failed") }
        return when (val r = authenticate(activity, text, cipher)) {
            is Auth.Ok -> runCatching {
                val secret = ByteArray(BIOMETRIC_SECRET_LEN).also { SecureRandom().nextBytes(it) }
                val sealed = r.cipher.doFinal(secret)
                writePrivately(file, r.cipher.iv + sealed)
                BiometricResult.Success(secret)
            }.getOrElse { clear(); BiometricResult.Failed(it.message ?: "could not store the secret") }
            Auth.Cancelled -> { clear(); BiometricResult.Cancelled }
            Auth.Invalidated -> { clear(); BiometricResult.Invalidated }
            is Auth.Error -> { clear(); BiometricResult.Failed(r.message) }
        }
    }

    override suspend fun unlock(text: BiometricPromptText): BiometricResult {
        val activity = MainActivity.currentActivity as? FragmentActivity ?: return BiometricResult.Unavailable
        if (!isAvailable() || !awaitResumed(activity)) return BiometricResult.Unavailable
        val blob = file.takeIf { it.isFile }?.readBytes()?.takeIf { it.size > IV_LEN } ?: return BiometricResult.Unavailable
        val key = loadKey() ?: run { clear(); return BiometricResult.Invalidated }
        val cipher = try {
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 0, IV_LEN))
            }
        } catch (_: KeyPermanentlyInvalidatedException) {
            clear()
            return BiometricResult.Invalidated
        } catch (e: Throwable) {
            return BiometricResult.Failed(e.message ?: "cipher setup failed")
        }
        return when (val r = authenticate(activity, text, cipher)) {
            is Auth.Ok -> runCatching {
                BiometricResult.Success(r.cipher.doFinal(blob, IV_LEN, blob.size - IV_LEN))
            }.getOrElse { clear(); BiometricResult.Invalidated }
            Auth.Cancelled -> BiometricResult.Cancelled
            Auth.Invalidated -> { clear(); BiometricResult.Invalidated }
            is Auth.Error -> BiometricResult.Failed(r.message)
        }
    }

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun loadKey(): SecretKey? = runCatching { keyStore().getKey(ALIAS, null) as? SecretKey }.getOrNull()

    private fun createKey(): SecretKey {
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)
                .build()
        )
        return gen.generateKey()
    }

    private suspend fun awaitResumed(activity: FragmentActivity): Boolean {
        repeat(80) {
            if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return true
            if (activity.isFinishing || activity.isDestroyed) return false
            delay(50)
        }
        return false
    }

    private sealed interface Auth {
        class Ok(val cipher: Cipher) : Auth
        data object Cancelled : Auth
        data object Invalidated : Auth
        data class Error(val message: String) : Auth
    }

    private suspend fun authenticate(activity: FragmentActivity, text: BiometricPromptText, cipher: Cipher): Auth =
        suspendCancellableCoroutine { cont ->
            val prompt = BiometricPrompt(
                activity,
                ContextCompat.getMainExecutor(activity),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (!cont.isActive) return
                        val c = result.cryptoObject?.cipher
                        cont.resume(if (c != null) Auth.Ok(c) else Auth.Error("no cipher returned"))
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (!cont.isActive) return
                        cont.resume(
                            when (errorCode) {
                                BiometricPrompt.ERROR_USER_CANCELED,
                                BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                                BiometricPrompt.ERROR_CANCELED -> Auth.Cancelled
                                BiometricPrompt.ERROR_NO_BIOMETRICS,
                                BiometricPrompt.ERROR_HW_NOT_PRESENT -> Auth.Invalidated
                                else -> Auth.Error(errString.toString())
                            }
                        )
                    }
                }
            )
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle(text.title)
                .setSubtitle(text.subtitle)
                .setNegativeButtonText(text.cancel)
                .setAllowedAuthenticators(AUTHENTICATORS)
                .setConfirmationRequired(false)
                .build()
            val started = runCatching { prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher)) }
            if (started.isFailure) {
                if (cont.isActive) cont.resume(Auth.Error(started.exceptionOrNull()?.message ?: "prompt failed"))
                return@suspendCancellableCoroutine
            }
            cont.invokeOnCancellation { runCatching { prompt.cancelAuthentication() } }
        }
}

actual fun platformBiometricGate(appDir: File): BiometricGate = AndroidBiometricGate(File(appDir, "biometric.sealed"))
