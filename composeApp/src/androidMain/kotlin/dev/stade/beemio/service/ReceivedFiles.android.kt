package dev.stade.beemio.service

import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import dev.stade.beemio.diag
import dev.stade.beemio.requireAppContext
import java.io.File

private const val ALBUM = "Beemio"

private fun mimeOf(name: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

private fun publishToMediaStore(file: File): String {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return file.path
    val resolver = requireAppContext().contentResolver
    val mime = mimeOf(file.name)
    val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
    val (collection: Uri, folder: String) = when {
        mime.startsWith("image/") -> MediaStore.Images.Media.getContentUri(volume) to Environment.DIRECTORY_PICTURES
        mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(volume) to Environment.DIRECTORY_PICTURES
        mime.startsWith("audio/") -> MediaStore.Audio.Media.getContentUri(volume) to Environment.DIRECTORY_MUSIC
        else -> MediaStore.Downloads.getContentUri(volume) to Environment.DIRECTORY_DOWNLOADS
    }
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/$ALBUM")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = resolver.insert(collection, values) ?: return file.path
    return try {
        resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: error("no output stream")
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        file.delete()
        "$folder/$ALBUM/${file.name}"
    } catch (e: Throwable) {
        diag("receive: could not publish to shared storage: ${e.message}")
        runCatching { resolver.delete(uri, null, null) }
        file.path
    }
}

actual fun platformReceivedFiles(defaultRoot: File): ReceivedFiles =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ReceivedFiles(
            File(requireAppContext().filesDir, "received"),
            "Pictures/Beemio · Download/Beemio",
            ::publishToMediaStore
        )
    } else {
        ReceivedFiles(defaultRoot, defaultRoot.path) { it.path }
    }
