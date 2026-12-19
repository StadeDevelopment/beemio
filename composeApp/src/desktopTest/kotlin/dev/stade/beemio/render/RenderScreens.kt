package dev.stade.beemio.render

import dev.stade.beemio.ui.UpdateUi
import dev.stade.beemio.ui.UpdatePhase
import dev.stade.beemio.ui.screens.BeamScreen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import dev.stade.beemio.ui.components.ToastHost
import dev.stade.beemio.ui.components.rememberToastState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import dev.stade.beemio.core.PairKind
import dev.stade.beemio.security.PinProblem
import dev.stade.beemio.transfer.OutgoingFile
import dev.stade.beemio.ui.BeemController
import dev.stade.beemio.ui.BeemUiState
import dev.stade.beemio.ui.InviteUi
import dev.stade.beemio.ui.KeyProtection
import dev.stade.beemio.ui.PeerUi
import dev.stade.beemio.ui.PromptText
import dev.stade.beemio.ui.SecurityUi
import dev.stade.beemio.ui.TorPhase
import dev.stade.beemio.ui.TorUi
import dev.stade.beemio.ui.VaultPhase
import dev.stade.beemio.ui.i18n.LocalStrings
import dev.stade.beemio.ui.i18n.TurkishStrings
import dev.stade.beemio.ui.screens.AboutPage
import dev.stade.beemio.ui.screens.LicensesPage
import dev.stade.beemio.ui.screens.DevicesScreen
import dev.stade.beemio.ui.screens.LockScreen
import dev.stade.beemio.ui.screens.PairScreen
import dev.stade.beemio.ui.screens.PinSetupMode
import dev.stade.beemio.ui.screens.PinSetupScreen
import dev.stade.beemio.ui.screens.SettingsScreen
import dev.stade.beemio.ui.theme.BeemioTheme
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

private class FakeController(s: BeemUiState) : BeemController {
    override val state = MutableStateFlow(s)
    override val defaultDeviceLabel = "Eren MacBook"
    override fun completeOnboarding(label: String, pin: String) {}
    override fun unlock(pin: String) {}
    override fun unlockWithBiometric(text: PromptText) {}
    override fun setBiometric(enabled: Boolean, text: PromptText) {}
    override fun lockNow() {}
    override fun resetEverything() {}
    override fun changePin(current: String, new: String, onResult: (PinProblem?) -> Unit) {}
    override fun setDuressPin(current: String, duress: String, onResult: (PinProblem?) -> Unit) {}
    override fun clearDuressPin() {}
    override fun setAutoLock(seconds: Int) {}
    override fun setScrambledPad(enabled: Boolean) {}
    override fun onBackground() {}
    override fun onForeground() {}
    override fun addFiles(files: List<OutgoingFile>) {}
    override fun addSharedFiles(files: List<OutgoingFile>) {}
    override fun shareText(text: String) {}
    override fun clearSharedText() {}
    override fun updateText(text: String) {}
    override fun sendText(peerKey: String) {}
    override fun dismissIncomingText(id: Long) {}
    override fun checkForUpdate() {}
    override fun installUpdate() {}
    override fun setAutoUpdateCheck(enabled: Boolean) {}
    override fun setLanBoost(enabled: Boolean) {}
    override fun removeFile(index: Int) {}
    override fun clearFiles() {}
    override fun send(peerKey: String) {}
    override fun createBeam(ttlSeconds: Long) {}
    override fun cancelBeam() {}
    override fun dismissBeam() {}
    override fun openBeam(code: String) {}
    override fun clearBeamOpen() {}
    override fun cancelTransfer(id: Long) {}
    override fun createInvite(kind: PairKind) {}
    override fun dropInvite() {}
    override fun pairWithCode(code: String) {}
    override fun answerPairing(match: Boolean) {}
    override fun clearPairingStatus() {}
    override fun removePeer(key: String) {}
    override fun renameDevice(label: String) {}
    override fun syncNow() {}
    override fun answerOffer(accept: Boolean) {}
    override fun setAskOwnDevices(enabled: Boolean) {}
    override fun setBridges(config: String) {}
}

private fun render(name: String, out: File, times: List<Long> = listOf(0, 2_000_000_000, 4_000_000_000), content: @Composable () -> Unit) {
    ImageComposeScene(460 * 2, 900 * 2, Density(2f)) {
        CompositionLocalProvider(LocalStrings provides TurkishStrings) {
            BeemioTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize()) { content() }
                }
            }
        }
    }.use { scene ->
        times.dropLast(1).forEach { scene.render(it) }
        val image = scene.render(times.last())
        File(out, "$name.png").writeBytes(org.jetbrains.skia.Image.makeFromBitmap(org.jetbrains.skia.Bitmap.makeFromImage(image)).encodeToData()!!.bytes)
    }
}

fun main(args: Array<String>) {
    val out = File(args.firstOrNull() ?: "renders").apply { mkdirs() }
    val base = BeemUiState(
        vault = VaultPhase.Unlocked,
        beemId = "BEEM-K71V-7KD7-WXHE",
        deviceLabel = "Eren MacBook",
        tor = TorUi(TorPhase.Ready, 100),
        security = SecurityUi(autoLockSeconds = 300, hasDuressPin = false, keyProtection = KeyProtection.MacKeychain),
        downloadDir = "/Users/Shared/Downloads/Beemio",
        peers = listOf(PeerUi("k1", "Galaxy A56", "BEEM-WWXH-CWS8-4MW9", "android", PairKind.OwnDevice, 1_764_000_000)),
        invite = InviteUi("BEEMIO:P1:" + "A".repeat(160), PairKind.OwnDevice, 4_000_000_000)
    )
    val c = FakeController(base)
    render("settings", out) { SettingsScreen(base, c, 0.dp) }
    render("about", out) { AboutPage(0.dp, base.copy(update = UpdateUi(UpdatePhase.Available("0.2.0", true), autoCheck = true)), c, openLicenses = {}) {} }
    render("licenses", out) { LicensesPage(0.dp) {} }
    render("beam-text", out) {
        BeamScreen(base.copy(sharedText = "https://github.com/StadeDevelopment\nBu bağlantıya bak"), c, 0.dp) {}
    }
    render("toast", out, listOf(0, 100_000_000, 300_000_000, 700_000_000)) {
        val t = rememberToastState()
        LaunchedEffect(Unit) { t.show("Beem'd!") }
        Box(Modifier.fillMaxSize()) { ToastHost(t) }
    }
    render("lock", out) { LockScreen(base.copy(vault = VaultPhase.Locked), c) }
    render("pin-create", out) { PinSetupScreen(PinSetupMode.Create, null, false, onCancel = {}) }
    render("devices", out) { DevicesScreen(base, c, 0.dp) {} }
    render("pair", out) { PairScreen(PairKind.OwnDevice, base, c) {} }
    println("rendered to ${out.absolutePath}")
}
