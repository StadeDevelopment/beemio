package dev.stade.beemio.service

import dev.stade.beemio.crypto.CryptoApi
import dev.stade.beemio.crypto.zero
import dev.stade.beemio.transfer.CHUNK_SIZE
import dev.stade.beemio.transfer.FileNames
import dev.stade.beemio.transfer.IncomingEntry
import dev.stade.beemio.transfer.IncomingFile
import dev.stade.beemio.transfer.IncomingStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserDefinedFileAttributeView
import java.util.UUID

private const val SPACE_MARGIN = 64L * 1024 * 1024

class DiskIncomingStore(
    private val crypto: CryptoApi,
    private val root: File,
    private val staging: File,
    private val platform: String,
    private val publish: (File) -> String = { it.path }
) : IncomingStore {

    init {
        root.mkdirs()
        staging.mkdirs()
        staging.listFiles()?.forEach { it.delete() }
    }

    override fun hasSpaceFor(bytes: Long): Boolean = listOf(root, staging).all {
        it.mkdirs()
        it.usableSpace - SPACE_MARGIN > bytes
    }

    override suspend fun begin(transferId: ByteArray, entry: IncomingEntry): IncomingFile = withContext(Dispatchers.IO) {
        staging.mkdirs()
        val part = File(staging, UUID.randomUUID().toString() + ".part")
        runCatching {
            Files.createFile(part.toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        }.onFailure { part.createNewFile() }
        DiskFile(part, entry)
    }

    private inner class DiskFile(private val part: File, private val entry: IncomingEntry) : IncomingFile {
        private val key = crypto.randomBytes(32)
        private val out = DataOutputStream(BufferedOutputStream(FileOutputStream(part)))
        private var counter = 0L

        override suspend fun write(data: ByteArray) = withContext(Dispatchers.IO) {
            var offset = 0
            while (offset < data.size) {
                val end = minOf(data.size, offset + CHUNK_SIZE)
                val aad = counterBytes(counter)
                val sealed = crypto.aeadSeal(key, nonceFor(counter), data.copyOfRange(offset, end), aad)
                counter++
                out.writeInt(sealed.size)
                out.write(sealed)
                offset = end
            }
        }

        override suspend fun commit(): String = withContext(Dispatchers.IO) {
            out.flush()
            out.close()
            root.mkdirs()
            val canonicalRoot = root.canonicalFile
            val realRoot = canonicalRoot.toPath().toRealPath()
            var dir = canonicalRoot
            for (segment in entry.segments.dropLast(1)) {
                dir = File(dir, segment)
                check(dir.canonicalFile.toPath().startsWith(canonicalRoot.toPath())) { "path escapes the download folder" }
                if (!dir.exists()) dir.mkdir()
                check(dir.isDirectory) { "a file is in the way of a folder" }
                check(dir.toPath().toRealPath().startsWith(realRoot)) { "path escapes the download folder" }
            }
            check(dir.toPath().toRealPath().startsWith(realRoot)) { "path escapes the download folder" }
            val temp = File(dir, ".beemio-" + UUID.randomUUID() + ".partial")
            check(temp.canonicalFile.toPath().startsWith(canonicalRoot.toPath())) { "path escapes the download folder" }
            try {
                decryptInto(temp)
                val name = FileNames.uniqueName(entry.segments.last()) { File(dir, it).exists() }
                val target = File(dir, name)
                check(target.canonicalFile.toPath().startsWith(canonicalRoot.toPath())) { "path escapes the download folder" }
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                runCatching {
                    Files.setPosixFilePermissions(target.toPath(), PosixFilePermissions.fromString("rw-r-----"))
                }
                markDownloaded(target)
                publish(target)
            } finally {
                temp.delete()
                part.delete()
                key.zero()
            }
        }

        private fun decryptInto(temp: File) {
            DataInputStream(BufferedInputStream(FileInputStream(part))).use { input ->
                FileOutputStream(temp).use { fos ->
                    var expected = 0L
                    while (expected < counter) {
                        val len = input.readInt()
                        check(len in 16..(CHUNK_SIZE + 16)) { "staged chunk length" }
                        val sealed = ByteArray(len)
                        input.readFully(sealed)
                        val plain = crypto.aeadOpen(key, nonceFor(expected), sealed, counterBytes(expected))
                            ?: error("staged data failed authentication")
                        fos.write(plain)
                        expected++
                    }
                    check(input.read() == -1) { "staged data has trailing bytes" }
                    fos.fd.sync()
                }
            }
        }

        override suspend fun discard() {
            withContext(Dispatchers.IO) {
                runCatching { out.close() }
                part.delete()
                key.zero()
            }
        }
    }

    private fun counterBytes(c: Long): ByteArray = ByteArray(8) { i -> (c ushr (56 - 8 * i)).toByte() }

    private fun nonceFor(c: Long): ByteArray = ByteArray(4) + counterBytes(c)

    private fun markDownloaded(file: File) {
        when (platform) {
            "macos" -> runCatching {
                val view = Files.getFileAttributeView(file.toPath(), UserDefinedFileAttributeView::class.java)
                val stamp = java.lang.Long.toHexString(System.currentTimeMillis() / 1000)
                view?.write("com.apple.quarantine", ByteBuffer.wrap("0081;$stamp;Beemio;".toByteArray()))
            }
            "windows" -> runCatching {
                FileOutputStream(file.path + ":Zone.Identifier").use {
                    it.write("[ZoneTransfer]\r\nZoneId=3\r\n".toByteArray())
                }
            }
        }
    }
}
