package dev.stade.beemio.transport.tor

import kotlinx.coroutines.flow.StateFlow

interface EmbeddedTorRuntime {
    suspend fun ensureReady(localPort: Int, bridges: TorBridgeConfig = TorBridgeConfig()): TorReady
    suspend fun shutdown()
    suspend fun republishOnion(): Boolean
    fun isAlive(): Boolean
    fun invalidate()
    val statusFlow: StateFlow<TorStatus>
    suspend fun openEphemeralService(virtualPort: Int, clientAuthPublicBase32: String): EphemeralOnion
    suspend fun addClientAuth(serviceId: String, privateKeyBase64: String)
    suspend fun removeClientAuth(serviceId: String)
    suspend fun refreshCircuits()
}

interface EphemeralOnion {
    val serviceId: String
    val published: Boolean
    fun close()
}

data class TorReady(
    val socksHost: String,
    val socksPort: Int,
    val onionHostname: String?,
    val onionVirtualPort: Int,
    val onionLocalPort: Int,
    val onionPublished: Boolean = true
)

sealed interface TorStatus {
    data object Idle : TorStatus
    data class Bootstrapping(val percent: Int, val summary: String) : TorStatus
    data class Ready(val onion: String?, val published: Boolean = true) : TorStatus
    data class Failed(val reason: String) : TorStatus
}
