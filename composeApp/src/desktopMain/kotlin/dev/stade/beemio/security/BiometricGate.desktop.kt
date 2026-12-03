package dev.stade.beemio.security

import java.io.File

actual fun platformBiometricGate(appDir: File): BiometricGate = NoBiometrics
