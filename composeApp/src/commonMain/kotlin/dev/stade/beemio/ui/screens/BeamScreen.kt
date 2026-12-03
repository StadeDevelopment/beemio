package dev.stade.beemio.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.stade.beemio.ui.BeemController
import dev.stade.beemio.ui.BeemUiState
import dev.stade.beemio.ui.TorPhase
import dev.stade.beemio.ui.components.CardSurface
import dev.stade.beemio.ui.components.PrimaryButton
import dev.stade.beemio.ui.components.SecondaryButton
import dev.stade.beemio.ui.components.SettingsGroup
import dev.stade.beemio.ui.components.SettingsRow
import dev.stade.beemio.ui.components.SettingsSectionLabel
import dev.stade.beemio.ui.components.Tag
import dev.stade.beemio.ui.components.LocalToast
import dev.stade.beemio.ui.components.TorChip
import dev.stade.beemio.ui.components.formatBytes
import dev.stade.beemio.ui.components.platformIcon
import dev.stade.beemio.ui.i18n.LocalStrings
import dev.stade.beemio.ui.pickFiles
import dev.stade.beemio.ui.supportsFileDrop
import dev.stade.beemio.ui.theme.BeemColors
import kotlinx.coroutines.launch

private const val MAX_DRAFT_CHARS = 16_000

@Composable
fun ScreenTitle(title: String, trailing: @Composable (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 28.dp, end = 16.dp, top = 24.dp, bottom = 20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.headlineLarge, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

@Composable
fun BeamScreen(state: BeemUiState, controller: BeemController, bottomPadding: androidx.compose.ui.unit.Dp, onPair: () -> Unit) {
    val strings = LocalStrings.current
    val scope = rememberCoroutineScope()
    val toast = LocalToast.current
    val pick: () -> Unit = { scope.launch { controller.addFiles(pickFiles()) } }
    val draft = state.sharedText
    val hasText = !draft.isNullOrBlank()
    val canSend = (state.selected.isNotEmpty() || hasText) && state.tor.phase == TorPhase.Ready
    var openingBeam by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomPadding)) {
        item { ScreenTitle(strings.beamTitle) { TorChip(state.tor) } }
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp), horizontalArrangement = Arrangement.End) {
                if (draft == null) {
                    TextButton(onClick = { controller.updateText("") }) {
                        Icon(Icons.AutoMirrored.Outlined.Notes, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.width(6.dp))
                        Text(strings.more.textAction, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
                TextButton(onClick = { openingBeam = true }, enabled = state.tor.phase == TorPhase.Ready) {
                    Icon(Icons.Outlined.Link, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.width(6.dp))
                    Text(strings.beamOpen, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        state.beam?.let { b ->
            item {
                BeamStatusCard(b, controller)
                Spacer(Modifier.height(14.dp))
            }
        }

        if (draft != null) {
            item {
                CardSurface {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(strings.more.textAction, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            clipboard.getText()?.text?.let { controller.updateText(it) }
                        }) {
                            Icon(Icons.Outlined.ContentPaste, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurface)
                            Spacer(Modifier.width(6.dp))
                            Text(strings.more.pasteClipboard, color = MaterialTheme.colorScheme.onSurface)
                        }
                        IconButton(onClick = controller::clearSharedText) {
                            Icon(Icons.Outlined.Close, strings.remove, Modifier.size(18.dp))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = draft,
                        onValueChange = controller::updateText,
                        placeholder = { Text(strings.more.textHint) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 220.dp),
                        shape = RoundedCornerShape(16.dp)
                    )
                    if (draft.length >= MAX_DRAFT_CHARS) {
                        Spacer(Modifier.height(6.dp))
                        Text(strings.more.textTooLong, style = MaterialTheme.typography.bodySmall, color = BeemColors.warning)
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
        }

        item {
            if (state.selected.isEmpty()) {
                DropZone(onPick = pick)
            } else {
                CardSurface {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            strings.filesSelected(state.selected.size, formatBytes(state.selected.sumOf { it.size })),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = pick) { Text("+", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface) }
                        TextButton(onClick = controller::clearFiles) { Text(strings.clear, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    Spacer(Modifier.height(4.dp))
                    state.selected.take(50).forEachIndexed { index, f ->
                        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Description, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(formatBytes(f.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (f.risky) {
                                        Spacer(Modifier.width(8.dp))
                                        Tag(strings.riskyFile, BeemColors.warning)
                                    }
                                }
                            }
                            IconButton(onClick = { controller.removeFile(index) }) {
                                Icon(Icons.Outlined.Close, strings.remove, Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }

        item { SettingsSectionLabel(strings.sendTo) }

        item {
            if (state.peers.isEmpty()) {
                CardSurface {
                    Text(strings.noPeersTitle, style = MaterialTheme.typography.titleMedium)
                    Text(strings.noPeersBody, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    SecondaryButton(strings.pairNow, onClick = onPair)
                }
            } else {
                SettingsGroup {
                    state.peers.forEach { peer ->
                        row {
                            SettingsRow(
                                title = peer.label,
                                subtitle = peer.beemId,
                                icon = platformIcon(peer.platform, peer.kind),
                                enabled = canSend,
                                onClick = {
                                    if (hasText) controller.sendText(peer.key)
                                    if (state.selected.isNotEmpty()) controller.send(peer.key)
                                    toast.show(strings.beemd)
                                },
                                trailing = {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Send, null, Modifier.size(20.dp),
                                        tint = if (canSend) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
        if (state.selected.isNotEmpty() && state.beam == null) {
            item { Spacer(Modifier.height(14.dp)) }
            item { BeamCreateCard(enabled = canSend, onCreate = controller::createBeam) }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }

    if (openingBeam) OpenBeamDialog(state.beamOpen, controller, onClose = { openingBeam = false })
}

@Composable
private fun DropZone(onPick: () -> Unit) {
    val strings = LocalStrings.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .border(1.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(28.dp)),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            Modifier.padding(vertical = 40.dp, horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                Modifier.size(64.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.size(64.dp)) {}
                Icon(Icons.Outlined.FileUpload, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurface)
            }
            Spacer(Modifier.height(10.dp))
            Text(if (supportsFileDrop) strings.dropHere else strings.chooseFiles, style = MaterialTheme.typography.titleMedium)
            if (supportsFileDrop) {
                Text(strings.dropHint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(14.dp))
            PrimaryButton(strings.chooseFiles, onClick = onPick)
        }
    }
}
