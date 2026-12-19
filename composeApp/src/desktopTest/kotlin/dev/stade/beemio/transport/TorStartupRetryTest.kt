package dev.stade.beemio.transport

import dev.stade.beemio.transport.tor.EmbeddedTorRuntime
import dev.stade.beemio.transport.tor.EphemeralOnion
import dev.stade.beemio.transport.tor.TorBridgeConfig
import dev.stade.beemio.transport.tor.TorReady
import dev.stade.beemio.transport.tor.TorStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal class FlakyTorRuntime(
    private val failures: Int,
    private val reason: String = "another Tor process is running with the same data directory",
    private val attemptMillis: Long = 20
) : EmbeddedTorRuntime {
    val attempts = AtomicInteger()
    val invalidations = AtomicInteger()
    val shutdowns = AtomicInteger()
    val running = AtomicInteger()
    val mostAtOnce = AtomicInteger()
    private val status = MutableStateFlow<TorStatus>(TorStatus.Idle)
    override val statusFlow: StateFlow<TorStatus> = status

    override suspend fun ensureReady(localPort: Int, bridges: TorBridgeConfig): TorReady {
        val now = running.incrementAndGet()
        mostAtOnce.updateAndGet { maxOf(it, now) }
        try {
            delay(attemptMillis)
            if (attempts.incrementAndGet() <= failures) {
                status.value = TorStatus.Failed(reason)
                error(reason)
            }
            status.value = TorStatus.Ready("synthetic", true)
            return TorReady("127.0.0.1", 9, "synthetic.onion", 7901, localPort, true)
        } finally {
            running.decrementAndGet()
        }
    }

    override suspend fun shutdown() {
        shutdowns.incrementAndGet()
        status.value = TorStatus.Idle
    }

    override suspend fun republishOnion(): Boolean = false
    override fun isAlive(): Boolean = status.value is TorStatus.Ready
    override fun invalidate() {
        invalidations.incrementAndGet()
    }

    override suspend fun openEphemeralService(virtualPort: Int, clientAuthPublicBase32: String): EphemeralOnion = error("not used")
    override suspend fun addClientAuth(serviceId: String, privateKeyBase64: String) = Unit
    override suspend fun removeClientAuth(serviceId: String) = Unit
    override suspend fun refreshCircuits() = Unit
}

internal suspend fun TorTransport.awaitInfo(millis: Long, predicate: (TransportInfo) -> Boolean): Boolean =
    withTimeoutOrNull(millis) {
        while (!predicate(info.value)) delay(10)
        true
    } ?: false

class TorStartupRetryTest {

    @Test
    fun aFailedFirstStartIsRetriedUntilTorComesUp() = runBlocking {
        val runtime = FlakyTorRuntime(failures = 1)
        val transport = TorTransport(embedded = runtime)
        transport.start { }
        try {
            assertTrue(transport.awaitInfo(20_000) { it.running && it.available }, "Tor never came up after a failed first start: ${transport.info.value}")
            assertEquals(2, runtime.attempts.get())
        } finally {
            transport.stop()
        }
    }
}

class TorStartupRetryPolicyTest {

    private val quick = listOf(30L, 60L, 120L)

    @Test
    fun retriesWaitLongerEachTimeUpToAMinuteAndStopAfterABoundedNumberOfAttempts() {
        val delays = TOR_STARTUP_RETRY_DELAYS_MS
        assertTrue(delays.first() >= 1_000)
        assertTrue(delays.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(delays.zipWithNext().take(5).all { (a, b) -> b > a })
        assertTrue(delays.max() <= 60_000)
        assertTrue(delays.size in 3..10)
    }

    @Test
    fun onlyOneStartRunsAtATimeAndTheFailedRuntimeIsClearedBeforeEachRetry() = runBlocking {
        val runtime = FlakyTorRuntime(failures = 2)
        val transport = TorTransport(embedded = runtime, startupRetryDelaysMs = quick)
        transport.start { }
        try {
            assertTrue(transport.awaitInfo(5_000) { it.running && it.available })
            assertEquals(3, runtime.attempts.get())
            assertEquals(2, runtime.invalidations.get())
            assertEquals(1, runtime.mostAtOnce.get())
            assertTrue(!transport.info.value.failed)
        } finally {
            transport.stop()
        }
    }

    @Test
    fun aPermanentFailureStaysVisibleAndRetriesEnd() = runBlocking {
        val runtime = FlakyTorRuntime(failures = Int.MAX_VALUE, reason = "Bridge support requested but the obfs4 (lyrebird) binary was not found")
        val transport = TorTransport(embedded = runtime, startupRetryDelaysMs = quick)
        transport.start { }
        try {
            assertTrue(transport.awaitInfo(5_000) { runtime.attempts.get() == quick.size + 1 && it.message.startsWith("failed to start") })
            delay(500)
            assertEquals(quick.size + 1, runtime.attempts.get())
            val info = transport.info.value
            assertTrue(info.failed && !info.available && !info.running)
            assertTrue("obfs4" in info.message, info.message)
        } finally {
            transport.stop()
        }
    }

    @Test
    fun nothingIsAvailableWhileStartingFails() = runBlocking {
        val runtime = FlakyTorRuntime(failures = Int.MAX_VALUE)
        val transport = TorTransport(embedded = runtime, startupRetryDelaysMs = listOf(200L, 200L))
        transport.start { }
        try {
            repeat(20) {
                val info = transport.info.value
                assertTrue(!info.available && !info.running, info.toString())
                delay(20)
            }
            assertEquals(null, transport.selfAddress())
        } finally {
            transport.stop()
        }
    }

    @Test
    fun stoppingCancelsPendingRetries() = runBlocking {
        val runtime = FlakyTorRuntime(failures = Int.MAX_VALUE)
        val transport = TorTransport(embedded = runtime, startupRetryDelaysMs = listOf(150L, 150L, 150L, 150L))
        transport.start { }
        transport.stop()
        delay(900)
        assertEquals(1, runtime.attempts.get())
        assertTrue(!transport.info.value.running)
    }

    @Test
    fun aStartThatFinishesAfterStopDoesNotComeOnline() = runBlocking {
        val runtime = FlakyTorRuntime(failures = 1, attemptMillis = 300)
        val transport = TorTransport(embedded = runtime, startupRetryDelaysMs = listOf(30L))
        transport.start { }
        delay(150)
        transport.stop()
        delay(800)
        assertTrue(!transport.info.value.running && !transport.info.value.available, transport.info.value.toString())
        assertTrue(runtime.shutdowns.get() >= 1)
    }

    @Test
    fun aLaterStartAfterStopRetriesAgain() = runBlocking {
        val runtime = FlakyTorRuntime(failures = 2)
        val transport = TorTransport(embedded = runtime, startupRetryDelaysMs = listOf(500L, 500L))
        transport.start { }
        transport.stop()
        transport.start { }
        try {
            assertTrue(transport.awaitInfo(5_000) { it.running && it.available }, transport.info.value.toString())
            assertEquals(1, runtime.mostAtOnce.get())
        } finally {
            transport.stop()
        }
    }
}
