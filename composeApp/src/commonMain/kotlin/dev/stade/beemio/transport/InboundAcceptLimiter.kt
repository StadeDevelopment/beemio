package dev.stade.beemio.transport

class InboundAcceptLimiter(
    private val maxConcurrent: Int = 8,
    private val maxPerWindow: Int = 60,
    private val windowMs: Long = 60_000L,
    private val nowMs: () -> Long
) {
    private val lock = Any()
    private var inFlight = 0
    private val accepted = ArrayDeque<Long>()

    fun tryAcquire(): Boolean = synchronizedCompat(lock) {
        val now = nowMs()
        while (accepted.isNotEmpty() && now - accepted.first() >= windowMs) accepted.removeFirst()
        if (inFlight >= maxConcurrent || accepted.size >= maxPerWindow) return@synchronizedCompat false
        inFlight++
        accepted.addLast(now)
        true
    }

    fun release() = synchronizedCompat(lock) {
        if (inFlight > 0) inFlight--
    }

    fun inFlight(): Int = synchronizedCompat(lock) { inFlight }
}

internal expect inline fun <T> synchronizedCompat(lock: Any, block: () -> T): T
