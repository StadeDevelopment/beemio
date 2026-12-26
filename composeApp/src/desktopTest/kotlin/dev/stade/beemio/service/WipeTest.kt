package dev.stade.beemio.service

import dev.stade.beemio.interop.LoopbackNode
import dev.stade.beemio.interop.SlowFile
import dev.stade.beemio.interop.introduce
import dev.stade.beemio.ui.TransferStatus
import dev.stade.beemio.ui.VaultPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class WipeTest {

    private val root: File = Files.createTempDirectory("beem-wipe").toFile()
    private val registry = File(root, "registry").apply { mkdirs() }
    private val sender = LoopbackNode("Sender", root, registry)
    private val receiver = LoopbackNode("Receiver", root, registry)

    @AfterTest
    fun cleanup() {
        runBlocking { listOf(sender, receiver).forEach { it.service.close() } }
        root.deleteRecursively()
    }

    private suspend fun runningTransfer(files: Int = 1) {
        sender.setUp()
        receiver.setUp()
        introduce(sender, receiver)
        sender.service.addFiles(List(files) { SlowFile("film-$it.bin", chunks = if (files == 1) 200 else 2, pauseMs = 5) })
        sender.service.send(sender.state.peers.first().key)
        receiver.accept()
        receiver.transferOnceIt("is receiving") { it.status == TransferStatus.Transferring && it.bytesDone > 0 }
    }

    @Test
    fun cancellingAReceiptRemovesTheStagedPart() = runBlocking<Unit>(Dispatchers.Default) {
        runningTransfer()
        receiver.service.cancelTransfer(receiver.state.transfers.first().id)
        sender.transferOnceIt("is cancelled") { it.status == TransferStatus.Cancelled }
        receiver.until("the staged part is gone", 5_000) { receiver.staged().isEmpty() }
    }
}
