package dev.stade.beemio

import java.io.File
import java.net.InetAddress

actual fun appDirectory(): File {
    val os = System.getProperty("os.name").lowercase()
    val home = File(System.getProperty("user.home"))
    val dir = when {
        !System.getenv("BEEMIO_DIR").isNullOrBlank() -> File(System.getenv("BEEMIO_DIR"))
        os.contains("mac") -> File(home, "Library/Application Support/Beemio")
        os.contains("win") -> File(System.getenv("APPDATA") ?: home.path, "Beemio")
        else -> File(System.getenv("XDG_DATA_HOME") ?: File(home, ".local/share").path, "beemio")
    }
    if (!dir.exists()) dir.mkdirs()
    dir.setReadable(false, false); dir.setReadable(true, true)
    dir.setWritable(false, false); dir.setWritable(true, true)
    dir.setExecutable(false, false); dir.setExecutable(true, true)
    return dir
}

actual val platformName: String = System.getProperty("os.name").lowercase().let {
    when {
        it.contains("mac") -> "macos"
        it.contains("win") -> "windows"
        else -> "linux"
    }
}

actual fun defaultDeviceLabel(): String =
    runCatching { InetAddress.getLocalHost().hostName.substringBefore('.') }.getOrNull()
        ?.takeIf { it.isNotBlank() } ?: "Computer"
