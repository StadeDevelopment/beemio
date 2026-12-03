package dev.stade.beemio.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import dev.stade.beemio.ui.BeamOpenStatus
import dev.stade.beemio.ui.BeamPhase
import dev.stade.beemio.ui.BeamTtl
import dev.stade.beemio.ui.BeamUi
import dev.stade.beemio.ui.BeemController
import dev.stade.beemio.ui.components.CardSurface
import dev.stade.beemio.ui.components.MonoFamily
import dev.stade.beemio.ui.components.QrCode
import dev.stade.beemio.ui.components.QrScanner
import dev.stade.beemio.ui.components.SecondaryButton
import dev.stade.beemio.ui.components.formatBytes
import dev.stade.beemio.ui.components.isCameraScanSupported
import dev.stade.beemio.ui.i18n.LocalStrings
import dev.stade.beemio.ui.theme.BeemColors
import kotlinx.coroutines.delay
import kotlinx.datetime.Clock

@Composable
fun BeamCreateCard(enabled: Boolean, onCreate: (Long) -> Unit) {
    val strings = LocalStrings.current
    var ttl by remember { mutableLongStateOf(BeamTtl.DEFAULT) }
    CardSurface {
        Text(strings.beamLinkTitle, style = MaterialTheme.typography.titleMedium)
        Text(strings.beamLinkBody, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BeamTtl.OPTIONS.forEach { option ->
                FilterChip(selected = ttl == option, onClick = { ttl = option }, label = { Text(strings.beamTtl(option)) })
            }
        }
        Spacer(Modifier.height(10.dp))
        SecondaryButton(strings.beamCreate, onClick = { onCreate(ttl) }, enabled = enabled)
    }
}

@Composable
fun BeamStatusCard(beam: BeamUi, controller: BeemController) {
    val strings = LocalStrings.current
    val clipboard = LocalClipboardManager.current
    var now by remember { mutableLongStateOf(Clock.System.now().epochSeconds) }
    LaunchedEffect(beam.phase) {
        while (beam.phase == BeamPhase.Ready) {
            now = Clock.System.now().epochSeconds
            delay(1000)
        }
    }
    CardSurface {
        Text(strings.beamLinkTitle, style = MaterialTheme.typography.titleMedium)
        Text(
            formatBytes(beam.totalBytes) + " · " + beam.fileCount,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        when (beam.phase) {
            BeamPhase.Preparing -> Busy(strings.beamPreparing)
            BeamPhase.Ready -> {
                val code = beam.code
                if (code != null) {
                    if (beam.detail == "retry") {
                        Text(strings.beamRetry, style = MaterialTheme.typography.bodyMedium, color = BeemColors.warning)
                        Spacer(Modifier.height(8.dp))
                    }
                    Text(strings.beamReadyHint, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(12.dp))
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        QrCode(code, Modifier.widthIn(max = 300.dp).fillMaxWidth())
                    }
                    Spacer(Modifier.height(8.dp))
                    val left = (beam.expiresAtEpochSec - now).coerceAtLeast(0)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            strings.expiresIn(formatWait(left)),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) {
                            Icon(Icons.Outlined.ContentCopy, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurface)
                            Spacer(Modifier.width(6.dp))
                            Text(strings.copy, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(Icons.Outlined.WarningAmber, null, Modifier.size(18.dp), tint = BeemColors.warning)
                        Spacer(Modifier.width(8.dp))
                        Text(strings.beamShareWarning, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            BeamPhase.Sending -> Busy(strings.beamSending)
            BeamPhase.Done -> Text(strings.beamDone, color = BeemColors.online)
            BeamPhase.Expired -> Text(strings.beamExpired)
            BeamPhase.Cancelled -> Text(strings.beamCancelled)
            BeamPhase.Failed -> Text(strings.beamFailed(beam.detail), color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(12.dp))
        val active = beam.phase == BeamPhase.Preparing || beam.phase == BeamPhase.Ready || beam.phase == BeamPhase.Sending
        if (active) {
            SecondaryButton(strings.cancel, onClick = controller::cancelBeam)
        } else {
            SecondaryButton(strings.close, onClick = controller::dismissBeam)
        }
    }
}

@Composable
private fun Busy(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun OpenBeamDialog(status: BeamOpenStatus?, controller: BeemController, onClose: () -> Unit) {
    val strings = LocalStrings.current
    var code by remember { mutableStateOf("") }
    LaunchedEffect(status) { if (status == BeamOpenStatus.Connected) onClose() }
    AlertDialog(
        onDismissRequest = { if (status != BeamOpenStatus.Connecting) { controller.clearBeamOpen(); onClose() } },
        title = { Text(strings.beamOpenTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (status) {
                    BeamOpenStatus.Connecting -> Busy(strings.beamConnecting)
                    else -> {
                        Text(strings.beamOpenHint, style = MaterialTheme.typography.bodySmall)
                        if (isCameraScanSupported) {
                            QrScanner(
                                onScanned = { controller.openBeam(it) },
                                onPermissionFlow = {},
                                modifier = Modifier.fillMaxWidth().aspectRatio(1f)
                            )
                        }
                        OutlinedTextField(
                            value = code,
                            onValueChange = { code = it.trim() },
                            label = { Text(strings.beamField) },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                            shape = RoundedCornerShape(16.dp),
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (status is BeamOpenStatus.Failed) {
                            Text(
                                when (status.reason) {
                                    "invalid" -> strings.beamInvalid
                                    "expired" -> strings.beamLinkExpired
                                    "unreachable" -> strings.peerUnreachable
                                    else -> strings.beamFailed(status.reason)
                                },
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (status != BeamOpenStatus.Connecting) {
                TextButton(enabled = code.isNotBlank(), onClick = { controller.openBeam(code) }) {
                    Text(strings.connect, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        },
        dismissButton = {
            if (status != BeamOpenStatus.Connecting) {
                TextButton(onClick = { controller.clearBeamOpen(); onClose() }) { Text(strings.cancel) }
            }
        }
    )
}
