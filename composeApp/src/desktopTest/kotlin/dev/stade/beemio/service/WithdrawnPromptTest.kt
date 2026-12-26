package dev.stade.beemio.service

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

class WithdrawnPromptTest {

    private val root: File = Files.createTempDirectory("beem-prompt").toFile()
    private val registry = File(root, "registry").apply { mkdirs() }
    private val sender = LoopbackNode("Sender", root, registry)
    private val receiver = LoopbackNode("Receiver", root, registry)

    @AfterTest
    fun cleanup() {
        runBlocking { listOf(sender, receiver).forEach { it.service.close() } }
        root.deleteRecursively()
    }

    private suspend fun askedReceiver() {
        sender.setUp()
        receiver.setUp()
        introduce(sender, receiver)
        sender.send("Receiver", SlowFile("film.bin", chunks = 2, pauseMs = 1))
        receiver.until("is asked") { receiver.state.incomingOffer != null }
    }

    @Test
    fun aCancelledOfferLeavesTheScreen() = runBlocking<Unit>(Dispatchers.Default) {
        askedReceiver()
        sender.service.cancelTransfer(sender.state.transfers.first().id)
        receiver.until("the question is gone", 10_000) { receiver.state.incomingOffer == null }
        receiver.transferOnceIt("is cancelled") { it.status == TransferStatus.Cancelled }
    }

    @Test
    fun anOfferFromASenderWhoLeftLeavesTheScreen() = runBlocking<Unit>(Dispatchers.Default) {
        askedReceiver()
        sender.transport.goOffline()
        receiver.until("the question is gone", 10_000) { receiver.state.incomingOffer == null }
        receiver.transferOnceIt("failed") { it.status == TransferStatus.Failed }
    }
}
