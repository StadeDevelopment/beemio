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
import dev.stade.beemio.crypto.zero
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

    fun decode(bytes: ByteArray, wrappingKey: ByteArray): LocalSnapshot {
        val stored = json.decodeFromString(StoredState.serializer(), bytes.decodeToString())
        val record = unb64.decode(stored.identity)
        val localIdentity = try {
            when (stored.version) {
                1 -> OpaqueLocalIdentity.migrate(record)
                2 -> OpaqueLocalIdentity.open(record, wrappingKey)
                else -> error("Unsupported Beemio state version")
            }
        } finally {
            record.zero()
        }
        try {
            return LocalSnapshot(
                identity = localIdentity,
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
        } catch (failure: Throwable) {
            localIdentity.wipe()
            throw failure
        }
    }

    private fun StoredKey.toKey() = RingKey(unb64.decode(key), generation, updatedAt, updatedBy)

    private fun RingKey.toStored() = StoredKey(b64.encodeToString(key), generation, updatedAt, updatedBy)

    fun encode(snapshot: LocalSnapshot, wrappingKey: ByteArray): ByteArray {
        val stored = StoredState(
            version = 2,
            identity = b64.encodeToString(snapshot.identity.sealOpaque(wrappingKey)),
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

@JvmOverloads
internal fun writePrivately(target: File, bytes: ByteArray, requireAtomic: Boolean = false) {
    val directory = checkNotNull(target.absoluteFile.parentFile).toPath()
    Files.createDirectories(directory)
    val path = if (Files.getFileAttributeView(directory, java.nio.file.attribute.PosixFileAttributeView::class.java) != null) {
        Files.createTempFile(directory, ".beemio-", ".tmp",
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
    } else {
        Files.createTempFile(directory, ".beemio-", ".tmp")
    }
    val tmp = path.toFile()
    try {
        tmp.outputStream().use {
            it.write(bytes)
            it.fd.sync()
        }
        try {
            Files.move(path, target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (error: java.nio.file.AtomicMoveNotSupportedException) {
            if (requireAtomic) throw error
            Files.move(path, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(path)
    }
}
