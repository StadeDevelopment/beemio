package dev.stade.beemio

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.stade.beemio.crypto.KdfParams
import dev.stade.beemio.crypto.verifyPackagedCore
import dev.stade.beemio.crypto.platformCrypto
import dev.stade.beemio.security.AppVault
import dev.stade.beemio.security.platformBiometricGate
import dev.stade.beemio.security.platformDeviceKeyStores
import dev.stade.beemio.service.BeemService
import dev.stade.beemio.service.LocalOutgoingFile
import dev.stade.beemio.transport.platformTorTransport
import dev.stade.beemio.ui.AppPreferences
import dev.stade.beemio.ui.BeemioApp
import dev.stade.beemio.ui.FileKeyValueStore
import dev.stade.beemio.ui.UiSettings
import kotlinx.coroutines.runBlocking
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File

private fun localFiles(paths: List<String>): List<LocalOutgoingFile> =
    paths.map { File(it) }.filter { it.isAbsolute && it.isFile && it.canRead() }.map { LocalOutgoingFile(it) }

fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("--verify-packaged-core"))) {
        verifyPackagedCore()
        println("Packaged Stade Core PASS")
        return
    }
    val dir = appDirectory()
    val launchPaths = args.map { File(it).absolutePath }
    var deliver: (List<String>) -> Unit = {}
    val early = java.util.Collections.synchronizedList(mutableListOf<String>())
    if (!SingleInstance.acquireOrForward(dir, launchPaths) { paths -> deliver(paths) }) return
    early += launchPaths
    if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.APP_OPEN_FILE)) {
        java.awt.Desktop.getDesktop().setOpenFileHandler { event -> deliver(event.files.map { it.absolutePath }) }
    }
    deliver = { paths -> early += paths }
    val kv = FileKeyValueStore(File(dir, "settings.properties"))
    UiSettings.bind(AppPreferences(kv))
    val downloads = File(File(System.getProperty("user.home"), "Downloads"), "Beemio")
    val service = BeemService(
        dir = dir,
        downloads = downloads,
        platform = platformName,
        defaultDeviceLabel = defaultDeviceLabel(),
        kv = kv,
        vault = AppVault(dir, platformCrypto(), platformDeviceKeyStores(dir), KdfParams.Balanced),
        biometric = platformBiometricGate(dir),
        torFactory = ::platformTorTransport
    )
    Runtime.getRuntime().addShutdownHook(Thread { runCatching { runBlocking { service.close() } } })
    deliver = { paths -> service.addSharedFiles(localFiles(paths)) }
    synchronized(early) { service.addSharedFiles(localFiles(early.toList())); early.clear() }

    application {
        Window(
            onCloseRequest = {
                runCatching { runBlocking { service.close() } }
                exitApplication()
            },
            title = "Beemio",
            icon = painterResource("beemio_icon.png"),
            state = rememberWindowState(size = DpSize(460.dp, 820.dp))
        ) {
            DisposableEffect(window) {
                val listener = object : WindowAdapter() {
                    override fun windowDeactivated(e: WindowEvent?) = service.onBackground()
                    override fun windowIconified(e: WindowEvent?) = service.onBackground()
                    override fun windowActivated(e: WindowEvent?) = service.onForeground()
                }
                window.addWindowListener(listener)
                onDispose { window.removeWindowListener(listener) }
            }
            LaunchedEffect(window) {
                service.state.map { Triple(it.incomingOffer != null, it.pairingPrompt != null, it.shareSerial) }.distinctUntilChanged().collect { (offer, pairing, serial) ->
                    if (offer || pairing || serial > 0) {
                        if (window.isMinimized) window.isMinimized = false
                        window.toFront()
                        window.requestFocus()
                    }
                }
            }
            BeemioApp(service)
        }
    }
}
