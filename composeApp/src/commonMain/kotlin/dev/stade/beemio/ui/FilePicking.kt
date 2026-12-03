package dev.stade.beemio.ui

import dev.stade.beemio.transfer.OutgoingFile

expect suspend fun pickFiles(): List<OutgoingFile>

expect val supportsFileDrop: Boolean

expect fun androidx.compose.ui.Modifier.fileDrop(onFiles: (List<OutgoingFile>) -> Unit): androidx.compose.ui.Modifier
