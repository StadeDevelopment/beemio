package dev.stade.beemio.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

private const val CONNECT_TIMEOUT_MS = 60_000
private const val READ_TIMEOUT_MS = 90_000
private const val MAX_REDIRECTS = 5
private const val MAX_HEADER_BYTES = 64 * 1024

class HttpFailure(message: String) : IOException(message)

class TorHttps(private val socksHost: String, private val socksPort: Int, private val allowedHosts: Set<String>) {

    suspend fun get(url: String, maxBytes: Long, sink: OutputStream, onProgress: (Long, Long) -> Unit = { _, _ -> }): Long =
        withContext(Dispatchers.IO) {
            var target = URI(url)
            repeat(MAX_REDIRECTS + 1) {
                currentCoroutineContext().ensureActive()
                check(target)
                val response = request(target)
                response.use { r ->
                    when (r.status) {
                        200 -> return@withContext r.copyBody(maxBytes, sink, onProgress)
                        301, 302, 303, 307, 308 -> {
                            val location = r.headers["location"] ?: throw HttpFailure("redirect without a location")
                            target = target.resolve(location)
                        }
                        else -> throw HttpFailure("HTTP ${r.status}")
                    }
                }
            }
            throw HttpFailure("too many redirects")
        }

    suspend fun getBytes(url: String, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        get(url, maxBytes, out)
        return out.toByteArray()
    }

    private fun check(uri: URI) {
        if (uri.scheme != "https") throw HttpFailure("only https is allowed")
        val host = uri.host?.lowercase() ?: throw HttpFailure("no host")
        if (allowedHosts.none { host == it || host.endsWith(".$it") }) throw HttpFailure("host $host is not allowed")
    }

    private fun request(uri: URI): Response {
        val host = uri.host.lowercase()
        val port = if (uri.port > 0) uri.port else 443
        val raw = Socket()
        try {
            raw.connect(InetSocketAddress(socksHost, socksPort), CONNECT_TIMEOUT_MS)
            raw.soTimeout = READ_TIMEOUT_MS
            socksConnect(raw, host, port)
            val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, port, true) as SSLSocket
            tls.sslParameters = tls.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
                serverNames = listOf(SNIHostName(host))
                protocols = protocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
            }
            tls.startHandshake()
            val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
            val head = "GET $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: Beemio\r\nAccept: */*\r\nAccept-Encoding: identity\r\nConnection: close\r\n\r\n"
            tls.outputStream.apply { write(head.toByteArray(Charsets.US_ASCII)); flush() }
            val input = BufferedInputStream(tls.inputStream)
            val statusLine = readLine(input)
            val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: throw HttpFailure("bad status line")
            val headers = mutableMapOf<String, String>()
            var headerBytes = 0
            while (true) {
                val line = readLine(input)
                headerBytes += line.length
                if (headerBytes > MAX_HEADER_BYTES) throw HttpFailure("headers too large")
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
            return Response(status, headers, input, tls)
        } catch (e: Throwable) {
            runCatching { raw.close() }
            throw e
        }
    }

    private fun socksConnect(socket: Socket, host: String, port: Int) {
        val out = socket.getOutputStream()
        val input = socket.getInputStream()
        out.write(byteArrayOf(0x05, 0x01, 0x00))
        out.flush()
        val greet = readExact(input, 2)
        if (greet[0] != 0x05.toByte() || greet[1] != 0x00.toByte()) throw HttpFailure("SOCKS greeting refused")
        val name = host.toByteArray(Charsets.US_ASCII)
        if (name.size > 255) throw HttpFailure("host name too long")
        out.write(byteArrayOf(0x05, 0x01, 0x00, 0x03, name.size.toByte()) + name + byteArrayOf((port shr 8).toByte(), port.toByte()))
        out.flush()
        val reply = readExact(input, 4)
        if (reply[1] != 0x00.toByte()) throw HttpFailure("Tor could not reach $host (SOCKS ${reply[1].toInt() and 0xff})")
        when (reply[3].toInt()) {
            0x01 -> readExact(input, 4 + 2)
            0x04 -> readExact(input, 16 + 2)
            0x03 -> readExact(input, (readExact(input, 1)[0].toInt() and 0xff) + 2)
            else -> throw HttpFailure("bad SOCKS reply")
        }
    }

    private class Response(val status: Int, val headers: Map<String, String>, val body: InputStream, val socket: Socket) : AutoCloseable {

        override fun close() {
            runCatching { socket.close() }
        }

        suspend fun copyBody(maxBytes: Long, sink: OutputStream, onProgress: (Long, Long) -> Unit): Long {
            val length = headers["content-length"]?.toLongOrNull()
            if (length != null && length > maxBytes) throw HttpFailure("response too large")
            val chunked = headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true
            val buf = ByteArray(64 * 1024)
            var total = 0L
            suspend fun pump(limit: Long) {
                var left = limit
                while (left != 0L) {
                    currentCoroutineContext().ensureActive()
                    val want = if (left < 0) buf.size else minOf(buf.size.toLong(), left).toInt()
                    val n = body.read(buf, 0, want)
                    if (n < 0) {
                        if (left > 0) throw HttpFailure("connection closed early")
                        return
                    }
                    total += n
                    if (total > maxBytes) throw HttpFailure("response too large")
                    sink.write(buf, 0, n)
                    onProgress(total, length ?: -1)
                    if (left > 0) left -= n
                }
            }
            when {
                chunked -> while (true) {
                    val size = readLine(body).substringBefore(';').trim().toLongOrNull(16) ?: throw HttpFailure("bad chunk")
                    if (size == 0L) break
                    pump(size)
                    readLine(body)
                }
                length != null -> pump(length)
                else -> pump(-1)
            }
            return total
        }
    }

    companion object {
        private fun readExact(input: InputStream, n: Int): ByteArray {
            val out = ByteArray(n)
            var off = 0
            while (off < n) {
                val r = input.read(out, off, n - off)
                if (r < 0) throw HttpFailure("connection closed")
                off += r
            }
            return out
        }

        private fun readLine(input: InputStream): String {
            val sb = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0) throw HttpFailure("connection closed")
                if (c == '\n'.code) break
                if (c != '\r'.code) sb.append(c.toChar())
                if (sb.length > 8192) throw HttpFailure("line too long")
            }
            return sb.toString()
        }
    }
}
