package dev.stade.beemio.update

import dev.stade.beemio.crypto
import dev.stade.beemio.crypto.KdfParams
import dev.stade.beemio.interop.LoopbackTransport
import dev.stade.beemio.interop.MemorySettings
import dev.stade.beemio.security.AppVault
import dev.stade.beemio.security.MemoryDeviceStore
import dev.stade.beemio.security.NoBiometrics
import dev.stade.beemio.service.BeemService
import dev.stade.beemio.ui.UpdatePhase
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StoreManagedUpdateTest {

    private class Installer(override val updatesItself: Boolean) : PlatformInstaller {
        override val assetSuffix: String = ".apk"
        override fun install(file: File): Boolean = error("nothing may be installed")
    }

    private val root: File = Files.createTempDirectory("beem-store").toFile()
    private val opened = mutableListOf<BeemService>()

    private fun service(updatesItself: Boolean): BeemService {
        val dir = File(root, "node-$updatesItself").apply { mkdirs() }
        val settings = MemorySettings().apply { write("update.autoCheck", "1") }
        return BeemService(
            dir, File(root, "downloads"), "android", "Node", settings,
            AppVault(dir, crypto, listOf(MemoryDeviceStore()), KdfParams(1024, 1, 1)), NoBiometrics,
            installer = Installer(updatesItself)
        ) { _, _ -> LoopbackTransport(File(root, "registry").apply { mkdirs() }) }.also { opened += it }
    }

    private suspend fun BeemService.leavesIdle() =
        withTimeoutOrNull(2_000) { while (state.value.update.phase == UpdatePhase.Idle) delay(10); true }

    @AfterTest
    fun cleanup() {
        runBlocking { opened.forEach { it.close() } }
        root.deleteRecursively()
    }

    @Test
    fun aStoreBuildNeverChecksForUpdatesItself() = runBlocking<Unit> {
        val service = service(updatesItself = false)
        assertFalse(service.state.value.update.offered)
        assertFalse(service.state.value.update.autoCheck)
        service.setAutoUpdateCheck(true)
        assertFalse(service.state.value.update.autoCheck)
        service.checkForUpdate()
        assertNull(service.leavesIdle())
        assertEquals(UpdatePhase.Idle, service.state.value.update.phase)
    }

    @Test
    fun aDirectBuildStillChecksForUpdates() = runBlocking<Unit> {
        val service = service(updatesItself = true)
        assertTrue(service.state.value.update.offered)
        assertTrue(service.state.value.update.autoCheck)
        service.checkForUpdate()
        assertNotNull(service.leavesIdle())
    }
}
