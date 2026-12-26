package dev.stade.beemio.service

import dev.stade.beemio.core.PairKind
import dev.stade.beemio.interop.LoopbackNode
import dev.stade.beemio.interop.SlowFile
import dev.stade.beemio.interop.introduce
import dev.stade.beemio.ui.TransferStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test

class PeerSecretsTest {

    private val root: File = Files.createTempDirectory("beem-secrets").toFile()
    private val registry = File(root, "registry").apply { mkdirs() }
    private val nodes = listOf("First", "Second", "Third").map { LoopbackNode(it, root, registry) }

    @AfterTest
    fun cleanup() {
        runBlocking { nodes.forEach { it.service.close() } }
        root.deleteRecursively()
    }

    private suspend fun LoopbackNode.syncUntil(what: String, condition: () -> Boolean) {
        repeat(20) {
            service.syncNow()
            if (runCatching { until(what, 2_000, condition) }.isSuccess) return
        }
        until(what, 1, condition)
    }

    private suspend fun interrupt(sender: LoopbackNode, receiver: LoopbackNode) {
        sender.send(receiver.name, SlowFile("film.bin", chunks = 120, pauseMs = 10))
        receiver.accept()
        receiver.transferOnceIt("is receiving") { it.status == TransferStatus.Transferring && it.bytesDone > 0 }
        receiver.transport.goOffline()
        sender.transport.cutConnections()
        sender.transferOnceIt("waits") { it.status == TransferStatus.Resuming }
    }

    @Test
    fun aTransferResumesAfterTheSenderLockedAndUnlocked() = runBlocking<Unit>(Dispatchers.Default) {
        val (sender, receiver) = nodes
        sender.setUp()
        receiver.setUp()
        introduce(sender, receiver)
        interrupt(sender, receiver)
        sender.service.lockNow()
        sender.unlock()
        receiver.transport.goOnline()
        sender.transferOnceIt("finishes") { it.status == TransferStatus.Done }
    }

    @Test
    fun aTransferToARingDeviceResumesAfterTheRingWasRefreshed() = runBlocking<Unit>(Dispatchers.Default) {
        val (first, second, third) = nodes
        nodes.forEach { it.setUp() }
        introduce(first, second, PairKind.OwnDevice)
        introduce(second, third, PairKind.OwnDevice)
        listOf(first, third).forEach { n ->
            n.syncUntil("${n.name} knows the whole ring") { n.state.peers.size == 2 }
        }
        interrupt(first, third)
        second.service.renameDevice("Renamed")
        first.syncUntil("the new name") { first.state.peers.any { it.label == "Renamed" } }
        third.transport.goOnline()
        first.transferOnceIt("finishes") { it.status == TransferStatus.Done }
    }
}
