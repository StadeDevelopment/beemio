package dev.stade.beemio.service

import dev.stade.beemio.core.PairKind
import dev.stade.beemio.interop.LoopbackNode
import dev.stade.beemio.interop.introduce
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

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
    fun aRenamedContactKeepsTheNameItWasPairedWith() = runBlocking<Unit>(Dispatchers.Default) {
        val (first, second) = nodes
        nodes.forEach { it.setUp() }
        introduce(first, second)
        second.service.renameDevice("Renamed")
        second.until("renamed here") { second.state.deviceLabel == "Renamed" }
        assertEquals(listOf("Second"), first.state.peers.map { it.label })
    }
}
