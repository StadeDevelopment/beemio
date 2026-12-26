package dev.stade.beemio.core

import dev.stade.beemio.crypto.CryptoApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

private const val PAIR_INFO = 0x10
private const val PAIR_CONFIRM = 0x11
private const val INFO_TIMEOUT_MS = 30_000L
private const val CONFIRM_TIMEOUT_MS = 180_000L
private val TRUSTED_PSK_INFO = "beemio trusted psk v1".encodeToByteArray()

class DeviceInfo(val label: String, val platform: String, val onionKey: ByteArray)

class Peer(
    val identity: PublicIdentity,
    val label: String,
    val platform: String,
    val kind: PairKind,
    val onionKey: ByteArray,
    val psk: ByteArray,
    val pairedAtEpochSec: Long
)

sealed interface PairingResult {
    class Paired(val peer: Peer) : PairingResult
    data object Declined : PairingResult
    data object PeerDeclined : PairingResult
    data object TimedOut : PairingResult
}

class PairingSession(private val crypto: CryptoApi) {

    suspend fun run(
        channel: SecureChannel,
        kind: PairKind,
        me: DeviceInfo,
        nowEpochSec: Long,
        confirm: suspend (sas: String, peerLabel: String, peerId: String) -> Boolean
    ): PairingResult {
        check(channel.mode == HandshakeMode.Pairing) { "channel is not a pairing channel" }
        channel.send(
            ByteWriter().u8(PAIR_INFO)
                .text(DeviceLabel.fit(me.label)).text(me.platform.take(16)).bytes(me.onionKey).toByteArray()
        )
        val infoBytes = withTimeoutOrNull(INFO_TIMEOUT_MS) { channel.receive() } ?: return PairingResult.TimedOut
        val r = ByteReader(infoBytes)
        protocol(r.u8() == PAIR_INFO) { "expected pairing info" }
        val labelBytes = r.shortBytes()
        protocol(labelBytes.size <= DeviceLabel.MAX_PAIRING_BYTES) { "label too long" }
        val label = labelBytes.decodeToString().filter { it.code >= 0x20 && it.code != 0x7F }.trim()
            .ifEmpty { "Device" }
        val platform = r.text().take(16)
        val onionKey = r.bytes(ONION_KEY_LEN)
        r.end()

        val sas = shortAuthString(crypto, channel.channelBinding)
        val ok = confirm(sas, label, channel.peer.beemId(crypto))
        val undelivered = try {
            channel.send(byteArrayOf(PAIR_CONFIRM.toByte(), if (ok) 1 else 0))
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e
        }
        if (!ok) return PairingResult.Declined

        val answer = withTimeoutOrNull(CONFIRM_TIMEOUT_MS) { channel.receive() }
            ?: if (undelivered != null) throw undelivered else return PairingResult.TimedOut
        protocol(answer.size == 2 && answer[0].toInt() == PAIR_CONFIRM) { "expected pairing confirmation" }
        if (answer[1].toInt() != 1) return PairingResult.PeerDeclined
        if (undelivered != null) throw undelivered

        val psk = crypto.hkdf(channel.channelBinding, ByteArray(0), TRUSTED_PSK_INFO, PSK_LEN)
        return PairingResult.Paired(
            Peer(channel.peer, label, platform, kind, onionKey, psk, nowEpochSec)
        )
    }
}
