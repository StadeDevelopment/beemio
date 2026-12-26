package dev.stade.beemio.update

import java.io.File

actual fun platformInstaller(): PlatformInstaller = DesktopInstaller

private object DesktopInstaller : PlatformInstaller {

    private val os = System.getProperty("os.name").orEmpty().lowercase()

    private val rpmBased: Boolean by lazy {
        val release = runCatching { File("/etc/os-release").readText().lowercase() }.getOrDefault("")
        listOf("fedora", "rhel", "centos", "suse", "rocky", "alma").any { release.contains(it) }
    }

    override val assetSuffix: String? = when {
        os.contains("mac") -> ".dmg"
        os.contains("win") -> ".exe"
        os.contains("nux") -> if (rpmBased) ".rpm" else ".deb"
        else -> null
    }

    override val intelMac: Boolean = isIntelMac(os, System.getProperty("os.arch").orEmpty())

    override fun install(file: File): Boolean = runCatching {
        val command = when {
            os.contains("mac") -> listOf("open", file.absolutePath)
            os.contains("win") -> listOf(file.absolutePath)
            else -> listOf("xdg-open", file.absolutePath)
        }
        ProcessBuilder(command).inheritIO().start()
        true
    }.getOrDefault(false)
}
