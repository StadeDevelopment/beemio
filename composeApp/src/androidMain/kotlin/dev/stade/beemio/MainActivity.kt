package dev.stade.beemio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import dev.stade.beemio.ui.describe
import kotlinx.coroutines.withContext
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import dev.stade.beemio.service.BeemForegroundService
import dev.stade.beemio.ui.VaultPhase
import dev.stade.beemio.ui.i18n.localeToStrings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import android.os.Environment
import android.view.WindowManager
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.stade.beemio.crypto.KdfParams
import dev.stade.beemio.crypto.platformCrypto
import dev.stade.beemio.security.AppVault
import dev.stade.beemio.security.platformBiometricGate
import dev.stade.beemio.security.platformDeviceKeyStores
import dev.stade.beemio.service.BeemService
import dev.stade.beemio.transport.platformTorTransport
import dev.stade.beemio.ui.AppPreferences
import dev.stade.beemio.ui.BeemioApp
import dev.stade.beemio.ui.FileKeyValueStore
import dev.stade.beemio.ui.UiSettings
import java.io.File

object BeemSession {
    private val watcher = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private fun watch(context: Context, service: BeemService) {
        watcher.launch {
            service.state.map { it.vault == VaultPhase.Unlocked }.distinctUntilChanged().collect { unlocked ->
                if (unlocked) BeemForegroundService.start(context) else BeemForegroundService.stop(context)
            }
        }
        watcher.launch {
            service.state.map { it.incomingTexts.lastOrNull() }.distinctUntilChanged().collect { text ->
                if (text == null) {
                    BeemForegroundService.clearText(context)
                } else if (!MainActivity.visible) {
                    BeemForegroundService.showText(context, text.peerLabel)
                }
            }
        }
        watcher.launch {
            service.state.map { it.incomingOffer }.distinctUntilChanged().collect { offer ->
                if (offer == null) {
                    BeemForegroundService.clearIncoming(context)
                } else if (!MainActivity.visible) {
                    BeemForegroundService.showIncoming(context, offer)
                }
            }
        }
    }

    @Volatile private var service: BeemService? = null

    fun require(): BeemService = service ?: synchronized(this) {
        service ?: run {
            val context = requireAppContext()
            val dir = appDirectory()
            val kv = FileKeyValueStore(File(dir, "settings.properties"))
            UiSettings.bind(AppPreferences(kv))
            val downloads = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "Beemio")
            val vault = AppVault(dir, platformCrypto(), platformDeviceKeyStores(dir), KdfParams.Interactive)
            BeemService(dir, downloads, platformName, defaultDeviceLabel(), kv, vault, platformBiometricGate(dir), torFactory = ::platformTorTransport).also {
                service = it
                watch(context, it)
            }
        }
    }
}

class MainActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        currentActivity = this
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val service = BeemSession.require()
        handleShare(intent)
        setContent { BeemioApp(service) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(intent: Intent?) {
        intent ?: return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            )
            Intent.ACTION_SEND_MULTIPLE -> (
                if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            ).orEmpty()
            else -> emptyList()
        }
        val text = if (intent.action == Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT) else null
        intent.action = null
        if (uris.isEmpty() && text == null) return
        val service = BeemSession.require()
        lifecycleScope.launch {
            val files = withContext(Dispatchers.IO) { uris.mapNotNull { runCatching { describe(it) }.getOrNull() } }
            if (files.isNotEmpty()) service.addSharedFiles(files)
            if (files.isEmpty() && text != null) service.shareText(text)
        }
    }

    override fun onStart() {
        super.onStart()
        visible = true
        BeemSession.require().onForeground()
    }

    override fun onStop() {
        super.onStop()
        visible = false
        BeemSession.require().onBackground()
    }

    override fun onDestroy() {
        if (currentActivity === this) currentActivity = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        internal var currentActivity: FragmentActivity? = null

        @Volatile
        var visible: Boolean = false
    }
}
