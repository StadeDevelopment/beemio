package dev.stade.beemio

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SingleInstanceTest {

    @Test
    fun aSecondLaunchForwardsItsFilesAndStops() {
        val dir: File = Files.createTempDirectory("beemio-single").toFile()
        val received = CopyOnWriteArrayList<String>()
        assertTrue(SingleInstance.acquireOrForward(dir, emptyList()) { received += it })
        val paths = listOf("/tmp/a b.txt", "/Users/Shared/Fotoğraflar/şehir,1.jpg")
        assertFalse(SingleInstance.acquireOrForward(dir, paths) { error("the second launch must not become primary") })
        repeat(50) { if (received.size < 2) Thread.sleep(50) }
        assertEquals(paths, received.toList())
    }

    @Test
    fun pathsSurviveEncoding() {
        val paths = listOf("C:\\Users\\x\\a,b.txt", "/ü/ğ/ş", "")
        assertEquals(paths.filter { it.isNotEmpty() }, SingleInstance.decode(SingleInstance.encode(paths)).filter { it.isNotEmpty() })
    }
}
