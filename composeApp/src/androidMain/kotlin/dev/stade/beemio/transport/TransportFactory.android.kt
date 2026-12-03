package dev.stade.beemio.transport

import dev.stade.beemio.appDirectory
import dev.stade.beemio.requireAppContext
import dev.stade.beemio.transport.tor.AndroidTorBinaryLoader
import dev.stade.beemio.transport.tor.EmbeddedTorManager
import dev.stade.beemio.transport.tor.OnionKeyStore
import java.io.File

actual fun platformTorTransport(settings: TransportSettings, onionKeys: OnionKeyStore): TransportPlugin =
    androidTorTransport(appDirectory(), settings, onionKeys)

fun androidTorTransport(appRoot: File, settings: TransportSettings, onionKeys: OnionKeyStore): TransportPlugin {
    val context = requireAppContext()
    val embedded = EmbeddedTorManager(
        appRoot = appRoot,
        virtualPort = ONION_VIRTUAL_PORT,
        layoutProvider = { AndroidTorBinaryLoader.prepare(context, appRoot) },
        onionKeys = onionKeys
    )
    return TorTransport(configProvider = { settings.torBridges() }, embedded = embedded)
}
