package dev.stade.beemio.service

import dev.stade.beemio.transfer.FileStream
import dev.stade.beemio.transfer.OutgoingFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

class StreamFileHandle(private val input: InputStream) : FileStream {
    override suspend fun read(buffer: ByteArray): Int = withContext(Dispatchers.IO) { input.read(buffer) }
    override fun close() = input.close()
}

class LocalOutgoingFile(private val file: File, override val path: String = file.name) : OutgoingFile {
    override val size: Long = file.length()
    override suspend fun open(): FileStream = withContext(Dispatchers.IO) { StreamFileHandle(file.inputStream()) }
}
