package dev.stade.beemio.service

import dev.stade.beemio.crypto
import dev.stade.beemio.transfer.IncomingEntry
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DiskIncomingStoreTest {

    private val root: File = Files.createTempDirectory("beem-in").toFile()
    private val downloads = File(root, "downloads")
    private val staging = File(root, "staging")
    private val store = DiskIncomingStore(crypto, downloads, staging, "linux")

    @AfterTest
    fun cleanup() { root.deleteRecursively() }

    private fun entry(vararg segments: String) = IncomingEntry(0, segments.toList(), 0, ByteArray(32), false)

    private fun containsMarker(dir: File, marker: String) =
        dir.walkTopDown().filter { it.isFile }.any { it.readText(Charsets.ISO_8859_1).contains(marker) }

    @Test
    fun stagedBytesAreEncryptedAndCommitRestoresThem() = runBlocking {
        val marker = "PLAINTEXT-MARKER-" + "z".repeat(100)
        val file = store.begin(ByteArray(16), entry("docs", "note.txt"))
        file.write(marker.encodeToByteArray())
        file.write(ByteArray(70_000) { 7 })
        assertFalse(containsMarker(staging, marker), "staging must not hold plaintext")
        val path = file.commit()
        assertEquals(File(downloads, "docs/note.txt").canonicalPath, File(path).canonicalPath)
        assertContentEquals(marker.encodeToByteArray() + ByteArray(70_000) { 7 }, File(path).readBytes())
        assertTrue(staging.listFiles()!!.isEmpty())
        assertTrue(downloads.walkTopDown().none { it.name.startsWith(".beemio-") })
    }

    @Test
    fun discardLeavesNothingBehind() = runBlocking {
        val file = store.begin(ByteArray(16), entry("x.bin"))
        file.write("secret".encodeToByteArray())
        file.discard()
        assertTrue(staging.listFiles()!!.isEmpty())
        assertFalse(File(downloads, "x.bin").exists())
    }

    @Test
    fun existingFilesAreNeverOverwritten() = runBlocking {
        downloads.mkdirs()
        File(downloads, "a.txt").writeText("old")
        val file = store.begin(ByteArray(16), entry("a.txt"))
        file.write("new".encodeToByteArray())
        val path = file.commit()
        assertEquals("a (1).txt", File(path).name)
        assertEquals("old", File(downloads, "a.txt").readText())
    }

    @Test
    fun symlinkInsideDownloadsCannotRedirectWrites() = runBlocking {
        downloads.mkdirs()
        val outside = File(root, "outside").apply { mkdirs() }
        Files.createSymbolicLink(File(downloads, "evil").toPath(), outside.toPath())
        val file = store.begin(ByteArray(16), entry("evil", "payload.txt"))
        file.write("x".encodeToByteArray())
        val failed = runCatching { file.commit() }.isFailure
        assertTrue(failed)
        assertFalse(File(outside, "payload.txt").exists())
    }

    @Test
    fun receivedFilesAreNotExecutable() = runBlocking {
        val windows = System.getProperty("os.name").lowercase().contains("windows")
        val platformStore = if (windows) DiskIncomingStore(crypto, downloads, staging, "windows") else store
        val file = platformStore.begin(ByteArray(16), entry("run.sh"))
        file.write("echo hi".encodeToByteArray())
        val received = File(file.commit())
        if (windows) {
            assertEquals("[ZoneTransfer]\r\nZoneId=3\r\n", File(received.path + ":Zone.Identifier").readText())
        } else {
            assertFalse(received.canExecute())
        }
    }
}
