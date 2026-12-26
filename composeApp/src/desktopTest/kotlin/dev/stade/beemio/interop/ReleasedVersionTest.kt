package dev.stade.beemio.interop

import dev.stade.beemio.ui.TransferStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import java.io.BufferedReader
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private class ReleasedNode(classpath: String, root: File, registry: File) {
    private val process = ProcessBuilder(
        File(System.getProperty("java.home"), "bin/java").path, "-cp", classpath,
        "dev.stade.beemio.interop.LoopbackNodeKt", root.path, registry.path
    ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    private val output: BufferedReader = process.inputStream.bufferedReader()
    private val input = process.outputStream.bufferedWriter()
    private val replies = setOf("ready", "ok", "true", "false") + TransferStatus.entries.map { it.name } + "None"

    init { check(answer() == "ready") }

    private fun answer(): String {
        while (true) {
            val line = output.readLine() ?: error("the released build stopped")
            if (line in replies || line.startsWith("timeout") || line.toIntOrNull() != null) return line
        }
    }

    fun ask(command: String): String {
        input.write(command + "\n")
        input.flush()
        return answer()
    }

    fun stop() {
        process.destroyForcibly().waitFor()
    }
}

class ReleasedVersionTest {

    private val classpath = System.getenv("BEEMIO_RELEASED_CLASSPATH")?.let { File(it).readText() }
    private val root: File = Files.createTempDirectory("beem-released").toFile()
    private val registry = File(root, "registry").apply { mkdirs() }
    private lateinit var current: LoopbackNode
    private lateinit var released: ReleasedNode

    @BeforeTest
    fun startBoth() = runBlocking {
        assumeTrue("BEEMIO_RELEASED_CLASSPATH is not set", classpath != null)
        current = LoopbackNode("Current", root, registry)
        released = ReleasedNode(classpath!!, root, registry)
        current.setUp()
        current.service.createInvite(dev.stade.beemio.core.PairKind.Contact)
        current.until("invite") { current.state.invite != null }
        val paired = async(Dispatchers.IO) { released.ask("pair ${current.state.invite!!.code}") }
        current.until("the code") { current.state.pairingPrompt != null }
        current.service.answerPairing(true)
        assertEquals("ok", paired.await())
        current.until("the peer") { current.state.peers.isNotEmpty() }
    }

    @AfterTest
    fun cleanup() {
        if (::released.isInitialized) released.stop()
        if (::current.isInitialized) runBlocking { current.service.close() }
        root.deleteRecursively()
    }

    private suspend fun sendingToTheReleasedBuild() {
        current.send("Released", SlowFile("film.bin", chunks = 120, pauseMs = 10))
        assertEquals("ok", released.ask("accept"))
        assertEquals("ok", released.ask("wait Transferring 20000"))
        current.transferOnceIt("is sending") { it.bytesDone > 0 }
    }

    private suspend fun receivingFromTheReleasedBuild() {
        assertEquals("ok", released.ask("send 120 10"))
        current.accept()
        current.transferOnceIt("is receiving") { it.status == TransferStatus.Transferring && it.bytesDone > 0 }
    }

    @Test
    fun aReleasedReceiverHearsACancelMadeOffline() = runBlocking<Unit>(Dispatchers.Default) {
        sendingToTheReleasedBuild()
        current.transport.goOffline()
        assertEquals("ok", released.ask("wait Resuming 20000"))
        current.transferOnceIt("waits") { it.status == TransferStatus.Resuming }
        assertEquals("1", released.ask("staged"))
        current.service.cancelTransfer(current.state.transfers.first().id)
        current.transferOnceIt("is cancelled") { it.status == TransferStatus.Cancelled }
        current.transport.goOnline()
        assertEquals("ok", released.ask("wait Cancelled 60000"))
        assertEquals("false", released.ask("asked"))
        assertEquals("0", released.ask("staged"))
        assertEquals("1", released.ask("count"))
    }

    @Test
    fun aReleasedSenderHearsACancelMadeOffline() = runBlocking<Unit>(Dispatchers.Default) {
        receivingFromTheReleasedBuild()
        current.transport.goOffline()
        current.transferOnceIt("waits") { it.status == TransferStatus.Resuming }
        current.service.cancelTransfer(current.state.transfers.first().id)
        current.transferOnceIt("is cancelled") { it.status == TransferStatus.Cancelled }
        current.transport.goOnline()
        assertEquals("ok", released.ask("wait Cancelled 60000"))
        assertNull(current.state.incomingOffer)
        assertEquals(1, current.state.transfers.size)
    }

    @Test
    fun aReleasedReceiverHearsACancelMadeOnline() = runBlocking<Unit>(Dispatchers.Default) {
        sendingToTheReleasedBuild()
        current.service.cancelTransfer(current.state.transfers.first().id)
        assertEquals("ok", released.ask("wait Cancelled 20000"))
    }

    @Test
    fun aReleasedSenderHearsACancelMadeOnline() = runBlocking<Unit>(Dispatchers.Default) {
        receivingFromTheReleasedBuild()
        current.service.cancelTransfer(current.state.transfers.first().id)
        assertEquals("ok", released.ask("wait Cancelled 20000"))
    }

    @Test
    fun aDroppedTransferToTheReleasedBuildStillResumes() = runBlocking<Unit>(Dispatchers.Default) {
        sendingToTheReleasedBuild()
        current.transport.goOffline()
        current.transferOnceIt("waits") { it.status == TransferStatus.Resuming }
        current.transport.goOnline()
        current.transferOnceIt("finishes") { it.status == TransferStatus.Done }
        assertEquals("ok", released.ask("wait Done 20000"))
    }
}
