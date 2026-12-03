package dev.stade.beemio.transport

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InboundAcceptLimiterTest {

    private var now = 0L

    @Test
    fun aFloodIsCappedAtTheConcurrencyLimit() {
        val limiter = InboundAcceptLimiter(maxConcurrent = 3, maxPerWindow = 1000) { now }
        repeat(3) { assertTrue(limiter.tryAcquire()) }
        assertFalse(limiter.tryAcquire())
        assertEquals(3, limiter.inFlight())
    }

    @Test
    fun finishedHandshakesFreeTheirSlot() {
        val limiter = InboundAcceptLimiter(maxConcurrent = 2, maxPerWindow = 1000) { now }
        assertTrue(limiter.tryAcquire()); assertTrue(limiter.tryAcquire())
        assertFalse(limiter.tryAcquire())
        limiter.release()
        assertTrue(limiter.tryAcquire())
    }

    @Test
    fun aSlowDripIsCappedPerWindowAndRefills() {
        val limiter = InboundAcceptLimiter(maxConcurrent = 100, maxPerWindow = 5, windowMs = 1_000) { now }
        repeat(5) { assertTrue(limiter.tryAcquire()); limiter.release() }
        assertFalse(limiter.tryAcquire())
        now += 1_000
        assertTrue(limiter.tryAcquire())
    }

    @Test
    fun releasingTooOftenNeverGoesNegative() {
        val limiter = InboundAcceptLimiter(maxConcurrent = 1, maxPerWindow = 1000) { now }
        limiter.release(); limiter.release()
        assertEquals(0, limiter.inFlight())
        assertTrue(limiter.tryAcquire())
        assertFalse(limiter.tryAcquire())
    }
}
