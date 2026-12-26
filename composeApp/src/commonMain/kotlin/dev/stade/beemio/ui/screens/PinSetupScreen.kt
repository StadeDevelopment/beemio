package dev.stade.beemio.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import dev.stade.beemio.security.PinProblem
import dev.stade.beemio.ui.BeemController
import dev.stade.beemio.ui.components.PinScreen
import dev.stade.beemio.ui.components.shake
import dev.stade.beemio.ui.i18n.LocalStrings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class PinSetupMode { Create, Change, Duress }

private enum class Phase { Current, New, Confirm }

@Composable
fun PinSetupScreen(
    mode: PinSetupMode,
    controller: BeemController?,
    scrambled: Boolean,
    onCreated: (String) -> Unit = {},
    onDone: () -> Unit = {},
    onCancel: (() -> Unit)? = null
) {
    val strings = LocalStrings.current
    val scope = rememberCoroutineScope()
    val shake = remember { Animatable(0f) }
    var phase by remember { mutableStateOf(if (mode == PinSetupMode.Create) Phase.New else Phase.Current) }
    var current by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun fail(message: String, back: Phase) {
        scope.launch {
            error = message
            launch { shake.shake() }
            delay(800)
            confirm = ""
            if (back != Phase.Confirm) newPin = ""
            if (back == Phase.Current) current = ""
            phase = back
            error = null
        }
    }

    fun finish() {
        when (mode) {
            PinSetupMode.Create -> onCreated(newPin)
            PinSetupMode.Change, PinSetupMode.Duress -> {
                val c = controller ?: return
                busy = true
                val callback: (PinProblem?) -> Unit = { problem ->
                    busy = false
                    when (problem) {
                        null -> onDone()
                        PinProblem.WrongPin -> fail(strings.wrongCurrentPin, Phase.Current)
                        PinProblem.SameAsPin -> fail(strings.duressSameAsPin, Phase.New)
                        PinProblem.LockedOut -> fail(strings.tryLater, Phase.Current)
                        PinProblem.Storage -> fail(strings.more.storageFailed, Phase.Current)
                        PinProblem.Length, PinProblem.NotDigits -> fail(strings.pinTooShort, Phase.New)
                    }
                }
                if (mode == PinSetupMode.Change) c.changePin(current, newPin, callback) else c.setDuressPin(current, newPin, callback)
            }
        }
    }

    LaunchedEffect(confirm, phase) {
        if (phase == Phase.Confirm && confirm.isNotEmpty() && confirm.length == newPin.length) {
            if (confirm == newPin) finish() else fail(strings.pinsDoNotMatch, Phase.New)
        }
    }

    val title = when {
        phase == Phase.Current -> strings.enterCurrentPinTitle
        mode == PinSetupMode.Duress && phase == Phase.New -> strings.setDuressPinTitle
        mode == PinSetupMode.Duress -> strings.confirmDuressPinTitle
        phase == Phase.New -> strings.setNewPinTitle
        else -> strings.confirmPinTitle
    }
    val subtitle = when {
        phase == Phase.Current -> strings.enterCurrentPinSubtitle
        mode == PinSetupMode.Duress && phase == Phase.New -> strings.setDuressPinSubtitle
        phase == Phase.New -> strings.setPinSubtitle
        else -> strings.confirmPinSubtitle
    }
    val value = when (phase) {
        Phase.Current -> current
        Phase.New -> newPin
        Phase.Confirm -> confirm
    }

    PinScreen(
        title = title,
        subtitle = subtitle,
        pin = value,
        onPinChange = { v ->
            when (phase) {
                Phase.Current -> current = v
                Phase.New -> newPin = v
                Phase.Confirm -> confirm = v.take(newPin.length)
            }
        },
        onSubmit = {
            when (phase) {
                Phase.Current -> phase = Phase.New
                Phase.New -> {
                    if (mode == PinSetupMode.Duress && newPin == current) fail(strings.duressSameAsPin, Phase.New)
                    else phase = Phase.Confirm
                }
                Phase.Confirm -> if (confirm == newPin) finish() else fail(strings.pinsDoNotMatch, Phase.New)
            }
        },
        shakeOffset = shake.value,
        error = error,
        busy = busy,
        scrambled = scrambled,
        cancelLabel = if (onCancel != null) strings.cancel else null,
        onCancel = { onCancel?.invoke() }
    )
}
