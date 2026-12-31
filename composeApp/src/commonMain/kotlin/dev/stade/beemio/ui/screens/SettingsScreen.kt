package dev.stade.beemio.ui.screens

import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import dev.stade.beemio.ui.UpdateUi
import dev.stade.beemio.ui.UpdatePhase
import dev.stade.beemio.update.RELEASE_REPO
import dev.stade.beemio.ui.theme.BeemColors
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Email
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import dev.stade.beemio.ui.components.BrandIcons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Grid3x3
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.stade.beemio.APP_VERSION
import dev.stade.beemio.ui.AutoLockOptions
import dev.stade.beemio.ui.BeemController
import dev.stade.beemio.ui.BeemUiState
import dev.stade.beemio.ui.KeyProtection
import dev.stade.beemio.ui.PromptText
import dev.stade.beemio.ui.SystemBackHandler
import dev.stade.beemio.ui.ThemeMode
import dev.stade.beemio.ui.TorPhase
import dev.stade.beemio.ui.UiSettings
import dev.stade.beemio.ui.components.ActionSettingsRow
import dev.stade.beemio.ui.components.ChoiceSettingsRow
import dev.stade.beemio.ui.components.NavigationSettingsRow
import dev.stade.beemio.ui.components.SettingsGroup
import dev.stade.beemio.ui.components.SettingsSectionLabel
import dev.stade.beemio.ui.components.SettingsSpacer
import dev.stade.beemio.ui.components.SubpageTopBar
import dev.stade.beemio.ui.components.SwitchSettingsRow
import dev.stade.beemio.ui.components.isKeypadSupported
import dev.stade.beemio.ui.i18n.AppLocale
import dev.stade.beemio.ui.i18n.LocalStrings
import dev.stade.beemio.ui.i18n.upperFor
import dev.stade.beemio.ui.i18n.localeDisplayName
import dev.stade.beemio.ui.theme.BeemioMark
import kotlinx.coroutines.delay

private enum class Page { Main, Theme, Language, Network, Security, AutoLock, About, Licenses, ChangePin, SetDuress }

@Composable
fun SettingsScreen(state: BeemUiState, controller: BeemController, bottomPadding: Dp) {
    var page by remember { mutableStateOf(Page.Main) }
    SystemBackHandler(enabled = page != Page.Main) {
        page = when (page) {
            Page.AutoLock, Page.ChangePin, Page.SetDuress -> Page.Security
            Page.Licenses -> Page.About
            else -> Page.Main
        }
    }
    AnimatedContent(targetState = page, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "settingsPage") { p ->
        when (p) {
            Page.Main -> MainPage(state, controller, bottomPadding) { page = it }
            Page.Theme -> ThemePage(bottomPadding) { page = Page.Main }
            Page.Language -> LanguagePage(bottomPadding) { page = Page.Main }
            Page.Network -> NetworkPage(state, controller, bottomPadding) { page = Page.Main }
            Page.Security -> SecurityPage(state, controller, bottomPadding, open = { page = it }) { page = Page.Main }
            Page.AutoLock -> AutoLockPage(state, controller, bottomPadding) { page = Page.Security }
            Page.About -> AboutPage(bottomPadding, state, controller, openLicenses = { page = Page.Licenses }) { page = Page.Main }
            Page.Licenses -> LicensesPage(bottomPadding) { page = Page.About }
            Page.ChangePin -> PinSetupScreen(
                PinSetupMode.Change, controller, state.security.scrambledPad,
                onDone = { page = Page.Security }, onCancel = { page = Page.Security }
            )
            Page.SetDuress -> PinSetupScreen(
                PinSetupMode.Duress, controller, state.security.scrambledPad,
                onDone = { page = Page.Security }, onCancel = { page = Page.Security }
            )
        }
    }
}

@Composable
private fun Subpage(title: String, bottomPadding: Dp, onBack: () -> Unit, content: LazyListScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        SubpageTopBar(title, onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomPadding)) {
            content()
            item { SettingsSpacer() }
        }
    }
}

@Composable
private fun MainPage(state: BeemUiState, controller: BeemController, bottomPadding: Dp, open: (Page) -> Unit) {
    val strings = LocalStrings.current
    var confirmReset by remember { mutableStateOf(false) }
    val locale = UiSettings.locale.value
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomPadding)) {
        item { ProfileHeader(state) }
        item {
            SettingsSectionLabel(strings.sectionAppearance)
            SettingsGroup {
                row {
                    NavigationSettingsRow(
                        Icons.Filled.Palette, strings.theme, themeLabel(UiSettings.themeMode.value),
                        iconTint = MaterialTheme.colorScheme.tertiary
                    ) { open(Page.Theme) }
                }
            }
        }
        item {
            SettingsSectionLabel(strings.language)
            SettingsGroup {
                row { NavigationSettingsRow(Icons.Filled.Translate, strings.language, localeDisplayName(locale)) { open(Page.Language) } }
            }
        }
        item {
            SettingsSectionLabel(strings.sectionReceiving)
            SettingsGroup {
                row { ActionSettingsRow(Icons.Filled.Folder, strings.saveTo, state.downloadDir) }
            }
        }
        item {
            SettingsSectionLabel(strings.networkSection2)
            SettingsGroup {
                row { NavigationSettingsRow(Icons.Filled.Public, strings.torSettingsTitle, torLabel(state)) { open(Page.Network) } }
            }
        }
        item {
            SettingsSectionLabel(strings.sectionSecurity)
            SettingsGroup {
                row {
                    NavigationSettingsRow(Icons.Filled.Lock, strings.securitySettingsTitle, strings.securitySettingsSubtitle) { open(Page.Security) }
                }
            }
        }
        item {
            SettingsSectionLabel(strings.sectionAbout)
            SettingsGroup {
                row { NavigationSettingsRow(Icons.Filled.Info, strings.sectionAbout, strings.aboutSubtitle) { open(Page.About) } }
            }
        }
        item {
            SettingsSectionLabel(strings.accountSection)
            SettingsGroup {
                row {
                    ActionSettingsRow(
                        Icons.AutoMirrored.Filled.Logout, strings.resetApp, strings.resetSubtitle,
                        iconTint = MaterialTheme.colorScheme.error, titleColor = MaterialTheme.colorScheme.error
                    ) { confirmReset = true }
                }
            }
        }
        item { SettingsSpacer() }
    }
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            icon = { Icon(Icons.Filled.WarningAmber, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(strings.resetConfirmTitle) },
            text = { Text(strings.resetConfirmBody, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                Button(
                    onClick = { confirmReset = false; controller.resetEverything() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                ) { Text(strings.resetAndWipe) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(strings.cancel) } }
        )
    }
}

@Composable
private fun ProfileHeader(state: BeemUiState) {
    val strings = LocalStrings.current
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2000)
            copied = false
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp))
            .background(MaterialTheme.colorScheme.primaryContainer)
            .padding(top = 20.dp, bottom = 28.dp, start = 24.dp, end = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            strings.settingsTitle, style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(16.dp))
        Surface(Modifier.size(84.dp), shape = CircleShape, color = MaterialTheme.colorScheme.primary) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    state.deviceLabel.take(1).upperFor(UiSettings.locale.value),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onPrimary
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(state.deviceLabel, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
        Spacer(Modifier.height(6.dp))
        Text(strings.yourId, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.65f))
        Spacer(Modifier.height(16.dp))
        Surface(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable {
                clipboard.setText(AnnotatedString(state.beemId))
                copied = true
            },
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
        ) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (copied) Icons.Filled.Check else Icons.Filled.Fingerprint, null, Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = if (copied) 1f else 0.7f)
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (copied) strings.copied else strings.identityLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.65f)
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        state.beemId,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                Icon(Icons.Filled.ContentCopy, strings.copy, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.5f))
            }
        }
    }
}

@Composable
private fun themeLabel(mode: ThemeMode): String {
    val strings = LocalStrings.current
    return when (mode) {
        ThemeMode.System -> strings.themeSystem
        ThemeMode.Light -> strings.themeLight
        ThemeMode.Dark -> strings.themeDark
    }
}

@Composable
private fun torLabel(state: BeemUiState): String {
    val strings = LocalStrings.current
    return when (state.tor.phase) {
        TorPhase.Ready -> strings.torReady
        TorPhase.Bootstrapping -> strings.torBootstrapping(state.tor.percent)
        TorPhase.Failed -> strings.torFailed
        TorPhase.Starting -> strings.torStarting
    }
}

@Composable
private fun ThemePage(bottomPadding: Dp, onBack: () -> Unit) {
    val strings = LocalStrings.current
    val current = UiSettings.themeMode.value
    Subpage(strings.theme, bottomPadding, onBack) {
        item {
            Spacer(Modifier.height(8.dp))
            SettingsGroup {
                ThemeMode.entries.forEach { mode ->
                    row { ChoiceSettingsRow(themeLabel(mode), mode == current) { UiSettings.setThemeMode(mode) } }
                }
            }
        }
    }
}

@Composable
private fun LanguagePage(bottomPadding: Dp, onBack: () -> Unit) {
    val strings = LocalStrings.current
    val current = UiSettings.locale.value
    Subpage(strings.language, bottomPadding, onBack) {
        item {
            Spacer(Modifier.height(8.dp))
            SettingsGroup {
                AppLocale.entries.forEach { locale ->
                    row { ChoiceSettingsRow(localeDisplayName(locale), locale == current) { UiSettings.setLocale(locale) } }
                }
            }
        }
    }
}

@Composable
private fun NetworkPage(state: BeemUiState, controller: BeemController, bottomPadding: Dp, onBack: () -> Unit) {
    val strings = LocalStrings.current
    var editing by remember { mutableStateOf(false) }
    Subpage(strings.networkSection2, bottomPadding, onBack) {
        item {
            Spacer(Modifier.height(8.dp))
            SettingsGroup {
                row { ActionSettingsRow(Icons.Filled.Public, strings.torSettingsTitle, torLabel(state)) }
                row { NavigationSettingsRow(Icons.Filled.Route, strings.bridges, strings.bridgesHint) { editing = true } }
            }
            Spacer(Modifier.height(16.dp))
            SettingsGroup {
                row {
                    SwitchSettingsRow(
                        Icons.Filled.Wifi, strings.more.lanBoost, strings.more.lanBoostSubtitle,
                        checked = state.lanBoost, onCheckedChange = controller::setLanBoost
                    )
                }
            }
        }
    }
    if (editing) {
        var text by remember { mutableStateOf(state.bridges) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(strings.bridges) },
            text = {
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, minLines = 4,
                    shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = { TextButton(onClick = { controller.setBridges(text.trim()); editing = false }) { Text(strings.save) } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text(strings.cancel) } }
        )
    }
}

@Composable
private fun SecurityPage(state: BeemUiState, controller: BeemController, bottomPadding: Dp, open: (Page) -> Unit, onBack: () -> Unit) {
    val strings = LocalStrings.current
    val sec = state.security
    var duressDialog by remember { mutableStateOf(false) }
    Subpage(strings.securitySettingsTitle, bottomPadding, onBack) {
        item {
            SettingsSectionLabel(strings.sectionSecurity)
            SettingsGroup {
                row { NavigationSettingsRow(Icons.Filled.Key, strings.changePin, strings.changePinSubtitle) { open(Page.ChangePin) } }
                if (sec.biometricAvailable) {
                    row {
                        SwitchSettingsRow(
                            Icons.Filled.Fingerprint, strings.biometricUnlock,
                            if (sec.biometricEnabled) strings.biometricOn else strings.biometricOff,
                            checked = sec.biometricEnabled,
                            onCheckedChange = { on ->
                                controller.setBiometric(on, PromptText(strings.biometricEnrollTitle, strings.biometricPromptSubtitle, strings.cancel))
                            }
                        )
                    }
                }
                if (isKeypadSupported) {
                    row {
                        SwitchSettingsRow(
                            Icons.Filled.Grid3x3, strings.scrambledPad,
                            if (sec.scrambledPad) strings.scrambleOn else strings.scrambleOff,
                            checked = sec.scrambledPad, onCheckedChange = controller::setScrambledPad
                        )
                    }
                }
                row {
                    NavigationSettingsRow(
                        Icons.Filled.ReportProblem, strings.duressPin,
                        if (sec.hasDuressPin) strings.duressSet else strings.duressNotSet,
                        iconTint = MaterialTheme.colorScheme.error
                    ) { if (sec.hasDuressPin) duressDialog = true else open(Page.SetDuress) }
                }
            }
        }
        item {
            SettingsSectionLabel(strings.autoLock)
            SettingsGroup {
                row {
                    NavigationSettingsRow(Icons.Filled.Timer, strings.autoLock, strings.autoLockSubtitle(strings.autoLockLabel(sec.autoLockSeconds))) {
                        open(Page.AutoLock)
                    }
                }
                row { ActionSettingsRow(Icons.Filled.Lock, strings.lockNow) { controller.lockNow() } }
            }
        }
        if (sec.keyProtection == KeyProtection.File) {
            item {
                Spacer(Modifier.height(16.dp))
                SettingsGroup {
                    row { ActionSettingsRow(Icons.Filled.WarningAmber, strings.keyProtection, strings.keyFileWarning, iconTint = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    if (duressDialog) {
        AlertDialog(
            onDismissRequest = { duressDialog = false },
            icon = { Icon(Icons.Filled.ReportProblem, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(strings.duressPin) },
            text = { Text(strings.duressPinHint, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = { duressDialog = false; open(Page.SetDuress) }) { Text(strings.setNewDuress) }
            },
            dismissButton = {
                TextButton(onClick = { duressDialog = false; controller.clearDuressPin() }) {
                    Text(strings.removeDuress, color = MaterialTheme.colorScheme.error)
                }
            }
        )
    }
}

@Composable
private fun AutoLockPage(state: BeemUiState, controller: BeemController, bottomPadding: Dp, onBack: () -> Unit) {
    val strings = LocalStrings.current
    Subpage(strings.autoLock, bottomPadding, onBack) {
        item {
            Spacer(Modifier.height(8.dp))
            SettingsGroup {
                AutoLockOptions.ALL.forEach { seconds ->
                    row {
                        ChoiceSettingsRow(strings.autoLockLabel(seconds), seconds == state.security.autoLockSeconds) {
                            controller.setAutoLock(seconds)
                        }
                    }
                }
            }
        }
    }
}

private class SocialLink(val label: String, val handle: String, val icon: ImageVector, val url: String)

private val socialLinks = listOf(
    SocialLink("X", "@stadeapp", BrandIcons.X, "https://x.com/stadeapp"),
    SocialLink("Instagram", "@stade.dev", BrandIcons.Instagram, "https://instagram.com/stade.dev"),
    SocialLink("GitHub", "StadeDevelopment", BrandIcons.GitHub, "https://github.com/StadeDevelopment"),
    SocialLink("Discord", "", BrandIcons.Discord, "https://discord.gg/stade"),
    SocialLink("Website", "stade.dev", Icons.Filled.Public, "https://stade.dev"),
    SocialLink("Email", "contact@stade.dev", Icons.Filled.Email, "mailto:contact@stade.dev")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AboutPage(bottomPadding: Dp, state: BeemUiState, controller: BeemController, openLicenses: () -> Unit, onBack: () -> Unit) {
    val strings = LocalStrings.current
    val uriHandler = LocalUriHandler.current
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            modifier = Modifier.background(MaterialTheme.colorScheme.primaryContainer),
            title = { Text(strings.sectionAbout) },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = strings.back) }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = Color.Transparent,
                titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                navigationIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer
            )
        )
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottomPadding + 32.dp)) {
            item { AboutHeader() }
            if (state.update.offered) item { UpdatesSection(state.update, controller) }
            item {
                SettingsSpacer()
                SettingsGroup {
                    row {
                        NavigationSettingsRow(Icons.Filled.Info, strings.licenses.title, strings.licenses.subtitle) { openLicenses() }
                    }
                }
            }
            item {
                Text(
                    strings.aboutFollowUs.upperFor(UiSettings.locale.value),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 28.dp, top = 24.dp, bottom = 6.dp, end = 16.dp)
                )
                val bg = MaterialTheme.colorScheme.surfaceContainerHigh
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    socialLinks.forEachIndexed { index, link ->
                        val first = index == 0
                        val last = index == socialLinks.lastIndex
                        val shape = RoundedCornerShape(
                            topStart = if (first) 16.dp else 4.dp, topEnd = if (first) 16.dp else 4.dp,
                            bottomStart = if (last) 16.dp else 4.dp, bottomEnd = if (last) 16.dp else 4.dp
                        )
                        SocialRow(
                            link, strings.aboutLinkComingSoon,
                            onClick = { if (link.url.isNotBlank()) uriHandler.openUri(link.url) },
                            modifier = Modifier.padding(bottom = if (last) 0.dp else 2.dp).background(bg, shape).clip(shape)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdatesSection(update: UpdateUi, controller: BeemController) {
    val strings = LocalStrings.current
    val uriHandler = LocalUriHandler.current
    val phase = update.phase
    val status = when (phase) {
        UpdatePhase.Idle -> null
        UpdatePhase.Checking -> strings.more.updateChecking
        UpdatePhase.UpToDate -> strings.more.updateUpToDate
        is UpdatePhase.Available -> strings.more.updateAvailable(phase.version)
        is UpdatePhase.Downloading -> strings.more.updateDownloading((phase.progress * 100).toInt())
        UpdatePhase.Installing -> strings.more.updateInstalling
        is UpdatePhase.Failed -> if (phase.untrusted) strings.more.updateUntrusted else strings.more.updateFailed
    }
    Text(
        strings.more.updatesSection.upperFor(UiSettings.locale.value),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 28.dp, top = 24.dp, bottom = 6.dp, end = 16.dp)
    )
    SettingsGroup {
        row {
            SwitchSettingsRow(
                Icons.Filled.Update, strings.more.updateAuto, strings.more.updateAutoSubtitle,
                checked = update.autoCheck, onCheckedChange = controller::setAutoUpdateCheck
            )
        }
        row {
            when {
                phase is UpdatePhase.Available && phase.installable -> ActionSettingsRow(
                    Icons.Filled.Download, strings.more.updateInstall, status, onClick = controller::installUpdate
                )
                phase is UpdatePhase.Available -> ActionSettingsRow(
                    Icons.Filled.Download, status ?: "", strings.more.updateManual,
                    onClick = { uriHandler.openUri("https://github.com/$RELEASE_REPO/releases/latest") }
                )
                else -> ActionSettingsRow(
                    Icons.Filled.Refresh, strings.more.updateCheck, status,
                    titleColor = MaterialTheme.colorScheme.onSurface,
                    iconTint = if (phase is UpdatePhase.Failed && phase.untrusted) BeemColors.danger else MaterialTheme.colorScheme.primary,
                    onClick = if (phase == UpdatePhase.Checking || phase is UpdatePhase.Downloading || phase == UpdatePhase.Installing) null
                        else controller::checkForUpdate
                )
            }
        }
    }
}

@Composable
private fun AboutHeader() {
    val strings = LocalStrings.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp))
            .background(MaterialTheme.colorScheme.primaryContainer)
            .padding(top = 24.dp, bottom = 32.dp, start = 24.dp, end = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(BeemioMark, contentDescription = null, modifier = Modifier.size(96.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        Spacer(Modifier.height(12.dp))
        Text(strings.appName, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
        Text(
            strings.byStade,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.65f)
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "${strings.aboutVersionLabel} $APP_VERSION",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.65f)
        )
        Spacer(Modifier.height(12.dp))
        Text(
            strings.aboutAppDescription,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun SocialRow(link: SocialLink, comingSoon: String, onClick: () -> Unit, modifier: Modifier) {
    val hasLink = link.url.isNotBlank()
    Row(
        Modifier.fillMaxWidth().then(modifier).clickable(enabled = hasLink, onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val tint = if (hasLink) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(tint.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) { Icon(link.icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp)) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(link.label, style = MaterialTheme.typography.bodyLarge)
            Text(
                if (hasLink) link.handle.ifBlank { link.url } else comingSoon,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (hasLink) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}
