package dev.stade.beemio.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.stade.beemio.core.PairKind
import dev.stade.beemio.ui.components.HOME_BAR_HEIGHT
import dev.stade.beemio.ui.components.HomeActionBar
import dev.stade.beemio.ui.components.LocalToast
import dev.stade.beemio.ui.components.ToastHost
import dev.stade.beemio.ui.components.rememberToastState
import dev.stade.beemio.ui.components.HomeDestination
import dev.stade.beemio.ui.components.Tag
import dev.stade.beemio.ui.components.backdropSource
import dev.stade.beemio.ui.components.formatBytes
import dev.stade.beemio.ui.components.rememberBackdropState
import dev.stade.beemio.ui.i18n.LocalStrings
import dev.stade.beemio.ui.i18n.localeToLayoutDirection
import dev.stade.beemio.ui.i18n.localeToStrings
import dev.stade.beemio.ui.screens.ActivityScreen
import dev.stade.beemio.ui.screens.BeamScreen
import dev.stade.beemio.ui.screens.DevicesScreen
import dev.stade.beemio.ui.screens.LockScreen
import dev.stade.beemio.ui.screens.OnboardingScreen
import dev.stade.beemio.ui.screens.PairScreen
import dev.stade.beemio.ui.screens.SasDialogContent
import dev.stade.beemio.ui.screens.SettingsScreen
import dev.stade.beemio.ui.theme.BeemColors
import dev.stade.beemio.ui.theme.BeemioTheme

@Composable
fun BeemioApp(controller: BeemController) {
    val locale = UiSettings.locale.value
    CompositionLocalProvider(
        LocalStrings provides localeToStrings(locale),
        LocalLayoutDirection provides localeToLayoutDirection(locale)
    ) {
        BeemioTheme {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                val state by controller.state.collectAsState()
                when (state.vault) {
                    VaultPhase.NotSetUp -> Box(Modifier.statusBarsPadding().navigationBarsPadding()) {
                        OnboardingScreen(controller.defaultDeviceLabel, state.generating, state.unlockError == UnlockError.Storage, controller::completeOnboarding)
                    }
                    VaultPhase.Locked -> Box(Modifier.statusBarsPadding().navigationBarsPadding()) {
                        LockScreen(state, controller)
                    }
                    VaultPhase.Unlocked -> Home(state, controller)
                }
            }
        }
    }
}

@Composable
private fun Home(state: BeemUiState, controller: BeemController) {
    var destination by remember { mutableStateOf(HomeDestination.Beam) }
    var pairing by remember { mutableStateOf<PairKind?>(null) }
    val backdrop = rememberBackdropState()
    val barSpace = HOME_BAR_HEIGHT + 16.dp
    val toast = rememberToastState()

    LaunchedEffect(state.shareSerial) {
        if (state.shareSerial > 0) {
            pairing = null
            destination = HomeDestination.Beam
        }
    }

    SystemBackHandler(enabled = pairing != null || destination != HomeDestination.Beam) {
        if (pairing != null) pairing = null else destination = HomeDestination.Beam
    }

    CompositionLocalProvider(LocalToast provides toast) {
    Box(
        Modifier.fillMaxSize().statusBarsPadding().fileDrop { files ->
            controller.addFiles(files)
            pairing = null
            destination = HomeDestination.Beam
        }
    ) {
        Box(
            Modifier.fillMaxSize().backdropSource(backdrop, enabled = pairing == null),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                AnimatedContent(
                    targetState = pairing to destination,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                    label = "nav"
                ) { (pair, dest) ->
                    if (pair != null) {
                        Box(Modifier.navigationBarsPadding()) {
                            PairScreen(pair, state, controller, onDone = { pairing = null })
                        }
                    } else when (dest) {
                        HomeDestination.Beam -> BeamScreen(state, controller, barSpace, onPair = {
                            pairing = PairKind.OwnDevice
                        })
                        HomeDestination.Devices -> DevicesScreen(state, controller, barSpace, onPair = { pairing = it })
                        HomeDestination.Activity -> ActivityScreen(state, controller, barSpace)
                        HomeDestination.Settings -> SettingsScreen(state, controller, barSpace)
                    }
                }
            }
        }
        if (pairing == null) {
            HomeActionBar(
                selected = destination,
                onSelect = { destination = it },
                backdrop = backdrop,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
            )
        }
        ToastHost(toast, Modifier.align(Alignment.TopCenter))
    }
    }

    state.pairingPrompt?.let { prompt ->
        val strings = LocalStrings.current
        AlertDialog(
            onDismissRequest = {},
            title = { Text(strings.sasTitle) },
            text = { SasDialogContent(prompt.sas, prompt.peerLabel, prompt.peerId) },
            confirmButton = {
                TextButton(onClick = { controller.answerPairing(true) }) {
                    Text(strings.sasMatch, color = MaterialTheme.colorScheme.onSurface)
                }
            },
            dismissButton = {
                TextButton(onClick = { controller.answerPairing(false) }) {
                    Text(strings.sasMismatch, color = MaterialTheme.colorScheme.error)
                }
            }
        )
    }

    if (state.incomingOffer == null && state.pairingPrompt == null) {
        state.incomingTexts.firstOrNull()?.let { incoming ->
            val strings = LocalStrings.current
            val clipboard = LocalClipboardManager.current
            AlertDialog(
                onDismissRequest = { controller.dismissIncomingText(incoming.id) },
                title = { Text(strings.more.incomingText(incoming.peerLabel)) },
                text = {
                    SelectionContainer {
                        Text(
                            incoming.text,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(incoming.text))
                        toast.show(strings.copied)
                        controller.dismissIncomingText(incoming.id)
                    }) { Text(strings.copy, color = MaterialTheme.colorScheme.onSurface) }
                },
                dismissButton = {
                    TextButton(onClick = { controller.dismissIncomingText(incoming.id) }) {
                        Text(strings.close, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            )
        }
    }

    state.incomingOffer?.let { offer ->
        val strings = LocalStrings.current
        AlertDialog(
            onDismissRequest = {},
            title = { Text(strings.incomingTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(strings.incomingFrom(offer.peerLabel), style = MaterialTheme.typography.bodyMedium)
                    Text(offer.peerId, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        strings.incomingSummary(offer.files.size, formatBytes(offer.totalBytes)),
                        style = MaterialTheme.typography.titleSmall
                    )
                    LazyColumn(Modifier.heightIn(max = 240.dp)) {
                        items(offer.files) { f ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Description, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.width(10.dp))
                                Text(f.path, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                if (f.risky) {
                                    Spacer(Modifier.width(6.dp))
                                    Tag(strings.riskyFile, BeemColors.warning)
                                }
                            }
                        }
                    }
                    if (offer.files.any { it.risky }) {
                        Row(verticalAlignment = Alignment.Top) {
                            Icon(Icons.Outlined.WarningAmber, null, Modifier.size(18.dp), tint = BeemColors.warning)
                            Spacer(Modifier.width(8.dp))
                            Text(strings.incomingRisky, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { controller.answerOffer(true) }) { Text(strings.accept, color = MaterialTheme.colorScheme.onSurface) }
            },
            dismissButton = {
                TextButton(onClick = { controller.answerOffer(false) }) { Text(strings.decline, color = MaterialTheme.colorScheme.error) }
            }
        )
    }
}
