package dev.stade.beemio

import android.os.Build
import java.io.File

actual fun appDirectory(): File = File(requireAppContext().filesDir, "beemio").apply { mkdirs() }

actual val platformName: String = "android"

actual fun defaultDeviceLabel(): String =
    listOf(Build.MANUFACTURER.replaceFirstChar { it.uppercase() }, Build.MODEL)
        .distinct().joinToString(" ").ifBlank { "Android" }
