package dev.stade.beemio.service

import dev.stade.beemio.core.Identity
import dev.stade.beemio.core.PairKind
import dev.stade.beemio.core.Peer
import dev.stade.beemio.core.PublicIdentity
import dev.stade.beemio.core.RingKey
import dev.stade.beemio.core.RingRecord
import dev.stade.beemio.core.RingState
import dev.stade.beemio.crypto.platformCrypto
import dev.stade.beemio.crypto.toHex
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64

@Serializable
private data class StoredPeer(
    val identity: String,
    val label: String,
    val platform: String,
    val kind: Int,
    val onionKey: String,
    val psk: String,
    val pairedAt: Long
)

@Serializable
private data class StoredKey(val key: String, val generation: Long, val updatedAt: Long, val updatedBy: String)

@Serializable
private data class StoredRecord(
    val identity: String,
    val label: String,
    val platform: String,
    val onionKey: String,
    val revision: Long,
    val updatedAt: Long,
    val updatedBy: String,
    val removed: Boolean
)

@Serializable
private data class StoredRing(val current: StoredKey, val previous: StoredKey? = null, val records: List<StoredRecord>)

@Serializable
private data class StoredState(
    val version: Int = 1,
    val identity: String,
    val label: String,
    val peers: List<StoredPeer> = emptyList(),
    val onionKey: String? = null,
    val ring: StoredRing? = null
)

class LocalSnapshot(
    val identity: Identity,
    val label: String,
    val peers: List<Peer>,
    val onionKey: String? = null,
    val ring: RingState? = null
)

object LocalState {

    private val crypto = platformCrypto()
    private val json = Json { ignoreUnknownKeys = true }
    private val b64 = Base64.getEncoder()
    private val unb64 = Base64.getDecoder()

    fun decode(bytes: ByteArray): LocalSnapshot {
        val stored = json.decodeFromString(StoredState.serializer(), bytes.decodeToString())
        return LocalSnapshot(
            identity = Identity.importSecret(unb64.decode(stored.identity)),
            label = stored.label,
            peers = stored.peers.map {
                Peer(
                    identity = PublicIdentity.decode(unb64.decode(it.identity)),
                    label = it.label,
                    platform = it.platform,
                    kind = PairKind.of(it.kind),
                    onionKey = unb64.decode(it.onionKey),
                    psk = unb64.decode(it.psk),
                    pairedAtEpochSec = it.pairedAt
                )
            },
            onionKey = stored.onionKey,
            ring = stored.ring?.let { ring ->
                RingState(
                    current = ring.current.toKey(),
                    previous = ring.previous?.toKey(),
                    records = ring.records.associate { r ->
                        val identity = PublicIdentity.decode(unb64.decode(r.identity))
                        val fp = identity.fingerprint(crypto).toHex()
                        fp to RingRecord(identity, fp, r.label, r.platform, unb64.decode(r.onionKey), r.revision, r.updatedAt, r.updatedBy, r.removed)
                    }
                )
            }
        )
    }

    private fun StoredKey.toKey() = RingKey(unb64.decode(key), generation, updatedAt, updatedBy)

    private fun RingKey.toStored() = StoredKey(b64.encodeToString(key), generation, updatedAt, updatedBy)

    fun encode(snapshot: LocalSnapshot): ByteArray {
        val stored = StoredState(
            identity = b64.encodeToString(snapshot.identity.exportSecret()),
            label = snapshot.label,
            peers = snapshot.peers.map {
                StoredPeer(
                    identity = b64.encodeToString(it.identity.encoded()),
                    label = it.label,
                    platform = it.platform,
                    kind = it.kind.code,
                    onionKey = b64.encodeToString(it.onionKey),
                    psk = b64.encodeToString(it.psk),
                    pairedAt = it.pairedAtEpochSec
                )
            },
            onionKey = snapshot.onionKey,
            ring = snapshot.ring?.let { ring ->
                StoredRing(
                    current = ring.current.toStored(),
                    previous = ring.previous?.toStored(),
                    records = ring.records.values.map { r ->
                        StoredRecord(
                            b64.encodeToString(r.identity.encoded()), r.label, r.platform,
                            b64.encodeToString(r.onionKey), r.revision, r.updatedAt, r.updatedBy, r.removed
                        )
                    }
                )
            }
        )
        return json.encodeToString(StoredState.serializer(), stored).encodeToByteArray()
    }
}

internal fun writePrivately(target: File, bytes: ByteArray) {
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, "." + target.name + ".tmp")
    tmp.delete()
    val path = tmp.toPath()
    runCatching {
        Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
    }.onFailure {
        tmp.createNewFile()
        tmp.setReadable(false, false); tmp.setReadable(true, true)
        tmp.setWritable(false, false); tmp.setWritable(true, true)
    }
    Files.write(path, bytes)
    runCatching {
        Files.move(path, target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }.onFailure {
        Files.move(path, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
