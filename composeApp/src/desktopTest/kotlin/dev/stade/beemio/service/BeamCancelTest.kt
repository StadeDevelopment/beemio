package dev.stade.beemio.service

import dev.stade.beemio.core.OnionAddress
import dev.stade.beemio.crypto
import dev.stade.beemio.interop.LoopbackNode
import dev.stade.beemio.interop.LoopbackTransport
import dev.stade.beemio.interop.SlowFile
import dev.stade.beemio.transport.BeamTransport
import dev.stade.beemio.transport.Connection
import dev.stade.beemio.transport.TransportPlugin
import dev.stade.beemio.transport.tor.EphemeralOnion
import dev.stade.beemio.ui.BeamPhase
import dev.stade.beemio.ui.TransferStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

private class BeamLoopback(private val inner: LoopbackTransport, private val registry: File) : TransportPlugin by inner, BeamTransport {
    override suspend fun connect(address: String, afterRefresh: suspend () -> Unit): Connection = inner.connect(address)
    override suspend fun addClientAuth(serviceId: String, privateKeyBase64: String) {}
    override suspend fun removeClientAuth(serviceId: String) {}
    override suspend fun openBeamService(clientAuthPublicBase32: String): EphemeralOnion {
        val host = OnionAddress.fromPublicKey(crypto, crypto.randomBytes(32))
        val own = inner.selfAddress()!!.removePrefix("tor://").substringBefore(':')
        File(registry, own).copyTo(File(registry, host))
        return object : EphemeralOnion {
            override val serviceId = host.removeSuffix(".onion")
            override val published = true
            override fun close() { File(registry, host).delete() }
        }
    }
}

class BeamCancelTest {

    private val root: File = Files.createTempDirectory("beem-beam").toFile()
    private val registry = File(root, "registry").apply { mkdirs() }
    private val sender = LoopbackNode("Sender", root, registry) { BeamLoopback(it, registry) }
    private val receiver = LoopbackNode("Receiver", root, registry) { BeamLoopback(it, registry) }

    @AfterTest
    fun cleanup() {
        runBlocking { listOf(sender, receiver).forEach { it.service.close() } }
        root.deleteRecursively()
    }

    private suspend fun runningBeam() {
        sender.setUp()
        receiver.setUp()
        sender.service.addFiles(listOf(SlowFile("film.bin", chunks = 200, pauseMs = 10)))
        sender.service.createBeam(600)
        sender.until("the link is ready") { sender.state.beam?.code != null }
        receiver.service.openBeam(sender.state.beam!!.code!!)
        receiver.accept()
        receiver.transferOnceIt("is receiving") { it.status == TransferStatus.Transferring && it.bytesDone > 0 }
    }

    @Test
    fun cancellingALinkStopsTheRunningDownload() = runBlocking<Unit>(Dispatchers.Default) {
        runningBeam()
        sender.service.cancelBeam()
        receiver.transferOnceIt("is cancelled") { it.status != TransferStatus.Transferring }
        assertEquals(TransferStatus.Cancelled, receiver.state.transfers.first().status)
        receiver.until("the staged part is gone", 5_000) { receiver.staged().isEmpty() }
        assertEquals(BeamPhase.Cancelled, sender.state.beam?.phase)
        assertEquals(TransferStatus.Cancelled, sender.state.transfers.first().status)
    }

    @Test
    fun lockingStopsTheRunningDownload() = runBlocking<Unit>(Dispatchers.Default) {
        runningBeam()
        sender.service.lockNow()
        receiver.transferOnceIt("is cancelled") { it.status != TransferStatus.Transferring }
        assertEquals(TransferStatus.Cancelled, receiver.state.transfers.first().status)
    }

    @Test
    fun anUndisturbedLinkStillDelivers() = runBlocking<Unit>(Dispatchers.Default) {
        runningBeam()
        receiver.transferOnceIt("finishes") { it.status == TransferStatus.Done }
        sender.until("the link is closed") { sender.state.beam?.phase == BeamPhase.Done }
    }
}
