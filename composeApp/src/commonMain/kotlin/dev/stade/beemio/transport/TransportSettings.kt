package dev.stade.beemio.transport

class TransportSettings(private val read: (String) -> String?, private val write: (String, String) -> Unit) {
    fun torBridges(): String = read("tor.bridges") ?: ""
    fun setTorBridges(config: String) = write("tor.bridges", config)
}
