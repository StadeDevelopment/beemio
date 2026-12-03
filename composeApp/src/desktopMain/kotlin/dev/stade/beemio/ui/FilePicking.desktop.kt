package dev.stade.beemio.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import java.awt.datatransfer.DataFlavor
import dev.stade.beemio.service.LocalOutgoingFile
import dev.stade.beemio.transfer.OutgoingFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

actual suspend fun pickFiles(): List<OutgoingFile> = withContext(Dispatchers.IO) {
    val dialog = FileDialog(null as Frame?, "Beemio", FileDialog.LOAD).apply {
        isMultipleMode = true
        isVisible = true
    }
    dialog.files.orEmpty().filter { it.isFile && it.canRead() }.map { LocalOutgoingFile(it) }
}

actual val supportsFileDrop: Boolean = true

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
actual fun Modifier.fileDrop(onFiles: (List<OutgoingFile>) -> Unit): Modifier = dragAndDropTarget(
    shouldStartDragAndDrop = { true },
    target = object : DragAndDropTarget {
        override fun onDrop(event: DragAndDropEvent): Boolean {
            val transferable = event.awtTransferable
            if (!transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return false
            val files = (runCatching { transferable.getTransferData(DataFlavor.javaFileListFlavor) }.getOrNull() as? List<*>)
                .orEmpty()
                .filterIsInstance<File>()
                .filter { it.isFile && it.canRead() }
            if (files.isEmpty()) return false
            onFiles(files.map { LocalOutgoingFile(it) })
            return true
        }
    }
)
