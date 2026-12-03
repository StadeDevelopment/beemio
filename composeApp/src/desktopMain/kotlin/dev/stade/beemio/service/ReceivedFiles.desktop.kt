package dev.stade.beemio.service

import java.io.File

actual fun platformReceivedFiles(defaultRoot: File): ReceivedFiles = ReceivedFiles(defaultRoot, defaultRoot.path) { it.path }
