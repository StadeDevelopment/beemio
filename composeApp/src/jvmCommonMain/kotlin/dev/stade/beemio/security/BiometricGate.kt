package dev.stade.beemio.security

import java.io.File

const val BIOMETRIC_SECRET_LEN = 32

data class BiometricPromptText(val title: String, val subtitle: String, val cancel: String)

sealed interface BiometricResult {
    class Success(val secret: ByteArray) : BiometricResult
    data object Cancelled : BiometricResult
    data object Invalidated : BiometricResult
    data object Unavailable : BiometricResult
    data class Failed(val message: String) : BiometricResult
}

interface BiometricGate {
    fun isAvailable(): Boolean
    fun hasSecret(): Boolean
    suspend fun enroll(text: BiometricPromptText): BiometricResult
    suspend fun unlock(text: BiometricPromptText): BiometricResult
    fun clear()
}

object NoBiometrics : BiometricGate {
    override fun isAvailable() = false
    override fun hasSecret() = false
    override suspend fun enroll(text: BiometricPromptText) = BiometricResult.Unavailable
    override suspend fun unlock(text: BiometricPromptText) = BiometricResult.Unavailable
    override fun clear() {}
}

expect fun platformBiometricGate(appDir: File): BiometricGate
