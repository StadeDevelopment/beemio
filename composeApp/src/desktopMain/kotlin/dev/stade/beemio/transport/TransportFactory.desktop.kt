package dev.stade.beemio.transport

import dev.stade.beemio.appDirectory
import dev.stade.beemio.transport.tor.EmbeddedTorManager
import dev.stade.beemio.transport.tor.OnionKeyStore
import dev.stade.beemio.transport.tor.TorBinaryLoader
import java.io.File

actual fun platformTorTransport(settings: TransportSettings, onionKeys: OnionKeyStore): TransportPlugin =
    desktopTorTransport(appDirectory(), settings, onionKeys)

fun desktopTorTransport(appRoot: File, settings: TransportSettings, onionKeys: OnionKeyStore): TransportPlugin {
    val embedded = EmbeddedTorManager(
        appRoot = appRoot,
        virtualPort = ONION_VIRTUAL_PORT,
        layoutProvider = { TorBinaryLoader.prepare(appRoot) },
        onionKeys = onionKeys
    )
    return TorTransport(configProvider = { settings.torBridges() }, embedded = embedded)
}
