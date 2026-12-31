package dev.stade.beemio.update

import android.content.Intent
import androidx.core.content.FileProvider
import dev.stade.beemio.BuildConfig
import dev.stade.beemio.requireAppContext
import java.io.File

actual fun platformInstaller(): PlatformInstaller = AndroidInstaller

private object AndroidInstaller : PlatformInstaller {

    override val assetSuffix: String = ".apk"
    override val updatesItself: Boolean = !BuildConfig.PLAY_STORE

    override fun install(file: File): Boolean = updatesItself && runCatching {
        val context = requireAppContext()
        val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
