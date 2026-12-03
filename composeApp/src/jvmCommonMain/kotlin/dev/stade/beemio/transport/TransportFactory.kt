package dev.stade.beemio.transport

import dev.stade.beemio.transport.tor.OnionKeyStore

expect fun platformTorTransport(settings: TransportSettings, onionKeys: OnionKeyStore): TransportPlugin
