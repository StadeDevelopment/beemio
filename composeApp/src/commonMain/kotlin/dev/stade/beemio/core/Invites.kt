package dev.stade.beemio.core

import dev.stade.beemio.crypto.CryptoApi
import dev.stade.beemio.crypto.base32ToBytes
import dev.stade.beemio.crypto.toBase32

private const val ONION_VERSION: Byte = 3
private val ONION_CHECKSUM_TAG = ".onion checksum".encodeToByteArray()
private const val PAIR_PREFIX = "BEEMIO:P1:"
private const val BEAM_PREFIX = "BEEMIO:B1:"
const val ONION_KEY_LEN = 32

object OnionAddress {
    fun fromPublicKey(crypto: CryptoApi, publicKey: ByteArray): String {
        require(publicKey.size == ONION_KEY_LEN) { "onion key length" }
        val checksum = crypto.sha3_256(ONION_CHECKSUM_TAG + publicKey + byteArrayOf(ONION_VERSION)).copyOfRange(0, 2)
        return (publicKey + checksum + byteArrayOf(ONION_VERSION)).toBase32().lowercase() + ".onion"
    }

    fun toPublicKey(crypto: CryptoApi, address: String): ByteArray? {
        val label = address.trim().lowercase().removeSuffix(".onion").substringAfterLast('.')
        if (label.length != 56) return null
        val raw = runCatching { label.base32ToBytes() }.getOrNull() ?: return null
        if (raw.size != 35 || raw[34] != ONION_VERSION) return null
        val pk = raw.copyOfRange(0, 32)
        return if (fromPublicKey(crypto, pk).removeSuffix(".onion") == label) pk else null
    }
}

enum class PairKind(val code: Int) { OwnDevice(1), Contact(2);
    companion object { fun of(code: Int) = entries.firstOrNull { it.code == code } ?: throw ProtocolException("pair kind") }
}

class PairingInvite(
    val kind: PairKind,
    val fingerprint: ByteArray,
    val psk: ByteArray,
    val onionKey: ByteArray,
    val expiresAtEpochSec: Long
) {
    fun encode(): String = PAIR_PREFIX + ByteWriter(110)
        .u8(kind.code).bytes(fingerprint).bytes(psk).bytes(onionKey).u32(expiresAtEpochSec)
        .toByteArray().toBase32()

    fun isExpired(nowEpochSec: Long) = nowEpochSec >= expiresAtEpochSec

    companion object {
        fun decode(text: String): PairingInvite? = decodeWith(text, PAIR_PREFIX) { r ->
            PairingInvite(
                PairKind.of(r.u8()), r.bytes(FINGERPRINT_LEN), r.bytes(PSK_LEN), r.bytes(ONION_KEY_LEN), r.u32()
            )
        }
    }
}

class BeamLink(
    val onionKey: ByteArray,
    val clientAuthKey: ByteArray,
    val psk: ByteArray,
    val senderFingerprint: ByteArray,
    val expiresAtEpochSec: Long
) {
    fun encode(): String = BEAM_PREFIX + ByteWriter(140)
        .bytes(onionKey).bytes(clientAuthKey).bytes(psk).bytes(senderFingerprint).u32(expiresAtEpochSec)
        .toByteArray().toBase32()

    fun isExpired(nowEpochSec: Long) = nowEpochSec >= expiresAtEpochSec

    companion object {
        fun decode(text: String): BeamLink? = decodeWith(text, BEAM_PREFIX) { r ->
            BeamLink(r.bytes(ONION_KEY_LEN), r.bytes(32), r.bytes(PSK_LEN), r.bytes(FINGERPRINT_LEN), r.u32())
        }
    }
}

private fun <T> decodeWith(text: String, prefix: String, read: (ByteReader) -> T): T? {
    val cleaned = text.trim().filterNot { it.isWhitespace() }
    if (!cleaned.uppercase().startsWith(prefix)) return null
    return runCatching {
        val r = ByteReader(cleaned.substring(prefix.length).base32ToBytes())
        read(r).also { r.end() }
    }.getOrNull()
}
