package dev.stade.beemio

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileLock
import java.util.Base64
import kotlin.concurrent.thread

private const val MAX_PAYLOAD_CHARS = 256 * 1024
private const val READ_TIMEOUT_MS = 5_000
private const val MAX_CLIENTS = 4

object SingleInstance {

    private val liveClients = java.util.concurrent.Semaphore(MAX_CLIENTS)
    @Volatile private var lockFileRef: RandomAccessFile? = null
    @Volatile private var lockRef: FileLock? = null
    @Volatile private var serverRef: ServerSocket? = null

    fun encode(paths: List<String>): String =
        paths.joinToString(",") { Base64.getEncoder().encodeToString(it.toByteArray(Charsets.UTF_8)) }

    fun decode(payload: String): List<String> =
        payload.split(',').filter { it.isNotBlank() }.mapNotNull {
            runCatching { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }.getOrNull()
        }

    fun acquireOrForward(appRoot: File, paths: List<String>, onPaths: (List<String>) -> Unit): Boolean {
        appRoot.mkdirs()
        val raf = RandomAccessFile(File(appRoot, "single.lock"), "rw")
        val lock = runCatching { raf.channel.tryLock() }.getOrNull()
        val portFile = File(appRoot, "single.port")
        if (lock == null) {
            runCatching { raf.close() }
            forward(portFile, paths)
            return false
        }
        lockFileRef = raf
        lockRef = lock
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        serverRef = server
        portFile.writeText(server.localPort.toString())
        thread(isDaemon = true, name = "beemio-single-instance") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                if (!liveClients.tryAcquire()) {
                    runCatching { socket.close() }
                    continue
                }
                thread(isDaemon = true) {
                    try {
                        socket.use { s ->
                            s.soTimeout = READ_TIMEOUT_MS
                            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                            val sb = StringBuilder()
                            while (sb.length < MAX_PAYLOAD_CHARS) {
                                val ch = runCatching { reader.read() }.getOrDefault(-1)
                                if (ch < 0 || ch == '\n'.code) break
                                sb.append(ch.toChar())
                            }
                            onPaths(decode(sb.toString().trim()))
                        }
                    } finally {
                        liveClients.release()
                    }
                }
            }
        }
        return true
    }

    private fun forward(portFile: File, paths: List<String>) {
        val port = runCatching { portFile.readText().trim().toInt() }.getOrNull() ?: return
        runCatching {
            Socket(InetAddress.getByName("127.0.0.1"), port).use { socket ->
                val w = OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8)
                w.write(encode(paths))
                w.write("\n")
                w.flush()
            }
        }
    }
}
