package dev.stade.beemio.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.stade.beemio.core.DeviceLabel
import dev.stade.beemio.core.PairKind
import dev.stade.beemio.ui.BeemController
import dev.stade.beemio.ui.BeemUiState
import dev.stade.beemio.ui.PeerUi
import dev.stade.beemio.ui.components.CardSurface
import dev.stade.beemio.ui.components.MonoFamily
import dev.stade.beemio.ui.components.PrimaryButton
import dev.stade.beemio.ui.components.SettingsGroup
import dev.stade.beemio.ui.components.SettingsRow
import dev.stade.beemio.ui.components.SettingsSectionLabel
import dev.stade.beemio.ui.components.platformIcon
import dev.stade.beemio.ui.UiSettings
import dev.stade.beemio.ui.i18n.LocalStrings
import dev.stade.beemio.ui.i18n.upperFor
import dev.stade.beemio.ui.theme.BeemColors
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

@Composable
fun DevicesScreen(state: BeemUiState, controller: BeemController, bottomPadding: Dp, onPair: (PairKind) -> Unit) {
    val strings = LocalStrings.current
    val clipboard = LocalClipboardManager.current
    var removing by remember { mutableStateOf<PeerUi?>(null) }
    var renaming by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomPadding)) {
        item { ScreenTitle(strings.devicesTitle) }
        item {
            CardSurface {
                Text(strings.yourId.upperFor(UiSettings.locale.value), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(state.deviceLabel, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = { renaming = true }) {
                        Icon(Icons.Outlined.Edit, strings.rename, Modifier.size(18.dp))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        state.beemId,
                        style = MaterialTheme.typography.bodyLarge.copy(fontFamily = MonoFamily),
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { clipboard.setText(AnnotatedString(state.beemId)) }) {
                        Icon(Icons.Outlined.ContentCopy, strings.copy, Modifier.size(18.dp))
                    }
                }
                Text(strings.idExplainer, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(16.dp))
                PrimaryButton(strings.pairDevice, onClick = { onPair(PairKind.OwnDevice) }, modifier = Modifier.fillMaxWidth())
            }
        }
        if (state.hasUnsavedChanges) {
            item {
                Spacer(Modifier.height(12.dp))
                CardSurface { Text(strings.more.changesNotSaved, style = MaterialTheme.typography.bodyMedium, color = BeemColors.warning) }
            }
        }
        if (state.removedFromRing) {
            item {
                Spacer(Modifier.height(12.dp))
                CardSurface { Text(strings.removedFromRing, style = MaterialTheme.typography.bodyMedium, color = BeemColors.warning) }
            }
        }
        val groups = listOf(
            strings.myDevices to state.peers.filter { it.kind == PairKind.OwnDevice },
            strings.contacts to state.peers.filter { it.kind == PairKind.Contact }
        )
        for ((title, list) in groups) {
            if (list.isEmpty()) continue
            item { SettingsSectionLabel(title) }
            if (title == strings.myDevices) {
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 28.dp, end = 16.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            state.ringSyncedAtEpochSec?.let { strings.lastSync(formatTime(it)) } ?: strings.neverSynced,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = controller::syncNow) {
                            Icon(Icons.Outlined.Sync, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurface)
                            Spacer(Modifier.width(6.dp))
                            Text(strings.syncNow, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
            item {
                SettingsGroup {
                    list.forEach { peer ->
                        row {
                            SettingsRow(
                                title = peer.label,
                                subtitle = peer.beemId + " · " + if (peer.viaRing) strings.syncedTag else strings.pairedOn(formatDate(peer.pairedAtEpochSec)),
                                icon = platformIcon(peer.platform, peer.kind),
                                trailing = {
                                    IconButton(onClick = { removing = peer }) {
                                        Icon(Icons.Outlined.DeleteOutline, strings.remove, Modifier.size(20.dp))
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp).fillMaxWidth().padding(16.dp)) }
    }

    if (renaming) {
        var text by remember { mutableStateOf(state.deviceLabel) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(strings.rename) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = DeviceLabel.fit(it) },
                    singleLine = true,
                    label = { Text(strings.deviceName) },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(enabled = text.isNotBlank(), onClick = { controller.renameDevice(text); renaming = false }) {
                    Text(strings.save, color = MaterialTheme.colorScheme.onSurface)
                }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(strings.cancel) } }
        )
    }

    removing?.let { peer ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(strings.removePeerTitle(peer.label)) },
            text = { Text(if (peer.kind == PairKind.OwnDevice) strings.removeOwnDeviceBody else strings.removePeerBody) },
            confirmButton = {
                TextButton(onClick = { controller.removePeer(peer.key); removing = null }) {
                    Text(strings.remove, color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(strings.cancel) } }
        )
    }
}

private fun formatTime(epochSec: Long): String {
    val dt = Instant.fromEpochSeconds(epochSec).toLocalDateTime(TimeZone.currentSystemDefault())
    return "${dt.hour.toString().padStart(2, '0')}:${dt.minute.toString().padStart(2, '0')}"
}

private fun formatDate(epochSec: Long): String {
    val dt = Instant.fromEpochSeconds(epochSec).toLocalDateTime(TimeZone.currentSystemDefault())
    return "${dt.dayOfMonth.toString().padStart(2, '0')}.${dt.monthNumber.toString().padStart(2, '0')}.${dt.year}"
}
