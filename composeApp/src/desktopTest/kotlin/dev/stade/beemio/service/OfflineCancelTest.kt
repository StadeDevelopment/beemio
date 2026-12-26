package dev.stade.beemio.service

import dev.stade.beemio.interop.LoopbackNode
import dev.stade.beemio.interop.SlowFile
import dev.stade.beemio.interop.introduce
import dev.stade.beemio.ui.TransferStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OfflineCancelTest {

    private val root: File = Files.createTempDirectory("beem-offline").toFile()
    private val registry = File(root, "registry").apply { mkdirs() }
    private val sender = LoopbackNode("Sender", root, registry)
    private val receiver = LoopbackNode("Receiver", root, registry)

    @AfterTest
    fun cleanup() {
        runBlocking { listOf(sender, receiver).forEach { it.service.close() } }
        root.deleteRecursively()
    }

    private suspend fun interruptedTransfer() {
        sender.setUp()
        receiver.setUp()
        introduce(sender, receiver)
        sender.send("Receiver", SlowFile("film.bin", chunks = 120, pauseMs = 10))
        receiver.accept()
        receiver.transferOnceIt("is receiving") { it.status == TransferStatus.Transferring && it.bytesDone > 0 }
        receiver.transport.goOffline()
        sender.transport.cutConnections()
        sender.transferOnceIt("waits") { it.status == TransferStatus.Resuming }
        receiver.transferOnceIt("waits") { it.status == TransferStatus.Resuming }
        assertEquals(1, receiver.staged().size)
    }

    @Test
    fun aSenderWhoCancelsOfflineTellsTheReceiverOnTheNextContact() = runBlocking<Unit>(Dispatchers.Default) {
        interruptedTransfer()
        sender.service.cancelTransfer(sender.state.transfers.first().id)
        sender.transferOnceIt("is cancelled") { it.status == TransferStatus.Cancelled }
        receiver.transport.goOnline()
        receiver.transferOnceIt("is cancelled") { it.status == TransferStatus.Cancelled }
        receiver.until("the staged part is gone") { receiver.staged().isEmpty() }
        assertNull(receiver.state.incomingOffer)
        assertEquals(1, receiver.state.transfers.size)
        assertEquals(TransferStatus.Cancelled, sender.state.transfers.first().status)
    }

    @Test
    fun aSenderWhoCancelsOfflineStillTellsTheReceiverAfterLockingAndUnlocking() = runBlocking<Unit>(Dispatchers.Default) {
        interruptedTransfer()
        sender.service.cancelTransfer(sender.state.transfers.first().id)
        sender.transferOnceIt("is cancelled") { it.status == TransferStatus.Cancelled }
        sender.service.lockNow()
        receiver.transport.goOnline()
        sender.unlock()
        receiver.transferOnceIt("is cancelled") { it.status == TransferStatus.Cancelled }
    }

    @Test
    fun aReceiverWhoCancelsOfflineTellsTheSenderOnTheNextContact() = runBlocking<Unit>(Dispatchers.Default) {
        interruptedTransfer()
        receiver.service.cancelTransfer(receiver.state.transfers.first().id)
        receiver.transferOnceIt("is cancelled") { it.status == TransferStatus.Cancelled }
        receiver.until("the staged part is gone") { receiver.staged().isEmpty() }
        receiver.transport.goOnline()
        sender.transferOnceIt("is cancelled") { it.status == TransferStatus.Cancelled }
        delay(500)
        assertNull(receiver.state.incomingOffer)
        assertEquals(1, receiver.state.transfers.size)
        assertEquals(TransferStatus.Cancelled, receiver.state.transfers.first().status)
    }

    @Test
    fun aTransferThatIsNotCancelledStillResumes() = runBlocking<Unit>(Dispatchers.Default) {
        interruptedTransfer()
        receiver.transport.goOnline()
        sender.transferOnceIt("finishes") { it.status == TransferStatus.Done }
        receiver.transferOnceIt("finishes") { it.status == TransferStatus.Done }
        assertEquals(1, receiver.state.transfers.size)
    }
}
