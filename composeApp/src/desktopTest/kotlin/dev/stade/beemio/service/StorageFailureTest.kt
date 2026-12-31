package dev.stade.beemio.service

import dev.stade.beemio.crypto
import dev.stade.beemio.crypto.KdfParams
import dev.stade.beemio.interop.LoopbackNode
import dev.stade.beemio.interop.LoopbackTransport
import dev.stade.beemio.interop.MemorySettings
import dev.stade.beemio.interop.allowWritesIn
import dev.stade.beemio.interop.introduce
import dev.stade.beemio.interop.refuseWritesIn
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
        allowWritesIn(dir)
        runBlocking { opened.forEach { it.close() } }
        root.deleteRecursively()
    }

    private suspend fun BeemService.reach(what: String, condition: () -> Boolean) =
        assertNotNull(withTimeoutOrNull(5_000) { while (!condition()) delay(10); true }, what)

    @Test
    fun aFullDiskNeitherHangsNorCondemnsTheVault() = runBlocking<Unit>(Dispatchers.Default) {
        val s = service(MemoryDeviceStore())
        s.completeOnboarding("Node", LoopbackNode.SYNTHETIC_PIN)
        s.reach("set up") { s.state.value.vault == VaultPhase.Unlocked }
        s.lockNow()
        refuseWritesIn(dir)
        for (pin in listOf(LoopbackNode.SYNTHETIC_PIN, "314159")) {
            s.unlock(pin)
            s.reach("an answer") { !s.state.value.unlocking }
            assertEquals(UnlockError.Storage, s.state.value.unlockError)
            assertEquals(VaultPhase.Locked, s.state.value.vault)
        }
        allowWritesIn(dir)
        s.unlock(LoopbackNode.SYNTHETIC_PIN)
        s.reach("unlocked") { s.state.value.vault == VaultPhase.Unlocked }
    }

    @Test
    fun aFullDiskWhileChangingAPinIsReportedAndKeepsTheOldPin() = runBlocking<Unit>(Dispatchers.Default) {
        val s = service(MemoryDeviceStore())
        s.completeOnboarding("Node", LoopbackNode.SYNTHETIC_PIN)
        s.reach("set up") { s.state.value.vault == VaultPhase.Unlocked }
        refuseWritesIn(dir)
        val answers = java.util.concurrent.CopyOnWriteArrayList<PinProblem?>()
        s.changePin(LoopbackNode.SYNTHETIC_PIN, "314159") { answers += it }
        s.setDuressPin(LoopbackNode.SYNTHETIC_PIN, "314159") { answers += it }
        s.reach("both answers") { answers.size == 2 }
        assertEquals(listOf<PinProblem?>(PinProblem.Storage, PinProblem.Storage), answers.toList())
        allowWritesIn(dir)
        s.lockNow()
        s.unlock(LoopbackNode.SYNTHETIC_PIN)
        s.reach("unlocked") { s.state.value.vault == VaultPhase.Unlocked }
        assertFalse(s.state.value.security.hasDuressPin)
    }

    @Test
    fun aFailedSetUpCanBeTriedAgain() = runBlocking<Unit>(Dispatchers.Default) {
        val s = service(FailingDeviceStore())
        s.completeOnboarding("Node", LoopbackNode.SYNTHETIC_PIN)
        s.reach("an answer") { !s.state.value.generating }
        assertEquals(VaultPhase.NotSetUp, s.state.value.vault)
        assertEquals(UnlockError.Storage, s.state.value.unlockError)
        assertFalse(File(dir, "vault.meta").exists())
    }

    @Test
    fun changesMadeOnAFullDiskAreReportedAndSavedLater() = runBlocking<Unit>(Dispatchers.Default) {
        val a = LoopbackNode("Sender", root, registry)
        val b = LoopbackNode("Receiver", root, registry)
        try {
            a.setUp()
            b.setUp()
            introduce(a, b)
            refuseWritesIn(a.dir)
            a.service.renameDevice("Renamed")
            a.service.removePeer(a.state.peers.first().key)
            a.service.reach("both changes") { a.state.peers.isEmpty() && a.state.deviceLabel == "Renamed" }
            a.service.reach("a warning") { a.state.hasUnsavedChanges }
            allowWritesIn(a.dir)
            a.service.reach("a later save") { !a.state.hasUnsavedChanges }
            a.service.lockNow()
            a.unlock()
            assertEquals("Renamed", a.state.deviceLabel)
            assertTrue(a.state.peers.isEmpty())
        } finally {
            allowWritesIn(a.dir)
            a.service.close()
            b.service.close()
        }
    }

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
            val received = b.state.transfers.first()
            assertEquals("synthetic".length.toLong(), received.totalBytes)
            assertEquals("synthetic".length.toLong(), received.bytesDone)
        } finally {
            a.service.close()
            b.service.close()
        }
    }
}
