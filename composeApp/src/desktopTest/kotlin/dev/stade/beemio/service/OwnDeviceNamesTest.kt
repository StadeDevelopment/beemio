package dev.stade.beemio.service

import dev.stade.beemio.core.PairKind
import dev.stade.beemio.interop.LoopbackNode
import dev.stade.beemio.interop.LoopbackTransport
import dev.stade.beemio.interop.introduce
import dev.stade.beemio.transport.Connection
import dev.stade.beemio.transport.TransportPlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

private class HeldClosing(private val inner: LoopbackTransport) : TransportPlugin by inner {
    val gate = MutableStateFlow(true)
    val waiting = MutableStateFlow(false)

    override suspend fun connect(address: String): Connection {
        val connection = inner.connect(address)
        return object : Connection by connection {
            override suspend fun close() {
                if (!gate.value) {
                    waiting.value = true
                    gate.first { it }
                }
                connection.close()
            }
        }
    }
}

class OwnDeviceNamesTest {

    private val root: File = Files.createTempDirectory("beem-names").toFile()
    private val registry = File(root, "registry").apply { mkdirs() }
    private val nodes = listOf("First", "Second").map { LoopbackNode(it, root, registry) }

    @AfterTest
    fun cleanup() {
        runBlocking { nodes.forEach { it.service.close() } }
        root.deleteRecursively()
    }

    @Test
    fun aRenamedOwnDeviceShowsItsNewNameOnTheDeviceItWasPairedWith() = runBlocking<Unit>(Dispatchers.Default) {
        val (first, second) = nodes
        nodes.forEach { it.setUp() }
        introduce(first, second, PairKind.OwnDevice)
        second.service.renameDevice("Renamed")
        first.until("the new name", 20_000) { first.state.peers.map { it.label } == listOf("Renamed") }
        first.service.lockNow()
        first.unlock()
        assertEquals(listOf("Renamed"), first.state.peers.map { it.label })
    }

    @Test
    fun aNameChangedWhileSynchronisingIsSentRightAfterwards() = runBlocking<Unit>(Dispatchers.Default) {
        val first = nodes.first()
        lateinit var held: HeldClosing
        val third = LoopbackNode("Third", root, registry) { transport -> HeldClosing(transport).also { held = it } }
        try {
            first.setUp()
            third.setUp()
            introduce(first, third, PairKind.OwnDevice)
            held.gate.value = false
            first.until("a synchronisation is under way") {
                if (!held.waiting.value) third.service.syncNow()
                held.waiting.value
            }
            third.service.renameDevice("Renamed")
            third.until("renamed here") { third.state.deviceLabel == "Renamed" }
            delay(300)
            held.gate.value = true
            first.until("the new name", 20_000) { first.state.peers.map { it.label } == listOf("Renamed") }
        } finally {
            held.gate.value = true
            third.service.close()
        }
    }

    @Test
    fun aRenamedContactKeepsTheNameItWasPairedWith() = runBlocking<Unit>(Dispatchers.Default) {
        val (first, second) = nodes
        nodes.forEach { it.setUp() }
        introduce(first, second)
        second.service.renameDevice("Renamed")
        second.until("renamed here") { second.state.deviceLabel == "Renamed" }
        assertEquals(listOf("Second"), first.state.peers.map { it.label })
    }
}
