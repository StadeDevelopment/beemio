package dev.stade.beemio.transport

import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readFully
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

const val ONION_VIRTUAL_PORT = 7911

internal class TcpConnection : Connection {
    private val socket: Socket
    private val reader: ByteReadChannel
    private val writer: ByteWriteChannel
    private val writeMutex = Mutex()
    override val remoteAddress: String

    constructor(socket: Socket, remoteAddress: String) {
        this.socket = socket
        this.reader = socket.openReadChannel()
        this.writer = socket.openWriteChannel(autoFlush = true)
        this.remoteAddress = remoteAddress
    }

    constructor(socket: Socket, reader: ByteReadChannel, writer: ByteWriteChannel, remoteAddress: String) {
        this.socket = socket
        this.reader = reader
        this.writer = writer
        this.remoteAddress = remoteAddress
    }

    override suspend fun send(frame: ByteArray): Unit = writeMutex.withLock {
        val length = frame.size
        val header = ByteArray(4)
        header[0] = ((length ushr 24) and 0xff).toByte()
        header[1] = ((length ushr 16) and 0xff).toByte()
        header[2] = ((length ushr 8) and 0xff).toByte()
        header[3] = (length and 0xff).toByte()
        writer.writeFully(header, 0, 4)
        writer.writeFully(frame, 0, frame.size)
        writer.flush()
    }

    override suspend fun receive(): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val header = ByteArray(4)
            reader.readFully(header)
            val length = ((header[0].toInt() and 0xff) shl 24) or
                ((header[1].toInt() and 0xff) shl 16) or
                ((header[2].toInt() and 0xff) shl 8) or
                (header[3].toInt() and 0xff)
            if (length <= 0 || length > MAX_FRAME_BYTES) return@runCatching null
            val payload = ByteArray(length)
            reader.readFully(payload)
            payload
        }.getOrNull()
    }

    override suspend fun close() {
        runCatching { socket.close() }
    }

    private companion object {
        const val MAX_FRAME_BYTES = 2 * 1024 * 1024
    }
}
