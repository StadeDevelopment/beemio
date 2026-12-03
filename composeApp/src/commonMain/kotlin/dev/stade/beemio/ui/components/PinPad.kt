package dev.stade.beemio.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.stade.beemio.security.PIN_MAX
import dev.stade.beemio.security.PIN_MIN
import dev.stade.beemio.ui.i18n.LocalStrings
import dev.stade.beemio.ui.theme.BeemioMark
import kotlinx.coroutines.delay

private const val PIN_DOTS_MAX = 8

expect val isKeypadSupported: Boolean

suspend fun Animatable<Float, AnimationVector1D>.shake() {
    animateTo(0f, keyframes {
        durationMillis = 420
        0f at 0
        -12f at 55
        12f at 110
        -10f at 165
        10f at 220
        -6f at 275
        6f at 330
        0f at 420
    })
}

private val DIGIT_KEYS = mapOf(
    Key.Zero to '0', Key.One to '1', Key.Two to '2', Key.Three to '3', Key.Four to '4',
    Key.Five to '5', Key.Six to '6', Key.Seven to '7', Key.Eight to '8', Key.Nine to '9',
    Key.NumPad0 to '0', Key.NumPad1 to '1', Key.NumPad2 to '2', Key.NumPad3 to '3', Key.NumPad4 to '4',
    Key.NumPad5 to '5', Key.NumPad6 to '6', Key.NumPad7 to '7', Key.NumPad8 to '8', Key.NumPad9 to '9'
)

@Composable
fun PinScreen(
    title: String?,
    subtitle: String,
    pin: String,
    onPinChange: (String) -> Unit,
    onSubmit: () -> Unit,
    shakeOffset: Float,
    error: String?,
    status: String? = null,
    busy: Boolean = false,
    enabled: Boolean = true,
    scrambled: Boolean = false,
    cancelLabel: String? = null,
    onCancel: () -> Unit = {},
    footer: @Composable () -> Unit = {}
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80)
        runCatching { focus.requestFocus() }
    }
    val canType = enabled && !busy && error == null
    fun type(c: Char) { if (canType && pin.length < PIN_MAX) onPinChange(pin + c) }
    fun erase() { if (!busy && pin.isNotEmpty()) onPinChange(pin.dropLast(1)) }
    fun submit() { if (canType && pin.length >= PIN_MIN) onSubmit() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp)
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val digit = DIGIT_KEYS[e.key]
                when {
                    digit != null -> { type(digit); true }
                    e.key == Key.Backspace -> { erase(); true }
                    e.key == Key.Enter || e.key == Key.NumPadEnter -> { submit(); true }
                    else -> false
                }
            },
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(24.dp))
        if (title == null) {
            LockBadge()
        } else {
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 360.dp)
        )
        Spacer(Modifier.height(28.dp))
        Box(Modifier.height(24.dp), contentAlignment = Alignment.Center) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = MaterialTheme.colorScheme.primary)
            } else {
                PinDots(pin.length, shakeOffset, error != null)
            }
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.height(20.dp)) {
            val line = status ?: error
            if (line != null) {
                Text(line, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
            }
        }
        Spacer(Modifier.height(20.dp))
        if (isKeypadSupported) {
            PinKeypad(
                onDigit = ::type,
                onBackspace = ::erase,
                actionIsCheck = canType && pin.length >= PIN_MIN,
                onAction = ::submit,
                cancelLabel = cancelLabel,
                onCancel = onCancel,
                scrambled = scrambled
            )
        } else {
            PinConfirmAction(enabled = canType && pin.length >= PIN_MIN, onClick = ::submit)
            if (cancelLabel != null) {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onCancel) { Text(cancelLabel) }
            }
        }
        Spacer(Modifier.height(16.dp))
        footer()
    }
}

@Composable
private fun LockBadge() {
    Icon(BeemioMark, contentDescription = null, modifier = Modifier.size(72.dp), tint = MaterialTheme.colorScheme.onSurface)
}

@Composable
fun PinDots(filled: Int, shakeOffset: Float, error: Boolean) {
    val visible = filled.coerceIn(PIN_MIN, PIN_DOTS_MAX)
    val overflow = (filled - PIN_DOTS_MAX).coerceAtLeast(0)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.graphicsLayer { translationX = shakeOffset }
    ) {
        repeat(visible) { i ->
            val isFilled = i < filled
            val color = when {
                error -> MaterialTheme.colorScheme.error
                isFilled -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.outlineVariant
            }
            Box(
                Modifier
                    .size(if (isFilled) 16.dp else 14.dp)
                    .clip(CircleShape)
                    .background(color)
            )
        }
        if (overflow > 0) {
            Text(
                "+$overflow",
                style = MaterialTheme.typography.labelMedium,
                color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun PinKeypad(
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit,
    actionIsCheck: Boolean,
    onAction: () -> Unit,
    cancelLabel: String?,
    onCancel: () -> Unit,
    scrambled: Boolean
) {
    val strings = LocalStrings.current
    val digits = remember(scrambled) {
        val all = ('1'..'9').toList() + '0'
        if (scrambled) all.shuffled() else all
    }
    val rows = listOf(digits.subList(0, 3), digits.subList(3, 6), digits.subList(6, 9))
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                row.forEach { d -> KeyButton(label = d.toString()) { onDigit(d) } }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            when {
                actionIsCheck -> KeyButton(icon = Icons.Filled.Check, description = strings.confirmAction, isAction = true, onClick = onAction)
                cancelLabel != null -> KeyButton(label = cancelLabel, small = true, onClick = onCancel)
                else -> Spacer(Modifier.size(72.dp))
            }
            KeyButton(label = digits[9].toString()) { onDigit(digits[9]) }
            KeyButton(icon = Icons.AutoMirrored.Filled.Backspace, description = strings.remove, onClick = onBackspace)
        }
    }
}

@Composable
private fun KeyButton(
    label: String = "",
    icon: ImageVector? = null,
    description: String? = null,
    isAction: Boolean = false,
    small: Boolean = false,
    onClick: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val bg = if (isAction) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh
    val fg = if (isAction) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Surface(
        modifier = Modifier
            .size(72.dp)
            .clip(CircleShape)
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            },
        color = bg,
        shape = CircleShape
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            if (icon != null) {
                Icon(icon, contentDescription = description, tint = fg)
            } else {
                Text(
                    label,
                    style = if (small) MaterialTheme.typography.labelLarge else MaterialTheme.typography.headlineSmall,
                    color = fg
                )
            }
        }
    }
}

@Composable
private fun PinConfirmAction(enabled: Boolean, onClick: () -> Unit) {
    val strings = LocalStrings.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Button(onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.medium, modifier = Modifier.widthIn(min = 200.dp)) {
            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(strings.confirmAction)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            strings.pressEnterHint,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.5f)
        )
    }
}

