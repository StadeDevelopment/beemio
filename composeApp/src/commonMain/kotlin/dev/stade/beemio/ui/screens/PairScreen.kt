package dev.stade.beemio.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.stade.beemio.core.PairKind
import dev.stade.beemio.ui.BeemController
import dev.stade.beemio.ui.BeemUiState
import dev.stade.beemio.ui.PairingStatus
import dev.stade.beemio.ui.components.CardSurface
import dev.stade.beemio.ui.components.CircleBackButton
import dev.stade.beemio.ui.components.MonoFamily
import dev.stade.beemio.ui.components.PrimaryButton
import dev.stade.beemio.ui.components.QrCode
import dev.stade.beemio.ui.components.QrScanner
import dev.stade.beemio.ui.components.isCameraScanSupported
import dev.stade.beemio.ui.i18n.LocalStrings
import dev.stade.beemio.ui.theme.BeemColors
import kotlinx.coroutines.delay
import kotlinx.datetime.Clock

@Composable
fun PairScreen(initialKind: PairKind, state: BeemUiState, controller: BeemController, onDone: () -> Unit) {
    val strings = LocalStrings.current
    var showing by remember { mutableStateOf(true) }
    var kind by remember { mutableStateOf(initialKind) }

    LaunchedEffect(kind) { controller.createInvite(kind) }
    DisposableEffect(Unit) { onDispose { controller.clearPairingStatus() } }
    LaunchedEffect(state.pairingStatus) {
        if (state.pairingStatus is PairingStatus.Paired) {
            delay(1400)
            onDone()
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Spacer(Modifier.height(12.dp))
        CircleBackButton(onClick = onDone, modifier = Modifier.padding(start = 16.dp))
        ScreenTitle(if (kind == PairKind.OwnDevice) strings.pairTitleDevice else strings.pairTitleContact)

        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            SegmentedButton(selected = showing, onClick = { showing = true }, shape = SegmentedButtonDefaults.itemShape(0, 2)) {
                Text(strings.showCode)
            }
            SegmentedButton(selected = !showing, onClick = { showing = false }, shape = SegmentedButtonDefaults.itemShape(1, 2)) {
                Text(strings.enterCode)
            }
        }
        Spacer(Modifier.height(16.dp))

        when (val status = state.pairingStatus) {
            null -> if (showing) {
                ShowCode(state)
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = { kind = if (kind == PairKind.OwnDevice) PairKind.Contact else PairKind.OwnDevice },
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    Text(
                        if (kind == PairKind.OwnDevice) strings.pairPersonToggle else strings.pairOwnToggle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else EnterCode(controller)
            PairingStatus.Connecting -> StatusCard {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.width(14.dp))
                Text(strings.pairConnecting)
            }
            is PairingStatus.Paired -> StatusCard {
                Text(strings.pairSuccess(status.label), color = BeemColors.online, style = MaterialTheme.typography.titleMedium)
            }
            is PairingStatus.Failed -> CardSurface {
                val reason = when (status.reason) {
                    "invalid" -> strings.invalidCode
                    "expired" -> strings.expiredCode
                    "removed" -> strings.deviceWasRemoved
                    "unreachable" -> strings.peerUnreachable
                    else -> strings.pairFailed(status.reason)
                }
                Text(reason, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = controller::clearPairingStatus) { Text(strings.back) }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun StatusCard(content: @Composable () -> Unit) {
    CardSurface {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { content() }
    }
}

@Composable
private fun ShowCode(state: BeemUiState) {
    val strings = LocalStrings.current
    val clipboard = LocalClipboardManager.current
    val invite = state.invite
    var now by remember { mutableLongStateOf(Clock.System.now().epochSeconds) }
    LaunchedEffect(invite) {
        while (true) {
            now = Clock.System.now().epochSeconds
            delay(1000)
        }
    }
    CardSurface {
        if (invite == null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.width(14.dp))
                Text(strings.waitingForTor, style = MaterialTheme.typography.bodyMedium)
            }
            return@CardSurface
        }
        Text(strings.showCodeHint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            QrCode(invite.code, Modifier.widthIn(max = 300.dp).fillMaxWidth())
        }
        Spacer(Modifier.height(12.dp))
        val left = (invite.expiresAtEpochSec - now).coerceAtLeast(0)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                strings.expiresIn("${left / 60}:${(left % 60).toString().padStart(2, '0')}"),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { clipboard.setText(AnnotatedString(invite.code)) }) {
                Icon(Icons.Outlined.ContentCopy, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.width(6.dp))
                Text(strings.copy, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun EnterCode(controller: BeemController) {
    val strings = LocalStrings.current
    var code by remember { mutableStateOf("") }
    CardSurface {
        Text(strings.enterCodeHint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (isCameraScanSupported) {
            Spacer(Modifier.height(12.dp))
            QrScanner(
                onScanned = { scanned -> controller.pairWithCode(scanned) },
                onPermissionFlow = {},
                modifier = Modifier.fillMaxWidth().aspectRatio(1f)
            )
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = code,
            onValueChange = { code = it.trim() },
            label = { Text(strings.codeField) },
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
            shape = RoundedCornerShape(16.dp),
            minLines = 2,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        PrimaryButton(strings.connect, onClick = { controller.pairWithCode(code) }, enabled = code.isNotBlank(), modifier = Modifier.fillMaxWidth())
    }
}

@Composable
fun SasDialogContent(sas: String, peerLabel: String, peerId: String) {
    val strings = LocalStrings.current
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            sas,
            style = MaterialTheme.typography.headlineLarge.copy(fontFamily = MonoFamily),
            textAlign = TextAlign.Center
        )
        Text(peerLabel + "\n" + peerId, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(strings.sasBody(peerLabel), style = MaterialTheme.typography.bodyMedium)
    }
}
