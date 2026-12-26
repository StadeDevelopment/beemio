package dev.stade.beemio.transfer

import dev.stade.beemio.crypto.IncrementalHash
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

const val RESUME_TTL_MS = 30 * 60_000L
private const val RESUME_MAX_PARKED = 8
private const val REFUSED_TTL_MS = RESUME_TTL_MS + 5 * 60_000L
private const val REFUSED_MAX = 64

class ParkedTransfer internal constructor(
    internal val key: String,
    internal val accepted: List<Int>,
    internal val cursor: Int,
    internal val saved: Map<Int, String>,
    internal val failed: Set<Int>,
    internal val current: IncomingFile?,
    internal val written: Long,
    internal val hasher: IncrementalHash,
    internal val done: Long,
    internal val total: Long,
    internal val parkedAt: Long
)

class ResumeCache(internal val now: () -> Long) {

    private val parked = LinkedHashMap<String, ParkedTransfer>()
    private val refused = LinkedHashMap<String, Long>()

    internal suspend fun take(key: String): ParkedTransfer? {
        val stale = mutableListOf<ParkedTransfer>()
        val hit = synchronizedBlock {
            val t = now()
            parked.values.filter { t - it.parkedAt > RESUME_TTL_MS }.forEach { parked.remove(it.key); stale += it }
            parked.remove(key)
        }
        stale.forEach { discard(it) }
        return hit
    }

    internal suspend fun park(entry: ParkedTransfer) {
        val evicted = mutableListOf<ParkedTransfer>()
        synchronizedBlock {
            parked.remove(entry.key)?.let { evicted += it }
            parked[entry.key] = entry
            while (parked.size > RESUME_MAX_PARKED) {
                val oldest = parked.keys.first()
                parked.remove(oldest)?.let { evicted += it }
            }
        }
        evicted.forEach { discard(it) }
    }

    suspend fun refuse(key: String) {
        val dropped = synchronizedBlock {
            refused.remove(key)
            refused[key] = now()
            while (refused.size > REFUSED_MAX) refused.remove(refused.keys.first())
            parked.remove(key)
        }
        dropped?.let { discard(it) }
    }

    internal suspend fun isRefused(key: String): Boolean = synchronizedBlock {
        val t = now()
        refused.values.removeAll { t - it > REFUSED_TTL_MS }
        key in refused
    }

    suspend fun sweep() {
        take("")
    }

    suspend fun clear() {
        val all = synchronizedBlock { parked.values.toList().also { parked.clear() } }
        all.forEach { discard(it) }
    }

    suspend fun size(): Int = synchronizedBlock { parked.size }

    private suspend fun discard(p: ParkedTransfer) {
        runCatching { p.current?.discard() }
    }

    private val lock = Mutex()

    private suspend fun <T> synchronizedBlock(block: () -> T): T = lock.withLock { block() }
}
