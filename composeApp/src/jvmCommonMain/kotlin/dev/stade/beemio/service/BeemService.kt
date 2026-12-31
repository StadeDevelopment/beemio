package dev.stade.beemio.service

import dev.stade.beemio.backgroundFailures
import dev.stade.beemio.core.DeviceLabel
import dev.stade.beemio.diag
import dev.stade.beemio.core.DeviceInfo
import dev.stade.beemio.core.HandshakeMode
import dev.stade.beemio.core.Identity
import dev.stade.beemio.core.OnionAddress
import dev.stade.beemio.core.PSK_LEN
import dev.stade.beemio.core.PairKind
import dev.stade.beemio.core.PairingInvite
import dev.stade.beemio.core.PairingResult
import dev.stade.beemio.core.PairingSession
import dev.stade.beemio.core.Peer
import dev.stade.beemio.core.PskCandidate
import dev.stade.beemio.core.BeamLink
import dev.stade.beemio.crypto.toBase32
import dev.stade.beemio.transport.InboundAcceptLimiter
import dev.stade.beemio.transport.PeerUnreachableException
import dev.stade.beemio.transport.BeamTransport
import dev.stade.beemio.transport.TorTransport
import dev.stade.beemio.transport.tor.EphemeralOnion
import dev.stade.beemio.ui.BeamOpenStatus
import dev.stade.beemio.ui.BeamPhase
import dev.stade.beemio.ui.BeamTtl
import dev.stade.beemio.ui.BeamUi
import java.util.Base64
import dev.stade.beemio.core.Ring
import dev.stade.beemio.core.SecureChannel
import dev.stade.beemio.crypto.platformCrypto
import dev.stade.beemio.crypto.platformPq
import dev.stade.beemio.crypto.toHex
import dev.stade.beemio.crypto.zero
import dev.stade.beemio.security.AppVault
import dev.stade.beemio.security.BiometricGate
import dev.stade.beemio.security.BiometricPromptText
import dev.stade.beemio.security.BiometricResult
import dev.stade.beemio.ui.BiometricNotice
import dev.stade.beemio.ui.PromptText
import dev.stade.beemio.security.DeviceKeyKind
import dev.stade.beemio.security.PinProblem
import dev.stade.beemio.security.PinRules
import dev.stade.beemio.security.UnlockResult
import dev.stade.beemio.transport.tor.OnionKeyStore
import dev.stade.beemio.ui.AutoLockOptions
import dev.stade.beemio.ui.KeyProtection
import dev.stade.beemio.ui.SecurityUi
import dev.stade.beemio.ui.UnlockError
import dev.stade.beemio.ui.VaultPhase
import kotlinx.coroutines.withContext
import dev.stade.beemio.transfer.FileNames
import dev.stade.beemio.transfer.OfferDecision
import dev.stade.beemio.transfer.OutgoingFile
import dev.stade.beemio.transfer.ReceiveOutcome
import dev.stade.beemio.transfer.SendOutcome
import dev.stade.beemio.transfer.TransferCancelledByUser
import dev.stade.beemio.transfer.userCancel
import dev.stade.beemio.transfer.RESUME_TTL_MS
import dev.stade.beemio.transfer.TransferReceiver
import dev.stade.beemio.transfer.TransferSender
import dev.stade.beemio.transfer.hashFile
import dev.stade.beemio.transfer.TextBeam
import dev.stade.beemio.transfer.ConnectionLostException
import dev.stade.beemio.transport.LanLink
import dev.stade.beemio.transport.Connection
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import dev.stade.beemio.update.PlatformInstaller
import dev.stade.beemio.update.ReleaseManifest
import dev.stade.beemio.update.UpdateRejected
import dev.stade.beemio.update.Updater
import dev.stade.beemio.update.platformInstaller
import dev.stade.beemio.ui.UpdatePhase
import dev.stade.beemio.ui.UpdateUi
import dev.stade.beemio.APP_VERSION
import dev.stade.beemio.ui.IncomingTextUi
import dev.stade.beemio.transfer.ResumeCache
import dev.stade.beemio.transfer.TransferParkedException
import dev.stade.beemio.transfer.TRANSFER_ID_LEN
import dev.stade.beemio.transport.ONION_VIRTUAL_PORT
import dev.stade.beemio.transport.TransportPlugin
import dev.stade.beemio.transport.TransportSettings
import dev.stade.beemio.ui.BeemController
import dev.stade.beemio.ui.BeemUiState
import dev.stade.beemio.ui.InviteUi
import dev.stade.beemio.ui.KeyValueStore
import dev.stade.beemio.ui.OfferFileUi
import dev.stade.beemio.ui.OfferUi
import dev.stade.beemio.ui.PairingPromptUi
import dev.stade.beemio.ui.PairingStatus
import dev.stade.beemio.ui.PeerUi
import dev.stade.beemio.ui.SelectedFileUi
import dev.stade.beemio.ui.TorPhase
import dev.stade.beemio.ui.TorUi
import dev.stade.beemio.ui.TransferDirection
import dev.stade.beemio.ui.TransferStatus
import dev.stade.beemio.ui.TransferUi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private const val SAVE_RETRY_MILLIS = 2_000L
private const val INVITE_TTL_SEC = 600L
private const val PROMPT_TIMEOUT_MS = 5 * 60_000L
private const val CLOCK_TOLERANCE_MS = 60_000L
private const val AUTO_LOCK_CHECK_MS = 15_000L
private const val AUTO_LOCK_MIN_CHECK_MS = 250L
private const val KV_AUTO_LOCK = "security.autoLockSeconds"
private const val KV_SCRAMBLED = "security.scrambledPad"
private const val RING_SYNC_INTERVAL_MS = 15 * 60_000L
private const val BEAM_LABEL = "Beam"
const val MAX_TEXT_CHARS = 16_000
private const val MAX_PENDING_TEXTS = 5
private const val KV_UPDATE_AUTO = "update.autoCheck"
private const val KV_LAN_BOOST = "network.lanBoost"
const val DETAIL_LAN = "lan"
private const val LAN_REPLY_TIMEOUT_MS = 30_000L
private const val LAN_CONNECT_TIMEOUT_MS = 2_500L
private const val LAN_ACCEPT_WINDOW_MS = 15_000L
private const val LAN_ACCEPT_ATTEMPTS = 4
private const val LAN_HELLO_TIMEOUT_MS = 10_000L
private const val KV_UPDATE_LAST = "update.lastCheck"
private const val UPDATE_INTERVAL_SEC = 24 * 3600L
private const val TEXT_REPLY_TIMEOUT_MS = 60_000L

internal fun isUpdateCheckDue(last: Long, now: Long): Boolean = now - last !in 0 until UPDATE_INTERVAL_SEC

private fun textPreview(text: String): String {
    val line = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: ""
    return "“" + (if (line.length > 60) line.take(60) + "…" else line) + "”"
}
private const val BEAM_MAX_ATTEMPTS = 3
private val FINISHED = setOf(TransferStatus.Done, TransferStatus.Declined, TransferStatus.Failed, TransferStatus.Cancelled)
private const val RESUME_MAX_ATTEMPTS = 8
private const val WIPE_WAIT_MS = 10_000L
private const val PARKED_ROW_WAIT_MS = 2_000L
private const val RESUME_WAIT_MS = 31 * 60_000L

private fun resumeDelayMs(attempt: Int): Long = minOf(60_000L, 5_000L shl (attempt - 1).coerceAtMost(4))

private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

internal fun clampX25519(key: ByteArray) {
    key[0] = (key[0].toInt() and 248).toByte()
    key[31] = (key[31].toInt() and 127 or 64).toByte()
}

class BeemService(
    private val dir: File,
    private val downloads: File,
    private val platform: String,
    override val defaultDeviceLabel: String,
    private val kv: KeyValueStore,
    private val vault: AppVault,
    private val biometric: BiometricGate,
    private val clock: () -> Long = System::currentTimeMillis,
    private val installer: PlatformInstaller = platformInstaller(),
    torFactory: (TransportSettings, OnionKeyStore) -> TransportPlugin
) : BeemController {

    private val crypto = platformCrypto()
    private val pq = platformPq()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + backgroundFailures)
    private val settings = TransportSettings(kv::read, kv::write)
    @Volatile private var onionKey: String? = null
    private val onionKeys = object : OnionKeyStore {
        override fun load(): String? = onionKey
        override fun save(key: String) {
            onionKey = key
            saveOrRetry()
        }
    }
    private val tor: TransportPlugin = torFactory(settings, onionKeys)
    private val received = platformReceivedFiles(downloads)
    private val incomingStore by lazy { DiskIncomingStore(crypto, received.root, File(dir, "incoming"), platform, received.publish) }
    private var autoLockJob: Job? = null
    private var saveRetry: Job? = null

    private val lock = Mutex()
    private val promptLock = Mutex()
    @Volatile private var identity: Identity? = null
    @Volatile private var label: String = ""
    private val peers = mutableListOf<Peer>()
    private val ring = RingManager(crypto)
    private val ringPeers = mutableListOf<Peer>()
    private val syncLock = Mutex()
    private val syncWanted = AtomicBoolean()
    private var ringLoop: Job? = null
    @Volatile private var lastSyncAt: Long? = null
    private val inboundLimiter = InboundAcceptLimiter { System.currentTimeMillis() }
    private var inviteJob: Job? = null
    private var pairJob: Job? = null
    private var openBeamJob: Job? = null
    private val invites = mutableMapOf<String, PairingInvite>()
    private val selected = mutableListOf<OutgoingFile>()
    private val jobs = java.util.concurrent.ConcurrentHashMap<Long, Job>()
    private val resumeCache = ResumeCache { System.currentTimeMillis() }
    private data class ParkedRow(val id: Long, val cacheKey: String)
    private class Withdrawal(val peerKey: String, val offer: ByteArray, val deadlineMs: Long) {
        @Volatile var job: Job? = null
    }
    private val resumeRows = java.util.concurrent.ConcurrentHashMap<String, ParkedRow>()
    private val withdrawals = java.util.concurrent.CopyOnWriteArrayList<Withdrawal>()
    private val ids = AtomicLong()
    private var torStarted = false
    private var pendingPairing: CompletableDeferred<Boolean>? = null
    private var pendingOffer: CompletableDeferred<Boolean>? = null

    private fun freshState() = BeemUiState(
        vault = if (vault.isSetUp()) VaultPhase.Locked else VaultPhase.NotSetUp,
        lockoutUntilMillis = vault.lockoutUntilMillis(),
        security = securityUi(),
        downloadDir = received.displayLocation,
        update = UpdateUi(autoCheck = installer.updatesItself && kv.read(KV_UPDATE_AUTO) == "1", offered = installer.updatesItself),
        lanBoost = kv.read(KV_LAN_BOOST) == "1",
        bridges = settings.torBridges()
    )

    private val _state = MutableStateFlow(freshState())
    override val state: StateFlow<BeemUiState> = _state.asStateFlow()

    init {
        for (legacy in listOf(File(dir, "identity.json"), File(dir, "tor/onion.key"))) shred(legacy)
        scope.launch {
            tor.info.collect { info ->
                val ready = info.running && tor.selfAddress() != null
                val ui = when {
                    info.failed -> TorUi(TorPhase.Failed, detail = info.message)
                    ready -> TorUi(TorPhase.Ready, 100)
                    info.bootstrapPercent != null -> TorUi(TorPhase.Bootstrapping, info.bootstrapPercent)
                    else -> TorUi(TorPhase.Starting, detail = info.message)
                }
                val wasReady = _state.value.tor.phase == TorPhase.Ready
                _state.update { it.copy(tor = ui) }
                if (ready && !wasReady && identity != null) onTorReady()
            }
        }
    }

    private fun now() = System.currentTimeMillis() / 1000

    private fun peerKey(p: Peer) = p.identity.fingerprint(crypto).toHex()

    private fun allPeers(): List<Peer> = synchronized(peers) { peers.toList() } + synchronized(ringPeers) { ringPeers.toList() }

    private fun refreshRingPeers() {
        val direct = synchronized(peers) {
            peers.filter { it.kind == PairKind.OwnDevice && ring.isRemoved(peerKey(it)) }.forEach { it.psk.zero() }
            peers.removeAll { it.kind == PairKind.OwnDevice && ring.isRemoved(peerKey(it)) }
            peers.replaceAll { p ->
                val known = ring.recordOf(peerKey(p)).takeIf { p.kind == PairKind.OwnDevice }
                if (known == null || known.label == p.label && known.platform == p.platform) p
                else Peer(p.identity, known.label, known.platform, p.kind, p.onionKey, p.psk, p.pairedAtEpochSec)
            }
            peers.map { peerKey(it) }.toSet()
        }
        val derived = ring.derivedPeers(direct)
        synchronized(ringPeers) {
            ringPeers.forEach { it.psk.zero() }
            ringPeers.clear()
            ringPeers += derived
        }
    }

    private fun securityUi() = SecurityUi(
        autoLockSeconds = kv.read(KV_AUTO_LOCK)?.toIntOrNull()?.takeIf { it in AutoLockOptions.ALL } ?: 300,
        scrambledPad = kv.read(KV_SCRAMBLED) == "1",
        hasDuressPin = vault.hasDuressPin(),
        keyProtection = when (vault.deviceKeyKind()) {
            DeviceKeyKind.AndroidKeystore -> KeyProtection.AndroidKeystore
            DeviceKeyKind.MacKeychain -> KeyProtection.MacKeychain
            DeviceKeyKind.WindowsDpapi -> KeyProtection.WindowsDpapi
            DeviceKeyKind.SecretService -> KeyProtection.SecretService
            DeviceKeyKind.File -> KeyProtection.File
            null -> null
        },
        biometricAvailable = biometric.isAvailable(),
        biometricEnabled = vault.hasBiometric() && biometric.hasSecret()
    )

    private val sessionGuard = Any()

    private fun publishIdentity(): Unit = synchronized(sessionGuard) {
        val id = identity ?: return
        val directKeys = synchronized(peers) { peers.map { peerKey(it) }.toSet() }
        val snapshot = allPeers()
        _state.update {
            it.copy(
                vault = VaultPhase.Unlocked,
                unlocking = false,
                unlockError = null,
                lockoutUntilMillis = 0,
                security = securityUi(),
                generating = false,
                beemId = id.public.beemId(crypto),
                deviceLabel = label,
                peers = snapshot.map { p ->
                    val key = peerKey(p)
                    PeerUi(key, p.label, p.identity.beemId(crypto), p.platform, p.kind, p.pairedAtEpochSec, viaRing = key !in directKeys)
                },
                ringSyncedAtEpochSec = lastSyncAt
            )
        }
    }

    private fun persist(): Unit = synchronized(sessionGuard) {
        val id = identity ?: return
        vault.withIdentityWrappingKey { wrapping ->
            val encoded = LocalState.encode(LocalSnapshot(id, label, synchronized(peers) { peers.toList() }, onionKey, ring.state), wrapping)
            try {
                vault.writeState(encoded)
            } finally {
                encoded.zero()
            }
        }
    }

    private fun saveOrRetry(): Unit = synchronized(sessionGuard) {
        saveRetry?.cancel()
        saveRetry = null
        val problem = runCatching { persist() }.exceptionOrNull()
        if (problem != null) {
            diag("storage: change not saved: ${problem::class.simpleName}")
            saveRetry = scope.launch {
                delay(SAVE_RETRY_MILLIS)
                synchronized(sessionGuard) { if (isActive) saveOrRetry() }
            }
        }
        _state.update { it.copy(hasUnsavedChanges = problem != null) }
    }

    override fun completeOnboarding(label: String, pin: String) {
        if (vault.isSetUp() || PinRules.check(pin) != null) return
        _state.update { it.copy(generating = true, unlockError = null) }
        scope.launch {
            val problem = lock.withLock {
                runCatching {
                    vault.setup(pin)
                    val fresh = OpaqueLocalIdentity.generate()
                    identity = fresh
                    this@BeemService.label = DeviceLabel.fit(label.trim()).ifEmpty { DeviceLabel.fit(defaultDeviceLabel) }
                    ring.start(fresh.public, null, this@BeemService.label, platform, null, now())
                    persist()
                    publishIdentity()
                }.exceptionOrNull()
            }
            if (problem != null) {
                diag("setup: failed: ${problem.message}")
                lock.withLock { wipeEverything() }
                _state.update { it.copy(unlockError = UnlockError.Storage) }
                return@launch
            }
            applyPendingShares()
            startTor()
            startAutoLock()
        }
    }

    override fun unlock(pin: String) {
        if (_state.value.unlocking) return
        _state.update { it.copy(unlocking = true, unlockError = null, biometricNotice = null) }
        scope.launch {
            lock.withLock { runCatching { vault.unlock(pin) }.fold({ handleUnlock(it) }, { storageFailed(it) }) }
            afterUnlock()
        }
    }

    override fun unlockWithBiometric(text: PromptText) {
        if (_state.value.unlocking || !biometric.isAvailable() || !vault.hasBiometric()) return
        if (vault.biometricNeedsPin()) {
            _state.update { it.copy(biometricNotice = BiometricNotice.PinRequired) }
            return
        }
        _state.update { it.copy(unlocking = true, unlockError = null, biometricNotice = null) }
        scope.launch {
            val r = withContext(Dispatchers.Main) { biometric.unlock(BiometricPromptText(text.title, text.subtitle, text.cancel)) }
            when (r) {
                is BiometricResult.Success -> {
                    lock.withLock {
                        val attempt = runCatching { vault.unlockWithBiometric(r.secret) }
                        r.secret.zero()
                        val result = attempt.getOrElse {
                            storageFailed(it)
                            return@launch
                        }
                        if (result == UnlockResult.BiometricRejected) {
                            vault.disableBiometric()
                            biometric.clear()
                            _state.update { it.copy(unlocking = false, biometricNotice = BiometricNotice.Invalidated, security = securityUi()) }
                        } else {
                            handleUnlock(result)
                        }
                    }
                    afterUnlock()
                }
                BiometricResult.Invalidated -> {
                    vault.disableBiometric()
                    _state.update { it.copy(unlocking = false, biometricNotice = BiometricNotice.Invalidated, security = securityUi()) }
                }
                is BiometricResult.Failed -> _state.update { it.copy(unlocking = false, biometricNotice = BiometricNotice.Failed) }
                BiometricResult.Cancelled, BiometricResult.Unavailable -> _state.update { it.copy(unlocking = false) }
            }
        }
    }

    override fun setBiometric(enabled: Boolean, text: PromptText) {
        scope.launch {
            if (!enabled) {
                vault.disableBiometric()
                biometric.clear()
            } else if (identity != null && biometric.isAvailable()) {
                val r = withContext(Dispatchers.Main) { biometric.enroll(BiometricPromptText(text.title, text.subtitle, text.cancel)) }
                if (r is BiometricResult.Success) {
                    val ok = try { lock.withLock { vault.enableBiometric(r.secret) } } finally { r.secret.zero() }
                    if (!ok) biometric.clear()
                }
            }
            _state.update { it.copy(security = securityUi(), biometricNotice = null) }
        }
    }

    private suspend fun afterUnlock() {
        if (identity != null) applyPendingShares()
        if (identity != null) startTor()
        if (identity != null && _state.value.tor.phase == TorPhase.Ready) onTorReady()
        startAutoLock()
    }

    private fun openSession(): Unit = synchronized(sessionGuard) {
        val restored = runCatching {
            vault.withIdentityWrappingKey { wrapping ->
                vault.readState()?.let { encoded ->
                    try {
                        LocalState.decode(encoded, wrapping)
                    } finally {
                        encoded.zero()
                    }
                }
            }
        }
        val snapshot = restored.getOrNull()
        if (restored.isFailure) {
            val problem = restored.exceptionOrNull()
            if (problem is java.io.IOException) return storageFailed(problem)
            vault.lock()
            _state.update { it.copy(unlocking = false, unlockError = UnlockError.Damaged) }
            return
        }
        if (snapshot != null) {
            identity = snapshot.identity
            label = DeviceLabel.fit(snapshot.label)
            synchronized(peers) { peers.clear(); peers += snapshot.peers }
            if (snapshot.onionKey != null) onionKey = snapshot.onionKey
        } else {
            identity = OpaqueLocalIdentity.generate()
            label = DeviceLabel.fit(defaultDeviceLabel)
        }
        val me = identity!!
        ring.start(me.public, snapshot?.ring, label, platform, onionKey(), now())
        refreshRingPeers()
        val unsaved = runCatching { persist() }.exceptionOrNull()
        if (unsaved != null) {
            me.wipe()
            identity = null
            if (unsaved is java.io.IOException) return storageFailed(unsaved)
            vault.lock()
            _state.update { it.copy(unlocking = false, unlockError = UnlockError.Damaged) }
            return
        }
        publishIdentity()
    }

    private fun storageFailed(problem: Throwable) {
        diag("unlock: storage failed: ${problem::class.simpleName}")
        vault.lock()
        _state.update { it.copy(unlocking = false, unlockError = UnlockError.Storage) }
    }

    private suspend fun handleUnlock(result: UnlockResult) {
        when (result) {
            UnlockResult.Success -> openSession()
            is UnlockResult.Wrong -> _state.update {
                it.copy(unlocking = false, unlockError = UnlockError.Wrong, lockoutUntilMillis = result.lockoutUntilMillis)
            }
            is UnlockResult.LockedOut -> _state.update {
                it.copy(unlocking = false, lockoutUntilMillis = result.untilMillis)
            }
            UnlockResult.DeviceKeyMissing -> _state.update {
                it.copy(unlocking = false, unlockError = UnlockError.DeviceKeyMissing)
            }
            UnlockResult.PinRequired -> _state.update {
                it.copy(unlocking = false, biometricNotice = BiometricNotice.PinRequired)
            }
            UnlockResult.BiometricRejected -> _state.update {
                it.copy(unlocking = false, biometricNotice = BiometricNotice.Invalidated)
            }
            UnlockResult.Duress -> wipeEverything()
            UnlockResult.NotSetUp -> _state.update { freshState() }
        }
    }

    override fun lockNow() {
        lockInternal()
    }

    private fun lockInternal(): Unit = synchronized(sessionGuard) {
        listOf(inviteJob, pairJob, openBeamJob).forEach { it?.cancel() }
        inviteJob = null; pairJob = null; openBeamJob = null
        if (beam != null) {
            beamJob?.cancel()
            closeBeam(BeamPhase.Cancelled, TransferStatus.Cancelled)
        }
        stopAutoLock()
        pendingPairing?.complete(false)
        pendingOffer?.complete(false)
        ringLoop?.cancel()
        ringLoop = null
        saveRetry?.cancel()
        saveRetry = null
        identity?.wipe()
        identity = null
        synchronized(peers) {
            peers.forEach { it.psk.zero() }
            peers.clear()
        }
        synchronized(ringPeers) {
            ringPeers.forEach { it.psk.zero() }
            ringPeers.clear()
        }
        ring.clear()
        lastSyncAt = null
        synchronized(invites) {
            invites.values.forEach { it.psk.zero() }
            invites.clear()
        }
        synchronized(selected) { selected.clear() }
        withdrawals.forEach { it.job?.cancel() }
        val abandoned = resumeRows.values.map { it.id }.toSet()
        resumeRows.clear()
        scope.launch { resumeCache.clear() }
        vault.lock()
        _state.update {
            it.copy(
                vault = if (vault.isSetUp()) VaultPhase.Locked else VaultPhase.NotSetUp,
                transfers = it.transfers.map { t ->
                    if (t.id in abandoned && t.status == TransferStatus.Resuming) t.copy(status = TransferStatus.Failed, detail = "") else t
                },
                sharedText = null,
                incomingTexts = emptyList(),
                unlocking = false,
                unlockError = null,
                beemId = "",
                deviceLabel = "",
                peers = emptyList(),
                selected = emptyList(),
                invite = null,
                pairingPrompt = null,
                pairingStatus = null,
                incomingOffer = null,
                ringSyncedAtEpochSec = null,
                removedFromRing = false,
                hasUnsavedChanges = false
            )
        }
    }

    override fun resetEverything() {
        scope.launch { lock.withLock { wipeEverything() } }
    }

    private suspend fun wipeEverything() {
        lockInternal()
        biometric.clear()
        vault.wipe()
        withdrawals.clear()
        val running = jobs.values.toList()
        running.forEach { it.cancel() }
        withTimeoutOrNull(WIPE_WAIT_MS) { running.joinAll() }
        resumeCache.clear()
        runCatching { tor.stop() }
        torStarted = false
        onionKey = null
        File(dir, "incoming").deleteRecursively()
        File(dir, "tor").deleteRecursively()
        _state.value = freshState()
    }

    override fun changePin(current: String, new: String, onResult: (PinProblem?) -> Unit) {
        scope.launch {
            val problem = reportingStorage { vault.changePin(current, new) }
            _state.update { it.copy(lockoutUntilMillis = vault.lockoutUntilMillis()) }
            withContext(Dispatchers.Main) { onResult(problem) }
        }
    }

    override fun setDuressPin(current: String, duress: String, onResult: (PinProblem?) -> Unit) {
        scope.launch {
            val problem = reportingStorage { vault.setDuressPin(current, duress) }
            _state.update { it.copy(security = securityUi(), lockoutUntilMillis = vault.lockoutUntilMillis()) }
            withContext(Dispatchers.Main) { onResult(problem) }
        }
    }

    private fun reportingStorage(change: () -> PinProblem?): PinProblem? = runCatching(change).getOrElse {
        diag("pin: storage failed: ${it::class.simpleName}")
        PinProblem.Storage
    }

    override fun clearDuressPin() {
        runCatching { vault.clearDuressPin() }.onFailure { diag("pin: storage failed: ${it::class.simpleName}") }
        _state.update { it.copy(security = securityUi()) }
    }

    override fun setAutoLock(seconds: Int) {
        kv.write(KV_AUTO_LOCK, seconds.toString())
        _state.update { it.copy(security = securityUi()) }
    }

    override fun setScrambledPad(enabled: Boolean) {
        kv.write(KV_SCRAMBLED, if (enabled) "1" else "0")
        _state.update { it.copy(security = securityUi()) }
    }

    private val autoLockGuard = Any()
    private var inBackground = false
    private var leftAtMs: Long? = null

    private fun autoLockDue(leftAt: Long): Boolean {
        val seconds = securityUi().autoLockSeconds
        if (seconds == AutoLockOptions.NEVER) return false
        val away = clock() - leftAt
        return away >= seconds * 1000L || away < -CLOCK_TOLERANCE_MS
    }

    override fun onBackground() {
        synchronized(autoLockGuard) { inBackground = true }
        startAutoLock()
    }

    private fun startAutoLock() {
        val leftAt = synchronized(autoLockGuard) {
            if (!inBackground || identity == null || leftAtMs != null) return
            clock().also { leftAtMs = it }
        }
        if (securityUi().autoLockSeconds == AutoLockOptions.IMMEDIATE && !busy()) return lockInternal()
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            while (!autoLockDue(leftAt) || busy()) {
                val left = leftAt + securityUi().autoLockSeconds.coerceAtLeast(0) * 1000L - clock()
                delay(left.coerceIn(AUTO_LOCK_MIN_CHECK_MS, AUTO_LOCK_CHECK_MS))
            }
            val stillAway = synchronized(autoLockGuard) { leftAtMs == leftAt }
            if (stillAway) lockInternal()
        }
        synchronized(autoLockGuard) {
            if (leftAtMs != leftAt) return
            autoLockJob?.cancel()
            autoLockJob = job
        }
        job.start()
    }

    private fun busy(): Boolean {
        val t = now()
        val liveCode = synchronized(invites) { invites.values.any { !it.isExpired(t) } }
        val pairing = _state.value.pairingPrompt != null || _state.value.pairingStatus == PairingStatus.Connecting
        return liveCode || pairing || jobs.isNotEmpty() || beam != null || _state.value.incomingOffer != null
    }

    override fun onForeground() {
        val leftAt = synchronized(autoLockGuard) {
            inBackground = false
            leftAtMs
        }
        if (leftAt != null && identity != null && autoLockDue(leftAt) && !busy()) return lockInternal()
        stopAutoLock()
    }

    private fun stopAutoLock() = synchronized(autoLockGuard) {
        leftAtMs = null
        autoLockJob?.cancel()
        autoLockJob = null
    }

    private fun shred(file: File) {
        if (!file.isFile) return
        runCatching { file.writeBytes(ByteArray(file.length().toInt())) }
        file.delete()
    }

    private fun startTor() {
        if (torStarted || identity == null) return
        torStarted = true
        scope.launch { tor.start { conn -> onInbound(conn) } }
    }

    private fun onionKey(): ByteArray? {
        val addr = tor.selfAddress() ?: return null
        val host = addr.removePrefix("tor://").substringBefore(':')
        return OnionAddress.toPublicKey(crypto, host)
    }

    private fun candidates(): List<PskCandidate> {
        val t = now()
        val out = ArrayList<PskCandidate>()
        synchronized(peers) {
            for (p in peers) out += PskCandidate(peerKey(p), HandshakeMode.Trusted, p.psk.copyOf(), p.identity)
        }
        synchronized(ringPeers) {
            for (p in ringPeers) {
                val key = peerKey(p)
                out += PskCandidate(key, HandshakeMode.Trusted, p.psk.copyOf(), p.identity)
                ring.previousPsk(key)?.let { out += PskCandidate(key, HandshakeMode.Trusted, it, p.identity) }
            }
        }
        beam?.takeIf { !it.used }?.let { b ->
            out += PskCandidate(b.id, HandshakeMode.Beam, b.psk.copyOf(), null, b.identity)
        }
        synchronized(invites) {
            invites.entries.removeAll { it.value.isExpired(t) }
            for ((ref, inv) in invites) out += PskCandidate(ref, HandshakeMode.Pairing, inv.psk.copyOf(), null)
        }
        return out
    }

    private suspend fun answerHandshake(conn: Connection, id: Identity, accepts: (PskCandidate) -> Boolean = { true }): SecureChannel? {
        var offered = emptyList<PskCandidate>()
        try {
            return SecureChannel.respond(conn, crypto, pq, id) { candidates().also { offered = it }.filter(accepts) }
        } finally {
            offered.forEach { it.psk.zero() }
        }
    }

    private suspend fun onInbound(conn: Connection) {
        val id = identity
        if (id == null) {
            diag("inbound: refused, app is locked")
            return conn.close()
        }
        if (!inboundLimiter.tryAcquire()) {
            diag("inbound: refused, too many handshakes in progress")
            return conn.close()
        }
        val attempt = try {
            runCatching { answerHandshake(conn, id) }
        } finally {
            inboundLimiter.release()
        }
        val channel = attempt.getOrNull()
        if (channel == null) {
            val codes = synchronized(invites) { invites.size }
            diag("inbound: no handshake (${attempt.exceptionOrNull()?.message ?: "no matching key"}; live pairing codes=$codes, peers=${allPeers().size}, beam=${beam != null})")
            return
        }
        diag("inbound: handshake ok, mode=${channel.mode}")
        try {
            when (channel.mode) {
                HandshakeMode.Pairing -> {
                    val invite = synchronized(invites) { invites.remove(channel.candidateRef) } ?: return
                    _state.update { it.copy(invite = null, pairingStatus = PairingStatus.Connecting) }
                    runPairing(channel, invite.kind, initiator = false)
                }
                HandshakeMode.Trusted -> {
                    val peer = allPeers().firstOrNull { peerKey(it) == channel.candidateRef } ?: return
                    val opening = withTimeoutOrNull(PROMPT_TIMEOUT_MS) { channel.receive() } ?: return
                    var active = channel
                    var first = opening
                    var viaLan = false
                    if (LanLink.isProbe(opening)) {
                        val (ch, msg) = answerLanProbe(channel, peer) ?: return
                        viaLan = ch !== channel
                        active = ch
                        first = msg
                    }
                    try {
                        if (Ring.isRingMessage(first)) {
                            if (peer.kind != PairKind.OwnDevice || !ring.isMember(peerKey(peer))) return
                            lock.withLock {
                                ring.state ?: return
                                ring.adopt(Ring.decode(crypto, first), now())
                                active.send(Ring.encode(ring.state!!))
                                afterRingChange()
                            }
                        } else if (TextBeam.isText(first)) {
                            receiveText(active, peer, first)
                        } else {
                            receiveFrom(active, peer, first, viaLan)
                        }
                    } finally {
                        if (viaLan) active.close()
                    }
                }
                HandshakeMode.Beam -> serveBeam(channel)
            }
        } finally {
            channel.close()
        }
    }

    override fun createInvite(kind: PairKind) {
        val live = synchronized(invites) { invites.values.firstOrNull { it.kind == kind && !it.isExpired(now() + 60) } }
        if (live != null) {
            _state.update { it.copy(invite = InviteUi(live.encode(), kind, live.expiresAtEpochSec), pairingStatus = null) }
            return
        }
        inviteJob?.cancel()
        inviteJob = scope.launch {
            _state.update { it.copy(invite = null, pairingStatus = null) }
            var key = onionKey()
            while (key == null) {
                if (identity == null) return@launch
                delay(500)
                key = onionKey()
            }
            val id = identity ?: return@launch
            val invite = PairingInvite(kind, id.public.fingerprint(crypto), crypto.randomBytes(PSK_LEN), key, now() + INVITE_TTL_SEC)
            synchronized(invites) {
                invites.values.forEach { it.psk.zero() }
                invites.clear()
                invites["invite-" + crypto.randomBytes(8).toHex()] = invite
            }
            _state.update { it.copy(invite = InviteUi(invite.encode(), kind, invite.expiresAtEpochSec)) }
            diag("pairing: code ready, valid for ${INVITE_TTL_SEC / 60} minutes")
        }
    }

    override fun dropInvite() {
        synchronized(invites) {
            invites.values.forEach { it.psk.zero() }
            invites.clear()
        }
        _state.update { it.copy(invite = null) }
    }

    override fun pairWithCode(code: String) {
        val invite = PairingInvite.decode(code)
        if (invite == null) {
            _state.update { it.copy(pairingStatus = PairingStatus.Failed("invalid")) }
            return
        }
        if (invite.isExpired(now())) {
            _state.update { it.copy(pairingStatus = PairingStatus.Failed("expired")) }
            return
        }
        val id = identity ?: return
        if (pairJob?.isActive == true) return
        _state.update { it.copy(pairingStatus = PairingStatus.Connecting) }
        pairJob = scope.launch {
            val failure = runCatching {
                val onion = OnionAddress.fromPublicKey(crypto, invite.onionKey)
                diag("pairing: dialing the other device over Tor")
                val started = System.currentTimeMillis()
                val conn = tor.connect("tor://$onion:$ONION_VIRTUAL_PORT") ?: error("the other device is not reachable over Tor")
                diag("pairing: Tor circuit open after ${(System.currentTimeMillis() - started) / 1000}s, starting handshake")
                val channel = SecureChannel.initiate(conn, crypto, pq, id, HandshakeMode.Pairing, invite.psk, invite.fingerprint)
                diag("pairing: handshake ok after ${(System.currentTimeMillis() - started) / 1000}s")
                try {
                    runPairing(channel, invite.kind, initiator = true)
                } finally {
                    channel.close()
                }
            }.exceptionOrNull()
            if (failure != null) {
                diag("pairing: failed: ${failure.message}")
                val reason = if (failure is PeerUnreachableException) "unreachable" else failure.message ?: "error"
                _state.update { it.copy(pairingPrompt = null, pairingStatus = PairingStatus.Failed(reason)) }
            }
        }
    }

    private suspend fun runPairing(channel: SecureChannel, kind: PairKind, initiator: Boolean) {
        val session = identity ?: return
        val myOnion = onionKey() ?: error("Tor is not ready")
        promptLock.withLock {
            val result = PairingSession(crypto).run(channel, kind, DeviceInfo(label, platform, myOnion), now()) { sas, peerLabel, peerId ->
                val answer = CompletableDeferred<Boolean>()
                pendingPairing = answer
                _state.update { it.copy(pairingPrompt = PairingPromptUi(sas, peerLabel, peerId)) }
                try {
                    withTimeoutOrNull(PROMPT_TIMEOUT_MS) { answer.await() } ?: false
                } finally {
                    pendingPairing = null
                    _state.update { it.copy(pairingPrompt = null) }
                }
            }
            val status = when (result) {
                is PairingResult.Paired -> {
                    val fp = peerKey(result.peer)
                    if (ring.isRemoved(fp)) {
                        result.peer.psk.zero()
                        PairingStatus.Failed("removed")
                    } else {
                        lock.withLock {
                            check(identity === session) { "locked while pairing" }
                            synchronized(peers) {
                                peers.removeAll { it.identity.sameAs(crypto, result.peer.identity) }
                                peers += result.peer
                            }
                            if (kind == PairKind.OwnDevice) {
                                runCatching {
                                    if (initiator) {
                                        ring.adopt(Ring.exchangeAsInitiator(channel, crypto, ring.state!!, ring.fingerprintOf(identity!!.public), now()), now())
                                    } else {
                                        val first = withTimeoutOrNull(60_000) { channel.receive() } ?: error("no ring state")
                                        Ring.exchangeAsResponder(channel, crypto, first, ring.state!!, ring.fingerprintOf(identity!!.public), now())
                                            .let { ring.adopt(it, now()) }
                                    }
                                    lastSyncAt = now()
                                }
                            }
                            afterRingChange()
                        }
                        if (kind == PairKind.OwnDevice) scope.launch { syncRing() }
                        PairingStatus.Paired(result.peer.label)
                    }
                }
                PairingResult.Declined, PairingResult.PeerDeclined -> PairingStatus.Failed("declined")
                PairingResult.TimedOut -> PairingStatus.Failed("timed out")
            }
            _state.update { it.copy(pairingStatus = status) }
        }
    }

    override fun answerPairing(match: Boolean) {
        pendingPairing?.complete(match)
    }

    override fun clearPairingStatus() {
        _state.update { it.copy(pairingStatus = null) }
    }

    override fun removePeer(key: String) {
        scope.launch {
            val ownDevice = allPeers().firstOrNull { peerKey(it) == key }?.kind == PairKind.OwnDevice
            lock.withLock {
                synchronized(peers) {
                    peers.filter { peerKey(it) == key }.forEach { it.psk.zero() }
                    peers.removeAll { peerKey(it) == key }
                }
                if (ownDevice) ring.remove(key, now())
                afterRingChange()
            }
            if (ownDevice) syncRing()
        }
    }

    override fun renameDevice(label: String) {
        val clean = DeviceLabel.fit(label.trim())
        if (clean.isEmpty()) return
        scope.launch {
            lock.withLock {
                this@BeemService.label = clean
                ring.updateSelf(identity?.public ?: return@withLock, clean, platform, onionKey(), now())
                saveOrRetry()
                publishIdentity()
            }
            syncRing()
        }
    }

    override fun syncNow() {
        scope.launch { syncRing() }
    }

    private fun afterRingChange() {
        val id = identity ?: return
        if (ring.selfRemoved()) {
            synchronized(peers) {
                peers.filter { it.kind == PairKind.OwnDevice }.forEach { it.psk.zero() }
                peers.removeAll { it.kind == PairKind.OwnDevice }
            }
            ring.start(id.public, null, label, platform, onionKey(), now())
            _state.update { it.copy(removedFromRing = true) }
        }
        refreshRingPeers()
        saveOrRetry()
        publishIdentity()
    }

    private suspend fun onTorReady() {
        maybeAutoCheck()
        lock.withLock {
            val id = identity ?: return
            if (ring.updateSelf(id.public, label, platform, onionKey(), now())) saveOrRetry()
        }
        withdrawals.forEach { deliver(it) }
        ringLoop?.cancel()
        ringLoop = scope.launch {
            while (true) {
                syncRing()
                delay(RING_SYNC_INTERVAL_MS)
            }
        }
    }

    private fun trustedSecrets(key: String): List<ByteArray> {
        synchronized(peers) { peers.firstOrNull { peerKey(it) == key }?.psk?.copyOf() }?.let { return listOf(it) }
        val derived = synchronized(ringPeers) { ringPeers.firstOrNull { peerKey(it) == key }?.psk?.copyOf() } ?: return emptyList()
        return listOfNotNull(derived, ring.previousPsk(key))
    }

    private suspend fun dialTrusted(known: Peer): SecureChannel {
        val key = peerKey(known)
        val peer = allPeers().firstOrNull { peerKey(it) == key } ?: error("not paired or locked")
        val onion = OnionAddress.fromPublicKey(crypto, peer.onionKey)
        return handshakeTrusted(peer) { tor.connect("tor://$onion:$ONION_VIRTUAL_PORT") ?: error("unreachable") }
    }

    private suspend fun handshakeTrusted(peer: Peer, open: suspend () -> Connection): SecureChannel {
        val id = identity ?: error("locked")
        val key = peerKey(peer)
        val psks = trustedSecrets(key)
        try {
            var failure: Throwable? = null
            for (psk in psks) {
                val conn = open()
                val attempt = runCatching {
                    SecureChannel.initiate(conn, crypto, pq, id, HandshakeMode.Trusted, psk, peer.identity.fingerprint(crypto))
                }
                attempt.getOrNull()?.let { return it }
                runCatching { conn.close() }
                failure = attempt.exceptionOrNull()
            }
            throw failure ?: IllegalStateException("not paired or locked")
        } finally {
            psks.forEach { it.zero() }
        }
    }

    private class DataChannel(val channel: SecureChannel, val lan: Boolean)

    private suspend fun dialForData(peer: Peer): DataChannel {
        val ch = dialTrusted(peer)
        if (!lanBoost()) return DataChannel(ch, false)
        try {
            ch.send(LanLink.probe)
            val reply = withTimeoutOrNull(LAN_REPLY_TIMEOUT_MS) { ch.receive() } ?: throw ConnectionLostException("no reply to the LAN probe")
            val offer = LanLink.decodeOffer(reply) ?: return DataChannel(ch, false)
            for (address in offer.addresses) {
                val lan = runCatching {
                    handshakeTrusted(peer) { LanLink.connect(address, offer.port, LAN_CONNECT_TIMEOUT_MS) ?: error("no route") }
                }.getOrNull() ?: continue
                diag("lan: connected to ${peer.label} directly")
                runCatching { ch.send(LanLink.used) }
                ch.close()
                return DataChannel(lan, true)
            }
            diag("lan: ${peer.label} is not reachable on this network, staying on Tor")
            return DataChannel(ch, false)
        } catch (e: Throwable) {
            ch.close()
            throw e
        }
    }

    private suspend fun answerLanProbe(torChannel: SecureChannel, peer: Peer): Pair<SecureChannel, ByteArray>? {
        val addresses = if (lanBoost()) LanLink.localAddresses() else emptyList()
        val server = if (addresses.isNotEmpty()) runCatching { LanLink.listen() }.getOrNull() else null
        if (server == null) {
            torChannel.send(LanLink.none)
            val next = withTimeoutOrNull(PROMPT_TIMEOUT_MS) { torChannel.receive() } ?: return null
            return torChannel to next
        }
        try {
            torChannel.send(LanLink.encodeOffer(LanLink.portOf(server), addresses))
            return coroutineScope {
                val viaLan = async { acceptLan(server, peer) }
                val next = withTimeoutOrNull(PROMPT_TIMEOUT_MS) { torChannel.receive() }
                when {
                    next == null -> { viaLan.cancel(); null }
                    LanLink.isUsed(next) -> {
                        val lan = withTimeoutOrNull(LAN_ACCEPT_WINDOW_MS) { viaLan.await() }
                        viaLan.cancel()
                        torChannel.close()
                        val first = lan?.let { withTimeoutOrNull(PROMPT_TIMEOUT_MS) { it.receive() } }
                        if (lan == null || first == null) { lan?.close(); null } else lan to first
                    }
                    else -> { viaLan.cancel(); torChannel to next }
                }
            }
        } finally {
            runCatching { server.close() }
        }
    }

    private suspend fun acceptLan(server: io.ktor.network.sockets.ServerSocket, peer: Peer): SecureChannel? {
        val id = identity ?: return null
        val key = peerKey(peer)
        val deadline = System.currentTimeMillis() + LAN_ACCEPT_WINDOW_MS
        repeat(LAN_ACCEPT_ATTEMPTS) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return null
            val conn = withTimeoutOrNull(left) { LanLink.accept(server) } ?: return null
            val ch = runCatching {
                withTimeoutOrNull(LAN_HELLO_TIMEOUT_MS) {
                    answerHandshake(conn, id) { it.ref == key }
                }
            }.getOrNull()
            if (ch != null && ch.candidateRef == key) {
                diag("lan: ${peer.label} connected directly")
                return ch
            }
            runCatching { conn.close() }
        }
        return null
    }

    private fun lanBoost(): Boolean = kv.read(KV_LAN_BOOST) == "1"

    override fun setLanBoost(enabled: Boolean) {
        kv.write(KV_LAN_BOOST, if (enabled) "1" else "0")
        _state.update { it.copy(lanBoost = enabled) }
    }

    private suspend fun syncRing() {
        if (identity == null || _state.value.tor.phase != TorPhase.Ready) return
        syncWanted.set(true)
        while (syncWanted.get()) {
            if (!syncLock.tryLock()) return
            try {
                if (syncWanted.getAndSet(false)) exchangeRingWithOwnDevices()
            } finally {
                syncLock.unlock()
            }
        }
    }

    private suspend fun exchangeRingWithOwnDevices() {
        val targets = allPeers().filter {
            it.kind == PairKind.OwnDevice && !it.onionKey.contentEquals(NO_ONION) && ring.isMember(peerKey(it))
        }
        var any = false
        for (peer in targets) {
            val ok = runCatching {
                val channel = dialTrusted(peer)
                try {
                    val local = lock.withLock { ring.state } ?: return
                    val self = ring.fingerprintOf(identity?.public ?: return)
                    val merged = Ring.exchangeAsInitiator(channel, crypto, local, self, now())
                    lock.withLock {
                        if (ring.state == null) return
                        ring.adopt(merged, now())
                        afterRingChange()
                    }
                } finally {
                    channel.close()
                }
            }.isSuccess
            any = any || ok
        }
        if (any) {
            lastSyncAt = now()
            publishIdentity()
        }
    }

    private val pendingShares = mutableListOf<OutgoingFile>()

    override fun addSharedFiles(files: List<OutgoingFile>) {
        if (files.isEmpty()) return
        if (identity == null) {
            synchronized(pendingShares) { pendingShares += files }
        } else {
            addFiles(files)
        }
        _state.update { it.copy(shareSerial = it.shareSerial + 1) }
    }

    override fun shareText(text: String) {
        val clean = text.take(MAX_TEXT_CHARS)
        if (clean.isBlank()) return
        _state.update { it.copy(sharedText = clean, shareSerial = it.shareSerial + 1) }
    }

    override fun clearSharedText() {
        _state.update { it.copy(sharedText = null) }
    }

    override fun updateText(text: String) {
        _state.update { it.copy(sharedText = text.take(MAX_TEXT_CHARS)) }
    }

    private val updater by lazy {
        Updater(crypto, pq, { (tor as? TorTransport)?.socksProxyAddress() }, installer, dir, APP_VERSION)
    }
    @Volatile private var availableRelease: ReleaseManifest? = null
    @Volatile private var updateJob: Job? = null

    internal fun torSocks(): Pair<String, Int>? = (tor as? TorTransport)?.socksProxyAddress()

    private fun setUpdatePhase(phase: UpdatePhase) {
        _state.update { it.copy(update = it.update.copy(phase = phase)) }
    }

    override fun checkForUpdate() = runUpdateCheck(quiet = false)

    private fun runUpdateCheck(quiet: Boolean) {
        if (!installer.updatesItself || updateJob?.isActive == true) return
        updateJob = scope.launch {
            if (!quiet) setUpdatePhase(UpdatePhase.Checking)
            try {
                val release = updater.check()
                kv.write(KV_UPDATE_LAST, now().toString())
                availableRelease = release
                when {
                    release != null -> setUpdatePhase(UpdatePhase.Available(release.version, updater.assetFor(release) != null))
                    !quiet -> setUpdatePhase(UpdatePhase.UpToDate)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                diag("update: check failed: ${e.message}")
                if (!quiet || e is UpdateRejected && e.message == "signature") setUpdatePhase(UpdatePhase.Failed(untrusted(e)))
            }
        }
    }

    private fun untrusted(e: Throwable) = e is UpdateRejected && e.message in setOf("signature", "manifest", "hash", "size")

    override fun installUpdate() {
        val release = availableRelease ?: return
        if (updateJob?.isActive == true) return
        updateJob = scope.launch {
            setUpdatePhase(UpdatePhase.Downloading(release.version, 0f))
            try {
                val file = updater.download(release) { p -> setUpdatePhase(UpdatePhase.Downloading(release.version, p)) }
                setUpdatePhase(UpdatePhase.Installing)
                if (!updater.install(file)) setUpdatePhase(UpdatePhase.Failed(false))
            } catch (e: kotlinx.coroutines.CancellationException) {
                setUpdatePhase(UpdatePhase.Available(release.version, true))
                throw e
            } catch (e: Throwable) {
                diag("update: download failed: ${e.message}")
                setUpdatePhase(UpdatePhase.Failed(untrusted(e)))
            }
        }
    }

    override fun setAutoUpdateCheck(enabled: Boolean) {
        if (!installer.updatesItself) return
        kv.write(KV_UPDATE_AUTO, if (enabled) "1" else "0")
        _state.update { it.copy(update = it.update.copy(autoCheck = enabled)) }
        if (enabled && _state.value.tor.phase == TorPhase.Ready) maybeAutoCheck()
    }

    private fun maybeAutoCheck() {
        if (kv.read(KV_UPDATE_AUTO) != "1") return
        val last = kv.read(KV_UPDATE_LAST)?.toLongOrNull() ?: 0L
        if (isUpdateCheckDue(last, now())) runUpdateCheck(quiet = true)
    }

    override fun dismissIncomingText(id: Long) {
        _state.update { s -> s.copy(incomingTexts = s.incomingTexts.filterNot { it.id == id }) }
    }

    override fun sendText(peerKey: String) {
        val text = _state.value.sharedText?.takeIf { it.isNotBlank() } ?: return
        val peer = allPeers().firstOrNull { peerKey(it) == peerKey } ?: return
        _state.update { it.copy(sharedText = null) }
        val tid = ids.incrementAndGet()
        val bytes = text.encodeToByteArray().size.toLong()
        upsertTransfer(
            TransferUi(tid, TransferDirection.Outgoing, peer.label, 1, bytes, 0, TransferStatus.Waiting, textPreview(text))
        )
        launchTransfer(tid) {
            var channel: SecureChannel? = null
            try {
                val ch = dialForData(peer).channel
                channel = ch
                ch.send(TextBeam.encode(text))
                val reply = withTimeoutOrNull(TEXT_REPLY_TIMEOUT_MS) { ch.receive() }
                updateTransfer(tid) {
                    if (TextBeam.isReceipt(reply)) it.copy(status = TransferStatus.Done, bytesDone = bytes)
                    else it.copy(status = TransferStatus.Failed)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                updateTransfer(tid) { it.copy(status = TransferStatus.Cancelled) }
                throw e
            } catch (e: Throwable) {
                val detail = if (e is PeerUnreachableException) "unreachable" else e.message ?: ""
                updateTransfer(tid) { it.copy(status = TransferStatus.Failed, detail = detail) }
            } finally {
                channel?.close()
                jobs.remove(tid)
            }
        }
    }

    private suspend fun receiveText(channel: SecureChannel, peer: Peer, first: ByteArray) {
        val text = TextBeam.decode(first).take(MAX_TEXT_CHARS)
        if (text.isBlank()) return
        channel.send(TextBeam.received)
        val tid = ids.incrementAndGet()
        val bytes = text.encodeToByteArray().size.toLong()
        upsertTransfer(
            TransferUi(tid, TransferDirection.Incoming, peer.label, 1, bytes, bytes,
                TransferStatus.Done, textPreview(text))
        )
        _state.update { s ->
            s.copy(incomingTexts = (s.incomingTexts + IncomingTextUi(tid, peer.label, text)).takeLast(MAX_PENDING_TEXTS))
        }
    }

    private fun applyPendingShares() {
        val files = synchronized(pendingShares) { pendingShares.toList().also { pendingShares.clear() } }
        if (files.isNotEmpty()) {
            addFiles(files)
            _state.update { it.copy(shareSerial = it.shareSerial + 1) }
        }
    }

    override fun addFiles(files: List<OutgoingFile>) {
        synchronized(selected) {
            val known = selected.map { it.path to it.size }.toSet()
            selected += files.filter { (it.path to it.size) !in known }
        }
        publishSelection()
    }

    override fun removeFile(index: Int) {
        synchronized(selected) { if (index in selected.indices) selected.removeAt(index) }
        publishSelection()
    }

    override fun clearFiles() {
        synchronized(selected) { selected.clear() }
        publishSelection()
    }

    private fun publishSelection() {
        val ui = synchronized(selected) {
            selected.map { SelectedFileUi(it.path, it.size, FileNames.isRisky(it.path)) }
        }
        _state.update { it.copy(selected = ui) }
    }

    private fun launchTransfer(id: Long, transfer: suspend CoroutineScope.() -> Unit) {
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY, block = transfer)
        jobs[id] = job
        job.start()
    }

    private fun upsertTransfer(t: TransferUi) {
        _state.update { s ->
            val others = s.transfers.filterNot { it.id == t.id }
            s.copy(transfers = (listOf(t) + others).sortedByDescending { it.id })
        }
    }

    private fun updateTransfer(id: Long, change: (TransferUi) -> TransferUi) {
        _state.update { s -> s.copy(transfers = s.transfers.map { if (it.id == id) change(it) else it }) }
    }

    private class ActiveBeam(
        val id: String,
        val identity: Identity,
        val psk: ByteArray,
        val files: List<OutgoingFile>,
        val hashes: List<ByteArray>,
        val service: EphemeralOnion,
        val tid: Long
    ) {
        @Volatile var used = false
        @Volatile var attempts = 0
        @Volatile var code: String = ""
        @Volatile var sending: Job? = null
    }

    @Volatile private var beam: ActiveBeam? = null
    private var beamJob: Job? = null

    override fun createBeam(ttlSeconds: Long) {
        val torT = tor as? BeamTransport ?: return
        if (identity == null || beam != null || _state.value.beam?.phase in setOf(BeamPhase.Preparing, BeamPhase.Ready, BeamPhase.Sending)) return
        if (_state.value.tor.phase != TorPhase.Ready) return
        val ttl = ttlSeconds.takeIf { it in BeamTtl.OPTIONS } ?: BeamTtl.DEFAULT
        val files = synchronized(selected) { selected.toList().also { selected.clear() } }
        publishSelection()
        if (files.isEmpty()) return
        val expires = now() + ttl
        val total = files.sumOf { it.size }
        val tid = ids.incrementAndGet()
        upsertTransfer(TransferUi(tid, TransferDirection.Outgoing, BEAM_LABEL, files.size, total, 0, TransferStatus.Waiting, files.first().path))
        _state.update { it.copy(beam = BeamUi(null, expires, BeamPhase.Preparing, files.size, total)) }
        beamJob = scope.launch {
            var service: EphemeralOnion? = null
            try {
                val hashes = files.map { hashFile(crypto, it) }
                val auth = crypto.generateAgreementKeyPair()
                clampX25519(auth.privateKey)
                service = torT.openBeamService(auth.publicKey.toBase32())
                val onion = OnionAddress.toPublicKey(crypto, service.serviceId + ".onion") ?: error("Tor returned an invalid service id")
                val ephemeral = OpaqueLocalIdentity.generate()
                val psk = crypto.randomBytes(PSK_LEN)
                val link = BeamLink(onion, auth.privateKey, psk, ephemeral.public.fingerprint(crypto), expires)
                val code = link.encode()
                auth.privateKey.zero()
                beam = ActiveBeam("beam-" + crypto.randomBytes(8).toHex(), ephemeral, psk, files, hashes, service, tid).also { it.code = code }
                service = null
                _state.update { it.copy(beam = BeamUi(code, expires, BeamPhase.Ready, files.size, total)) }
                delay((expires - now()).coerceAtLeast(0) * 1000)
                if (beam?.used == false) closeBeam(BeamPhase.Expired, TransferStatus.Cancelled)
            } catch (e: kotlinx.coroutines.CancellationException) {
                service?.close()
                throw e
            } catch (e: Throwable) {
                service?.close()
                closeBeam(BeamPhase.Failed, TransferStatus.Failed, e.message ?: "")
            }
        }
    }

    private fun closeBeam(phase: BeamPhase, status: TransferStatus, detail: String = "") {
        val b = beam
        beam = null
        val tid = b?.tid
        if (b != null) {
            b.sending?.cancel(TransferCancelledByUser())
            runCatching { b.service.close() }
            b.psk.zero()
            b.identity.wipe()
        }
        _state.update { s ->
            s.copy(
                beam = s.beam?.copy(code = null, phase = phase, detail = detail),
                transfers = s.transfers.map { t ->
                    if (t.id == tid && t.status != TransferStatus.Done && t.status != TransferStatus.Declined) t.copy(status = status, detail = detail) else t
                }
            )
        }
    }

    override fun cancelBeam() {
        beamJob?.cancel()
        beamJob = null
        closeBeam(BeamPhase.Cancelled, TransferStatus.Cancelled)
    }

    override fun dismissBeam() {
        if (beam == null) _state.update { it.copy(beam = null) }
    }

    private suspend fun serveBeam(channel: SecureChannel) {
        val b = beam?.takeIf { it.id == channel.candidateRef && !it.used } ?: return
        b.used = true
        _state.update { s -> s.copy(beam = s.beam?.copy(code = null, phase = BeamPhase.Sending)) }
        val outcome = runCatching {
            coroutineScope {
                val sending = async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    TransferSender(crypto).send(channel, b.files, b.hashes) { p ->
                        if (beam === b) updateTransfer(b.tid) { it.copy(status = TransferStatus.Transferring, bytesDone = p.bytesDone, totalBytes = p.totalBytes) }
                    }
                }
                b.sending = sending
                if (beam === b) sending.await() else throw TransferCancelledByUser().also { sending.cancel(it) }
            }
        }
        currentCoroutineContext().ensureActive()
        if (beam !== b) return
        val result = outcome.getOrNull()
        when {
            result is SendOutcome.Completed && result.failed.isEmpty() -> {
                updateTransfer(b.tid) { it.copy(status = TransferStatus.Done, bytesDone = it.totalBytes, detail = "") }
                closeBeam(BeamPhase.Done, TransferStatus.Done)
            }
            result is SendOutcome.Declined -> {
                updateTransfer(b.tid) { it.copy(status = TransferStatus.Declined) }
                closeBeam(BeamPhase.Done, TransferStatus.Declined)
            }
            else -> {
                val reason = outcome.exceptionOrNull()?.message ?: "transfer did not complete"
                val nothingSaved = result !is SendOutcome.Completed || result.delivered.isEmpty()
                b.attempts++
                if (nothingSaved && b.attempts < BEAM_MAX_ATTEMPTS && beam === b && _state.value.beam?.expiresAtEpochSec?.let { it > now() } == true) {
                    diag("beam: attempt ${b.attempts} failed ($reason); the link stays open for another try")
                    b.used = false
                    updateTransfer(b.tid) { it.copy(status = TransferStatus.Waiting, bytesDone = 0, detail = "retry") }
                    _state.update { s -> s.copy(beam = s.beam?.copy(code = b.code, phase = BeamPhase.Ready, detail = "retry")) }
                    return
                }
                diag("beam: giving up after ${b.attempts} attempts ($reason)")
                closeBeam(BeamPhase.Failed, TransferStatus.Failed, reason)
            }
        }
        beamJob?.cancel()
    }

    override fun openBeam(code: String) {
        val torT = tor as? BeamTransport ?: return
        val link = BeamLink.decode(code)
        if (link == null) {
            _state.update { it.copy(beamOpen = BeamOpenStatus.Failed("invalid")) }
            return
        }
        if (link.isExpired(now())) {
            _state.update { it.copy(beamOpen = BeamOpenStatus.Failed("expired")) }
            return
        }
        if (identity == null || openBeamJob?.isActive == true) return
        _state.update { it.copy(beamOpen = BeamOpenStatus.Connecting) }
        openBeamJob = scope.launch {
            val host = OnionAddress.fromPublicKey(crypto, link.onionKey)
            val sid = host.removeSuffix(".onion")
            val me = OpaqueLocalIdentity.generate()
            var channel: SecureChannel? = null
            try {
                val authKey = Base64.getEncoder().encodeToString(link.clientAuthKey)
                torT.addClientAuth(sid, authKey)
                val conn = torT.connect("tor://$host:$ONION_VIRTUAL_PORT") { torT.addClientAuth(sid, authKey) }
                    ?: error("the sender is not reachable over Tor")
                val ch = SecureChannel.initiate(conn, crypto, pq, me, HandshakeMode.Beam, link.psk, link.senderFingerprint)
                channel = ch
                _state.update { it.copy(beamOpen = BeamOpenStatus.Connected) }
                receiveOver(ch, BEAM_LABEL, ch.peer.beemId(crypto), first = null)
                _state.update { it.copy(beamOpen = null) }
            } catch (e: Throwable) {
                val reason = if (e is PeerUnreachableException) "unreachable" else e.message ?: "error"
                _state.update { it.copy(beamOpen = BeamOpenStatus.Failed(reason)) }
            } finally {
                channel?.close()
                runCatching { torT.removeClientAuth(sid) }
                link.clientAuthKey.zero()
                link.psk.zero()
                me.wipe()
            }
        }
    }

    override fun clearBeamOpen() {
        _state.update { it.copy(beamOpen = null) }
    }

    override fun send(peerKey: String) {
        val id = identity ?: return
        val peer = allPeers().firstOrNull { peerKey(it) == peerKey } ?: return
        val files = synchronized(selected) { selected.toList().also { selected.clear() } }
        publishSelection()
        if (files.isEmpty()) return
        val tid = ids.incrementAndGet()
        upsertTransfer(
            TransferUi(tid, TransferDirection.Outgoing, peer.label, files.size, files.sumOf { it.size }, 0,
                TransferStatus.Waiting, files.first().path)
        )
        launchTransfer(tid) {
            val transferId = crypto.randomBytes(TRANSFER_ID_LEN)
            var hashes = emptyList<ByteArray>()
            var receiverHoldsPart = false
            var lastContactMs = 0L
            try {
                hashes = files.map { hashFile(crypto, it) }
                var attempt = 0
                var resumable = false
                while (true) {
                    attempt++
                    var channel: SecureChannel? = null
                    val outcome = try {
                        val data = dialForData(peer)
                        val ch = data.channel
                        channel = ch
                        val via = if (data.lan) DETAIL_LAN else ""
                        TransferSender(crypto).send(ch, files, hashes, transferId = transferId) { p ->
                            receiverHoldsPart = true
                            lastContactMs = System.currentTimeMillis()
                            updateTransfer(tid) { it.copy(status = TransferStatus.Transferring, bytesDone = p.bytesDone, totalBytes = p.totalBytes, detail = via) }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (!resumable || attempt >= RESUME_MAX_ATTEMPTS) throw e
                        diag("send: resume attempt $attempt failed: ${e.message}")
                        null
                    } finally {
                        channel?.close()
                    }
                    if (outcome is SendOutcome.Interrupted || outcome == null) {
                        if (outcome is SendOutcome.Interrupted) resumable = true
                        if (attempt >= RESUME_MAX_ATTEMPTS) {
                            updateTransfer(tid) { it.copy(status = TransferStatus.Failed, detail = "") }
                            break
                        }
                        updateTransfer(tid) { it.copy(status = TransferStatus.Resuming) }
                        delay(resumeDelayMs(attempt))
                        continue
                    }
                    updateTransfer(tid) {
                        when (outcome) {
                            is SendOutcome.Completed -> it.copy(
                                status = if (outcome.failed.isEmpty()) TransferStatus.Done else TransferStatus.Failed,
                                bytesDone = it.totalBytes
                            )
                            is SendOutcome.Declined -> it.copy(status = TransferStatus.Declined)
                            is SendOutcome.Cancelled -> it.copy(status = TransferStatus.Cancelled)
                            is SendOutcome.Interrupted -> it
                        }
                    }
                    break
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                updateTransfer(tid) { it.copy(status = TransferStatus.Cancelled) }
                if (receiverHoldsPart && e.userCancel()?.announced == false) {
                    val offer = TransferSender(crypto).offerBytes(files, hashes, "", transferId)
                    val withdrawal = Withdrawal(peerKey, offer, lastContactMs + RESUME_TTL_MS)
                    withdrawals += withdrawal
                    deliver(withdrawal)
                }
                throw e
            } catch (e: Throwable) {
                diag("send: failed: ${e.message}")
                val detail = if (e is PeerUnreachableException) "unreachable" else e.message ?: ""
                updateTransfer(tid) { it.copy(status = TransferStatus.Failed, detail = detail) }
            } finally {
                jobs.remove(tid)
            }
        }
    }

    private fun deliver(withdrawal: Withdrawal) = synchronized(withdrawal) {
        if (identity == null || withdrawal.job?.isActive == true) return@synchronized
        withdrawal.job = scope.launch {
            var attempt = 0
            while (System.currentTimeMillis() < withdrawal.deadlineMs) {
                val peer = allPeers().firstOrNull { peerKey(it) == withdrawal.peerKey }
                    ?: if (identity == null) return@launch else break
                val delivered = runCatching {
                    val channel = dialTrusted(peer)
                    try {
                        TransferSender(crypto).withdraw(channel, withdrawal.offer)
                    } finally {
                        channel.close()
                    }
                }.isSuccess
                ensureActive()
                if (delivered) break
                delay(resumeDelayMs(++attempt))
            }
            withdrawals -= withdrawal
        }
    }

    private suspend fun receiveFrom(channel: SecureChannel, peer: Peer, first: ByteArray, viaLan: Boolean) =
        receiveOver(channel, peer.label, peer.identity.beemId(crypto), first = first, resumable = true, viaLan = viaLan)

    private suspend fun receiveOver(
        channel: SecureChannel,
        peerLabel: String,
        peerId: String,
        first: ByteArray?,
        resumable: Boolean = false,
        viaLan: Boolean = false
    ) {
        val via = if (viaLan) DETAIL_LAN else ""
        val firstTid = ids.incrementAndGet()
        var tid = firstTid
        var rowKey: String? = null
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val receiver = TransferReceiver(crypto, if (resumable) resumeCache else null)
                val outcome = receiver.receive(channel, incomingStore, { offer ->
                    val key = peerId + ":" + offer.transferId.toHex()
                    rowKey = key
                    if (offer.resumed) {
                        val old = withTimeoutOrNull(PARKED_ROW_WAIT_MS) {
                            var row = resumeRows.remove(key)
                            while (row == null) {
                                delay(20)
                                row = resumeRows.remove(key)
                            }
                            row
                        }
                        if (old != null) {
                            synchronized(jobs) {
                                jobs.remove(firstTid)?.let { j -> jobs[old.id] = j }
                            }
                            tid = old.id
                            updateTransfer(tid) { it.copy(status = TransferStatus.Transferring) }
                            return@receive OfferDecision.Accept(emptySet())
                        }
                    }
                    upsertTransfer(
                        TransferUi(tid, TransferDirection.Incoming, peerLabel, offer.entries.size, offer.totalBytes, 0,
                            if (offer.resumed) TransferStatus.Transferring else TransferStatus.Waiting, offer.entries.first().displayPath)
                    )
                    val all = offer.entries.map { it.index }.toSet()
                    if (offer.resumed) return@receive OfferDecision.Accept(all)
                    promptLock.withLock {
                        val answer = CompletableDeferred<Boolean>()
                        pendingOffer = answer
                        _state.update {
                            it.copy(incomingOffer = OfferUi(
                                peerLabel, peerId,
                                offer.entries.map { e -> OfferFileUi(e.displayPath, e.size, e.risky) }, offer.totalBytes, tid
                            ))
                        }
                        try {
                            if (answer.await()) OfferDecision.Accept(all) else OfferDecision.Decline()
                        } finally {
                            pendingOffer = null
                            _state.update { it.copy(incomingOffer = null) }
                        }
                    }
                }, first) { p ->
                    updateTransfer(tid) { it.copy(status = TransferStatus.Transferring, bytesDone = p.bytesDone, totalBytes = p.totalBytes, detail = via) }
                }
                updateTransfer(tid) {
                    when (outcome) {
                        is ReceiveOutcome.Completed -> it.copy(
                            status = if (outcome.failed.isEmpty()) TransferStatus.Done else TransferStatus.Failed,
                            detail = outcome.saved.values.firstOrNull()?.let { p -> File(p).parent } ?: ""
                        )
                        ReceiveOutcome.Declined -> it.copy(status = TransferStatus.Declined)
                        is ReceiveOutcome.Cancelled -> it.copy(status = TransferStatus.Cancelled)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                updateTransfer(tid) { it.copy(status = TransferStatus.Cancelled) }
                throw e
            } catch (e: TransferParkedException) {
                val key = rowKey
                val parkedTid = tid
                updateTransfer(parkedTid) { it.copy(status = TransferStatus.Resuming) }
                if (key != null) {
                    val row = ParkedRow(parkedTid, e.key)
                    resumeRows[key] = row
                    scope.launch {
                        delay(RESUME_WAIT_MS)
                        if (resumeRows.remove(key, row)) {
                            resumeCache.sweep()
                            updateTransfer(parkedTid) { it.copy(status = TransferStatus.Failed, detail = "") }
                        }
                    }
                }
            } catch (e: Throwable) {
                updateTransfer(tid) { it.copy(status = TransferStatus.Failed, detail = e.message ?: "") }
            } finally {
                synchronized(jobs) { jobs.remove(tid) }
            }
        }
        synchronized(jobs) { jobs[firstTid] = job }
        job.start()
        job.join()
    }

    override fun answerOffer(accept: Boolean) {
        pendingOffer?.complete(accept)
    }

    override fun cancelTransfer(id: Long) {
        val job = jobs[id]
        if (job != null) {
            job.cancel(TransferCancelledByUser())
            return updateTransfer(id) { if (it.status in FINISHED) it else it.copy(status = TransferStatus.Cancelled) }
        }
        val (key, row) = resumeRows.entries.firstOrNull { it.value.id == id } ?: return
        scope.launch {
            resumeCache.refuse(row.cacheKey)
            if (resumeRows.remove(key, row)) updateTransfer(id) { it.copy(status = TransferStatus.Cancelled) } else cancelTransfer(id)
        }
    }

    override fun setBridges(config: String) {
        settings.setTorBridges(config)
        _state.update { it.copy(bridges = config) }
        scope.launch { tor.reload() }
    }

    suspend fun close() {
        runCatching { tor.stop() }
        scope.cancel()
    }
}
