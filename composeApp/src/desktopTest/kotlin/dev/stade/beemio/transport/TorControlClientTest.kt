package dev.stade.beemio.transport

import dev.stade.beemio.crypto
import dev.stade.beemio.crypto.toBase32
import dev.stade.beemio.transport.tor.TorControlClient
import java.net.ServerSocket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TorControlClientTest {

    private val server = ServerSocket(0)
    private val received = CopyOnWriteArrayList<String>()
    private val serviceId = "a".repeat(56)

    init {
        thread(isDaemon = true) {
            server.accept().use { s ->
                val reader = s.getInputStream().bufferedReader()
                val writer = s.getOutputStream().bufferedWriter()
                while (true) {
                    val line = reader.readLine() ?: break
                    received += line
                    val reply = when {
                        line.startsWith("ADD_ONION") -> "250-ServiceID=$serviceId\r\n250 OK\r\n"
                        line == "QUIT" -> "250 closing connection\r\n"
                        else -> "250 OK\r\n"
                    }
                    writer.write(reply)
                    writer.flush()
                }
            }
        }
    }

    @AfterTest
    fun close() { server.close() }

    @Test
    fun ephemeralServiceAndClientAuthUseTheDocumentedCommands() {
        val pub = crypto.randomBytes(32).toBase32()
        val priv = Base64.getEncoder().encodeToString(crypto.randomBytes(32))
        TorControlClient("127.0.0.1", server.localPort).use { c ->
            assertEquals(serviceId, c.addEphemeralOnion(7911, 40123, pub))
            c.addClientAuth(serviceId, priv)
            c.removeClientAuth(serviceId)
        }
        Thread.sleep(100)
        assertEquals("ADD_ONION NEW:ED25519-V3 Flags=DiscardPK,V3Auth Port=7911,127.0.0.1:40123 ClientAuthV3=$pub", received[0])
        assertEquals("ONION_CLIENT_AUTH_ADD $serviceId x25519:$priv", received[1])
        assertEquals("ONION_CLIENT_AUTH_REMOVE $serviceId", received[2])
        assertTrue(received[0].contains("DiscardPK"))
    }

    @Test
    fun injectedControlCommandsAreRefusedBeforeSending() {
        TorControlClient("127.0.0.1", server.localPort).use { c ->
            assertFailsWith<IllegalArgumentException> { c.addClientAuth("$serviceId\r\nSIGNAL HALT", "x") }
            assertFailsWith<IllegalArgumentException> { c.addEphemeralOnion(7911, 1, "abc\r\nSIGNAL HALT") }
            assertFailsWith<IllegalArgumentException> { c.removeClientAuth("../$serviceId") }
        }
        Thread.sleep(100)
        assertTrue(received.none { it.contains("SIGNAL") })
    }
}
