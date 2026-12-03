package dev.stade.beemio.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import dev.stade.beemio.MainActivity
import dev.stade.beemio.requireAppContext
import dev.stade.beemio.service.StreamFileHandle
import dev.stade.beemio.transfer.FileStream
import dev.stade.beemio.transfer.OutgoingFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

private class UriOutgoingFile(private val uri: Uri, override val path: String, override val size: Long) : OutgoingFile {
    override suspend fun open(): FileStream = withContext(Dispatchers.IO) {
        val input = requireAppContext().contentResolver.openInputStream(uri) ?: error("cannot open $path")
        StreamFileHandle(input)
    }
}

actual suspend fun pickFiles(): List<OutgoingFile> {
    val activity = MainActivity.currentActivity ?: return emptyList()
    val uris: List<Uri> = suspendCancellableCoroutine { continuation ->
        val launcher = activity.activityResultRegistry.register(
            "beemio-pick-${System.nanoTime()}",
            ActivityResultContracts.OpenMultipleDocuments()
        ) { result -> if (continuation.isActive) continuation.resume(result) }
        continuation.invokeOnCancellation { launcher.unregister() }
        launcher.launch(arrayOf("*/*"))
    }
    return withContext(Dispatchers.IO) { uris.mapNotNull { describe(it) } }
}

internal fun describe(uri: Uri): OutgoingFile? {
    val resolver = requireAppContext().contentResolver
    return resolver.query(uri, null, null, null, null)?.use { c ->
        if (!c.moveToFirst()) return null
        val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
        val name = if (nameIdx >= 0) c.getString(nameIdx) else null
        val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else -1L
        if (size < 0) null else UriOutgoingFile(uri, name ?: uri.lastPathSegment ?: "file", size)
    }
}

actual val supportsFileDrop: Boolean = false

actual fun androidx.compose.ui.Modifier.fileDrop(onFiles: (List<OutgoingFile>) -> Unit): androidx.compose.ui.Modifier = this
