package dev.stade.beemio.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.stade.beemio.ui.BeemController
import dev.stade.beemio.ui.BeemUiState
import dev.stade.beemio.ui.BiometricNotice
import dev.stade.beemio.ui.PromptText
import dev.stade.beemio.ui.UnlockError
import dev.stade.beemio.ui.components.PinScreen
import dev.stade.beemio.ui.components.SecondaryButton
import dev.stade.beemio.ui.components.shake
import dev.stade.beemio.ui.i18n.LocalStrings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock

fun formatWait(seconds: Long): String = when {
    seconds >= 3600 -> "${seconds / 3600}:${((seconds % 3600) / 60).toString().padStart(2, '0')}:${(seconds % 60).toString().padStart(2, '0')}"
    else -> "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

@Composable
fun LockScreen(state: BeemUiState, controller: BeemController) {
    val strings = LocalStrings.current
    val scope = rememberCoroutineScope()
    val shake = remember { Animatable(0f) }
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var submitted by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(Clock.System.now().toEpochMilliseconds()) }

    LaunchedEffect(state.lockoutUntilMillis) {
        while (state.lockoutUntilMillis > Clock.System.now().toEpochMilliseconds()) {
            now = Clock.System.now().toEpochMilliseconds()
            delay(500)
        }
        now = Clock.System.now().toEpochMilliseconds()
    }

    LaunchedEffect(state.unlocking, state.unlockError) {
        if (submitted && !state.unlocking) {
            submitted = false
            if (state.unlockError == UnlockError.Storage) pin = ""
            if (state.unlockError == UnlockError.Wrong || state.lockoutUntilMillis > now) {
                error = strings.pinWrong
                launch { shake.shake() }
                delay(700)
                pin = ""
                error = null
            }
        }
    }

    val lockedOut = state.lockoutUntilMillis > now
    val canBio = state.security.biometricEnabled && state.security.biometricAvailable
    val bioText = PromptText(strings.biometricPromptTitle, strings.biometricPromptSubtitle, strings.cancel)
    LaunchedEffect(Unit) {
        if (canBio && !lockedOut) {
            delay(220)
            controller.unlockWithBiometric(bioText)
        }
    }

    val fatal = state.unlockError == UnlockError.DeviceKeyMissing || state.unlockError == UnlockError.Damaged
    if (fatal) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(strings.lockTitle, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(16.dp))
                Text(
                    if (state.unlockError == UnlockError.Damaged) strings.vaultDamaged else strings.deviceKeyMissing,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 420.dp)
                )
                Spacer(Modifier.height(24.dp))
                SecondaryButton(strings.resetApp, onClick = { confirmReset = true })
            }
        }
    } else {
        val notice = when (state.biometricNotice) {
            BiometricNotice.Invalidated -> strings.biometricInvalidated
            BiometricNotice.PinRequired -> strings.biometricPinRequired
            BiometricNotice.Failed -> strings.biometricFailed
            null -> null
        }
        PinScreen(
            title = null,
            subtitle = if (lockedOut) strings.tooManyAttempts else strings.unlockSubtitle,
            pin = pin,
            onPinChange = { pin = it },
            onSubmit = {
                submitted = true
                controller.unlock(pin)
            },
            shakeOffset = shake.value,
            error = error,
            status = if (lockedOut) strings.retryIn(formatWait((state.lockoutUntilMillis - now + 999) / 1000))
                else if (state.unlockError == UnlockError.Storage) strings.more.storageFailed else notice.takeIf { error == null },
            busy = state.unlocking,
            enabled = !lockedOut,
            scrambled = state.security.scrambledPad
        ) {
            if (canBio && state.biometricNotice != BiometricNotice.PinRequired) {
                TextButton(onClick = { controller.unlockWithBiometric(bioText) }, enabled = !lockedOut && !state.unlocking) {
                    Icon(Icons.Filled.Fingerprint, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(strings.useFingerprint)
                }
            }
            TextButton(onClick = { confirmReset = true }) { Text(strings.forgotPin) }
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            icon = { Icon(Icons.Filled.WarningAmber, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(strings.resetConfirmTitle) },
            text = { Text(strings.resetConfirmBody, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmReset = false
                        scope.launch { controller.resetEverything() }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) { Text(strings.resetAndWipe) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(strings.cancel) } }
        )
    }
}
