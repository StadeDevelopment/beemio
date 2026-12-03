package dev.stade.beemio.transport

import dev.stade.beemio.core.ByteReader
import dev.stade.beemio.core.ByteWriter
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.InetSocketAddress as KtorAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

const val MAX_LAN_ADDRESSES = 8

class LanOffer(val port: Int, val addresses: List<InetAddress>)

object LanLink {

    private const val PROBE = 0x40
    private const val OFFER = 0x41
    private const val NONE = 0x42
    private const val USED = 0x43

    private val selector by lazy { SelectorManager(Dispatchers.IO) }

    val probe: ByteArray get() = byteArrayOf(PROBE.toByte())
    val none: ByteArray get() = byteArrayOf(NONE.toByte())
    val used: ByteArray get() = byteArrayOf(USED.toByte())

    fun isProbe(b: ByteArray) = b.size == 1 && b[0].toInt() == PROBE
    fun isUsed(b: ByteArray) = b.size == 1 && b[0].toInt() == USED

    fun encodeOffer(port: Int, addresses: List<InetAddress>): ByteArray {
        val list = addresses.take(MAX_LAN_ADDRESSES)
        val w = ByteWriter(8 + list.size * 17).u8(OFFER).u16(port).u8(list.size)
        list.forEach { w.u8(it.address.size).bytes(it.address) }
        return w.toByteArray()
    }

    fun decodeOffer(b: ByteArray): LanOffer? = runCatching {
        val r = ByteReader(b)
        if (r.u8() != OFFER) return null
        val port = r.u16()
        if (port !in 1024..65535) return null
        val count = r.u8()
        if (count !in 1..MAX_LAN_ADDRESSES) return null
        val addresses = List(count) {
            val len = r.u8()
            require(len == 4 || len == 16)
            InetAddress.getByAddress(r.bytes(len))
        }
        r.end()
        LanOffer(port, addresses.filter { isPrivate(it) })
    }.getOrNull()?.takeIf { it.addresses.isNotEmpty() }

    fun isPrivate(a: InetAddress): Boolean = when (a) {
        is Inet4Address -> a.isSiteLocalAddress
        is Inet6Address -> (a.address[0].toInt() and 0xfe) == 0xfc
        else -> false
    }

    fun localAddresses(): List<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual && !it.isPointToPoint }
            .flatMap { it.inetAddresses.toList() }
            .filter { isPrivate(it) }
            .sortedBy { if (it is Inet4Address) 0 else 1 }
            .take(MAX_LAN_ADDRESSES)
    }.getOrDefault(emptyList())

    suspend fun listen(): ServerSocket = aSocket(selector).tcp().bind(hostname = "0.0.0.0", port = 0)

    fun portOf(server: ServerSocket): Int = (server.localAddress as KtorAddress).port

    suspend fun accept(server: ServerSocket): Connection {
        val socket = server.accept()
        return TcpConnection(socket, "lan://" + socket.remoteAddress.toString())
    }

    suspend fun connect(address: InetAddress, port: Int, timeoutMs: Long): Connection? {
        if (!isPrivate(address)) return null
        return withTimeoutOrNull(timeoutMs) {
            runCatching {
                val socket = aSocket(selector).tcp().connect(KtorAddress(address.hostAddress, port))
                TcpConnection(socket, "lan://${address.hostAddress}:$port")
            }.getOrNull()
        }
    }
}
