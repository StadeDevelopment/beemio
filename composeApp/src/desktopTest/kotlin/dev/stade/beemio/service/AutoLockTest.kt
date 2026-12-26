package dev.stade.beemio.service

import dev.stade.beemio.crypto
import dev.stade.beemio.crypto.KdfParams
import dev.stade.beemio.interop.LoopbackNode
import dev.stade.beemio.interop.LoopbackTransport
import dev.stade.beemio.interop.MemorySettings
import dev.stade.beemio.interop.introduce
import dev.stade.beemio.security.AppVault
import dev.stade.beemio.security.MemoryDeviceStore
import dev.stade.beemio.security.NoBiometrics
import dev.stade.beemio.ui.AutoLockOptions
import dev.stade.beemio.ui.TransferStatus
import dev.stade.beemio.ui.VaultPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class AutoLockTest {

    private val root: File = Files.createTempDirectory("beem-autolock").toFile()
    private val registry = File(root, "registry").apply { mkdirs() }
    @Volatile private var now = 1_000_000_000L
    private val dir = File(root, "clocked").apply { mkdirs() }
    private val service = BeemService(
        dir, File(dir, "downloads"), "macos", "Clocked", MemorySettings(),
        AppVault(dir, crypto, listOf(MemoryDeviceStore()), KdfParams(1024, 1, 1)), NoBiometrics,
        { now }
    ) { _, _ -> LoopbackTransport(registry) }
    private val phase get() = service.state.value.vault

    @AfterTest
    fun cleanup() {
        runBlocking { service.close() }
        root.deleteRecursively()
    }

    private suspend fun reaches(expected: VaultPhase, timeoutMs: Long = 10_000) =
        assertNotNull(withTimeoutOrNull(timeoutMs) { while (phase != expected) delay(10); true }, "vault is $phase, expected $expected")

    private suspend fun unlockedService(autoLockSeconds: Int) {
        service.completeOnboarding("Clocked", LoopbackNode.SYNTHETIC_PIN)
        reaches(VaultPhase.Unlocked)
        service.setAutoLock(autoLockSeconds)
    }

    @Test
    fun returningAfterTheDeadlineLocksEvenWhenTheTimerSlept() = runBlocking<Unit>(Dispatchers.Default) {
        unlockedService(300)
        service.onBackground()
        now += 8 * 3600_000L
        service.onForeground()
        assertEquals(VaultPhase.Locked, phase)
    }

    @Test
    fun returningBeforeTheDeadlineKeepsTheSession() = runBlocking<Unit>(Dispatchers.Default) {
        unlockedService(300)
        service.onBackground()
        now += 299_000L
        service.onForeground()
        assertEquals(VaultPhase.Unlocked, phase)
    }

    @Test
    fun aSecondBackgroundSignalDoesNotPostponeTheDeadline() = runBlocking<Unit>(Dispatchers.Default) {
        unlockedService(300)
        service.onBackground()
        now += 200_000L
        service.onBackground()
        now += 101_000L
        service.onForeground()
        assertEquals(VaultPhase.Locked, phase)
    }

    @Test
    fun aClockMovedBackDoesNotKeepTheSessionOpen() = runBlocking<Unit>(Dispatchers.Default) {
        unlockedService(300)
        service.onBackground()
        now -= 24 * 3600_000L
        service.onForeground()
        assertEquals(VaultPhase.Locked, phase)
    }

    @Test
    fun anUnlockThatFinishesInTheBackgroundStillLocks() = runBlocking<Unit>(Dispatchers.Default) {
        unlockedService(AutoLockOptions.IMMEDIATE)
        service.lockNow()
        service.unlock(LoopbackNode.SYNTHETIC_PIN)
        service.onBackground()
        withTimeoutOrNull(5_000) { while (service.state.value.unlocking) delay(5) }
        reaches(VaultPhase.Locked, 5_000)
        delay(300)
        assertEquals(VaultPhase.Locked, phase)
    }

    @Test
    fun finishedTransfersNeverHoldTheLockBack() = runBlocking<Unit>(Dispatchers.Default) {
        val a = LoopbackNode("Sender", root, registry)
        val b = LoopbackNode("Receiver", root, registry)
        try {
            a.setUp()
            b.setUp()
            introduce(a, b)
            a.service.clearPairingStatus()
            a.service.setAutoLock(AutoLockOptions.IMMEDIATE)
            a.transport.goOffline()
            val key = a.state.peers.first().key
            repeat(3_000) {
                a.service.shareText("synthetic $it")
                a.service.sendText(key)
            }
            a.until("every text failed") { a.state.transfers.size == 3_000 && a.state.transfers.all { it.status == TransferStatus.Failed } }
            delay(300)
            a.service.onBackground()
            a.until("locked", 5_000) { a.state.vault == VaultPhase.Locked }
        } finally {
            a.service.close()
            b.service.close()
        }
    }
}
