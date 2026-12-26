package dev.stade.beemio.service

import dev.stade.beemio.crypto
import dev.stade.beemio.crypto.KdfParams
import dev.stade.beemio.interop.LoopbackNode
import dev.stade.beemio.interop.LoopbackTransport
import dev.stade.beemio.interop.MemorySettings
import dev.stade.beemio.interop.introduce
import dev.stade.beemio.security.AppVault
import dev.stade.beemio.security.DeviceKeyStore
import dev.stade.beemio.security.FailingDeviceStore
import dev.stade.beemio.security.MemoryDeviceStore
import dev.stade.beemio.security.NoBiometrics
import dev.stade.beemio.security.PinProblem
import dev.stade.beemio.ui.UnlockError
import dev.stade.beemio.ui.VaultPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StorageFailureTest {

    private val root: File = Files.createTempDirectory("beem-storage").toFile()
    private val registry = File(root, "registry").apply { mkdirs() }
    private val dir = File(root, "node").apply { mkdirs() }
    private val opened = mutableListOf<BeemService>()

    private fun service(store: DeviceKeyStore) = BeemService(
        dir, File(root, "downloads"), "macos", "Node", MemorySettings(),
        AppVault(dir, crypto, listOf(store), KdfParams(1024, 1, 1)), NoBiometrics
    ) { _, _ -> LoopbackTransport(registry) }.also { opened += it }

    @AfterTest
    fun cleanup() {
        dir.setWritable(true)
        runBlocking { opened.forEach { it.close() } }
        root.deleteRecursively()
    }

    private suspend fun BeemService.reach(what: String, condition: () -> Boolean) =
        assertNotNull(withTimeoutOrNull(5_000) { while (!condition()) delay(10); true }, what)

    @Test
    fun lockingWhileSavingNeverDamagesThePairings() = runBlocking<Unit>(Dispatchers.Default) {
        val a = LoopbackNode("Sender", root, registry)
        val b = LoopbackNode("Receiver", root, registry)
        try {
            a.setUp()
            b.setUp()
            introduce(a, b)
            repeat(150) { round ->
                val writer = launch { repeat(6) { a.service.renameDevice("Sender $round $it") } }
                delay(Random.nextLong(0, 12))
                a.service.lockNow()
                writer.join()
                assertEquals(VaultPhase.Locked, a.state.vault, "round $round")
                a.unlock()
                assertEquals(listOf("Receiver"), a.state.peers.map { it.label }, "round $round")
            }
            a.service.shareText("synthetic")
            a.service.sendText(a.state.peers.first().key)
            b.until("the text arrived") { b.state.incomingTexts.isNotEmpty() }
        } finally {
            a.service.close()
            b.service.close()
        }
    }
}
