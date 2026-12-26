package dev.stade.beemio.interop

import dev.stade.beemio.core.OnionAddress
import dev.stade.beemio.core.PairKind
import dev.stade.beemio.crypto
import dev.stade.beemio.crypto.KdfParams
import dev.stade.beemio.security.AppVault
import dev.stade.beemio.security.MemoryDeviceStore
import dev.stade.beemio.security.NoBiometrics
import dev.stade.beemio.service.BeemService
import dev.stade.beemio.transfer.CHUNK_SIZE
import dev.stade.beemio.transfer.FileStream
import dev.stade.beemio.transfer.OutgoingFile
import dev.stade.beemio.transport.Connection
import dev.stade.beemio.transport.ONION_VIRTUAL_PORT
import dev.stade.beemio.transport.PeerUnreachableException
import dev.stade.beemio.transport.TcpConnection
import dev.stade.beemio.transport.TransportInfo
import dev.stade.beemio.transport.TransportPlugin
import dev.stade.beemio.transport.TransportType
import dev.stade.beemio.ui.BeemUiState
import dev.stade.beemio.ui.KeyValueStore
import dev.stade.beemio.ui.PairingStatus
import dev.stade.beemio.ui.TransferStatus
import dev.stade.beemio.ui.TransferUi
import dev.stade.beemio.ui.VaultPhase
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.aSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess

class MemorySettings : KeyValueStore {
    private val map = ConcurrentHashMap<String, String>()
    override fun read(key: String) = map[key]
    override fun write(key: String, value: String) { map[key] = value }
}

class SlowFile(override val path: String, private val chunks: Int, private val pauseMs: Long) : OutgoingFile {
    override val size: Long get() = chunks.toLong() * CHUNK_SIZE
    override suspend fun open(): FileStream = object : FileStream {
        private var left = chunks
        override suspend fun read(buffer: ByteArray): Int {
            if (left == 0) return -1
            left--
            delay(pauseMs)
            buffer.fill(left.toByte())
            return buffer.size
        }
        override fun close() {}
    }
}

class LoopbackTransport(private val registry: File) : TransportPlugin {
    override val type = TransportType.TOR
    private val host = OnionAddress.fromPublicKey(crypto, crypto.randomBytes(32))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val selector = SelectorManager(Dispatchers.IO)
    private val live = CopyOnWriteArrayList<Connection>()
    private var server: ServerSocket? = null
    val dials = AtomicInteger()
    @Volatile var reachable = true
    override val info = MutableStateFlow(TransportInfo(type, "Loopback", available = false, running = false))

    override suspend fun start(handler: suspend (Connection) -> Unit) {
        val bound = aSocket(selector).tcp().bind(hostname = "127.0.0.1", port = 0)
        server = bound
        File(registry, host).writeText((bound.localAddress as InetSocketAddress).port.toString())
        info.value = info.value.copy(available = true, running = true)
        scope.launch {
            while (true) {
                val socket = runCatching { bound.accept() }.getOrNull() ?: break
                val connection = TcpConnection(socket, "tor://inbound")
                if (!reachable) { connection.close(); continue }
                live += connection
                scope.launch { handler(connection) }
            }
        }
    }

    override suspend fun stop() {
        runCatching { server?.close() }
        cutConnections()
        info.value = info.value.copy(running = false)
    }

    override suspend fun connect(address: String): Connection {
        dials.incrementAndGet()
        val port = File(registry, address.removePrefix("tor://").substringBefore(':')).takeIf { it.isFile }?.readText()?.toInt()
        if (!reachable || port == null) throw PeerUnreachableException("unreachable")
        val socket = runCatching { aSocket(selector).tcp().connect("127.0.0.1", port) }
            .getOrElse { throw PeerUnreachableException("refused") }
        return TcpConnection(socket, address).also { live += it }
    }

    override fun selfAddress(): String? = if (info.value.running) "tor://$host:$ONION_VIRTUAL_PORT" else null

    suspend fun cutConnections() {
        live.forEach { it.close() }
        live.clear()
    }

    suspend fun goOffline() {
        reachable = false
        cutConnections()
    }

    fun goOnline() { reachable = true }
}

class LoopbackNode(val name: String, root: File, registry: File, wrap: (LoopbackTransport) -> TransportPlugin = { it }) {
    val dir = File(root, name).apply { mkdirs() }
    val downloads = File(dir, "downloads")
    val transport = LoopbackTransport(registry)
    val settings = MemorySettings()
    val service = BeemService(
        dir = dir,
        downloads = downloads,
        platform = "macos",
        defaultDeviceLabel = name,
        kv = settings,
        vault = AppVault(dir, crypto, listOf(MemoryDeviceStore()), KdfParams(1024, 1, 1)),
        biometric = NoBiometrics,
        torFactory = { _, _ -> wrap(transport) }
    )
    val state: BeemUiState get() = service.state.value

    suspend fun setUp() {
        service.completeOnboarding(name, SYNTHETIC_PIN)
        until("$name is set up") { state.vault == VaultPhase.Unlocked && transport.selfAddress() != null }
    }

    suspend fun unlock() {
        service.unlock(SYNTHETIC_PIN)
        until("$name is unlocked") { state.vault == VaultPhase.Unlocked }
    }

    suspend fun until(what: String, timeoutMs: Long = 60_000, condition: () -> Boolean) {
        val met = withTimeoutOrNull(timeoutMs) {
            while (!condition()) delay(20)
            true
        }
        check(met == true) { "timed out waiting: $what; transfers=${state.transfers.map { it.status to it.detail }} offer=${state.incomingOffer != null}" }
    }

    suspend fun transferOnceIt(what: String, timeoutMs: Long = 60_000, matches: (TransferUi) -> Boolean): TransferUi {
        until("$name $what", timeoutMs) { state.transfers.firstOrNull()?.let(matches) == true }
        return state.transfers.first()
    }

    suspend fun send(to: String, file: OutgoingFile) {
        service.addFiles(listOf(file))
        service.send(state.peers.first { it.label == to }.key)
    }

    suspend fun accept() {
        until("$name is asked") { state.incomingOffer != null }
        service.answerOffer(true)
    }

    fun staged(): List<File> = File(dir, "incoming").listFiles().orEmpty().toList()

    companion object {
        const val SYNTHETIC_PIN = "271828"
    }
}

suspend fun introduce(a: LoopbackNode, b: LoopbackNode, kind: PairKind = PairKind.Contact) {
    a.service.createInvite(kind)
    a.until("invite") { a.state.invite != null }
    b.service.pairWithCode(a.state.invite!!.code)
    confirmPairing(a)
    confirmPairing(b)
    listOf(a, b).forEach { n -> n.until("${n.name} paired") { n.state.pairingStatus is PairingStatus.Paired } }
}

private suspend fun confirmPairing(node: LoopbackNode) {
    node.until("${node.name} sees the code") { node.state.pairingPrompt != null }
    node.service.answerPairing(true)
}

fun main(args: Array<String>): Unit = runBlocking {
    val node = LoopbackNode("Released", File(args[0]), File(args[1]))
    node.setUp()
    println("ready")
    while (true) {
        val words = (readlnOrNull() ?: break).split(' ')
        when (words[0]) {
            "pair" -> { node.service.pairWithCode(words[1]); confirmPairing(node); node.until("paired") { node.state.pairingStatus is PairingStatus.Paired }; println("ok") }
            "send" -> { node.send(node.state.peers.first().label, SlowFile("film.bin", words[1].toInt(), words[2].toLong())); println("ok") }
            "accept" -> { node.accept(); println("ok") }
            "status" -> println(node.state.transfers.firstOrNull()?.status ?: "None")
            "wait" -> println(runCatching { node.transferOnceIt("reaches ${words[1]}", words[2].toLong()) { it.status == TransferStatus.valueOf(words[1]) } }.fold({ "ok" }, { "timeout ${node.state.transfers.firstOrNull()?.status}" }))
            "asked" -> println(node.state.incomingOffer != null)
            "staged" -> println(node.staged().size)
            "count" -> println(node.state.transfers.size)
            "quit" -> break
        }
    }
    node.service.close()
    exitProcess(0)
}
