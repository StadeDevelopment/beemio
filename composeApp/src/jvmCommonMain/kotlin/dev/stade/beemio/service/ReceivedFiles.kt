package dev.stade.beemio.service

import java.io.File

class ReceivedFiles(val root: File, val displayLocation: String, val publish: (File) -> String)

expect fun platformReceivedFiles(defaultRoot: File): ReceivedFiles
