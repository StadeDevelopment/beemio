package dev.stade.beemio.transport

internal actual inline fun <T> synchronizedCompat(lock: Any, block: () -> T): T = synchronized(lock, block)
