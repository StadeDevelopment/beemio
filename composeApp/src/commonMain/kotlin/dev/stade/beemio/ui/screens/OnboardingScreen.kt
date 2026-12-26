package dev.stade.beemio.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.stade.beemio.core.DeviceLabel
import dev.stade.beemio.ui.components.PrimaryButton
import dev.stade.beemio.ui.UiSettings
import dev.stade.beemio.ui.i18n.LocalStrings
import dev.stade.beemio.ui.theme.BeemioMark
import dev.stade.beemio.ui.i18n.upperFor

@Composable
fun OnboardingScreen(defaultLabel: String, generating: Boolean, failed: Boolean, onStart: (String, String) -> Unit) {
    val strings = LocalStrings.current
    var name by remember { mutableStateOf(defaultLabel) }
    var step by remember { mutableStateOf(0) }

    LaunchedEffect(failed) { if (failed) step = 0 }

    if (step > 0) {
        if (generating) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.width(14.dp))
                    Text(strings.generatingKeys, style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else {
            PinSetupScreen(
                mode = PinSetupMode.Create,
                controller = null,
                scrambled = false,
                onCreated = { pin -> onStart(name, pin) },
                onCancel = { step = 0 }
            )
        }
        return
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.Start
    ) {
        Spacer(Modifier.height(56.dp))
        Icon(BeemioMark, contentDescription = null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(16.dp))
        Text(
            strings.appName.upperFor(UiSettings.locale.value),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        Text(strings.welcomeTitle, style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(16.dp))
        Text(
            strings.welcomeBody,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(max = 520.dp)
        )
        Spacer(Modifier.height(28.dp))
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            strings.welcomePoints.forEach { point ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.CheckCircle, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.width(12.dp))
                    Text(point, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Spacer(Modifier.height(40.dp))
        OutlinedTextField(
            value = name,
            onValueChange = { name = DeviceLabel.fit(it) },
            label = { Text(strings.deviceName) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp)
        )
        if (failed) {
            Spacer(Modifier.height(12.dp))
            Text(strings.more.storageFailed, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(20.dp))
        PrimaryButton(strings.getStarted, onClick = { step = 1 }, modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp))
        Spacer(Modifier.height(48.dp))
    }
}
