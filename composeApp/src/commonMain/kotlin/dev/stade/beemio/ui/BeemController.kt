package dev.stade.beemio.ui

import dev.stade.beemio.core.PairKind
import dev.stade.beemio.security.PinProblem
import dev.stade.beemio.transfer.OutgoingFile
import kotlinx.coroutines.flow.StateFlow

enum class TorPhase { Starting, Bootstrapping, Ready, Failed }

data class TorUi(val phase: TorPhase, val percent: Int = 0, val detail: String = "")

data class PeerUi(
    val key: String,
    val label: String,
    val beemId: String,
    val platform: String,
    val kind: PairKind,
    val pairedAtEpochSec: Long,
    val viaRing: Boolean = false
)

data class SelectedFileUi(val name: String, val size: Long, val risky: Boolean)

enum class TransferDirection { Outgoing, Incoming }

sealed interface UpdatePhase {
    data object Idle : UpdatePhase
    data object Checking : UpdatePhase
    data object UpToDate : UpdatePhase
    data class Available(val version: String, val installable: Boolean) : UpdatePhase
    data class Downloading(val version: String, val progress: Float) : UpdatePhase
    data object Installing : UpdatePhase
    data class Failed(val untrusted: Boolean) : UpdatePhase
}

data class UpdateUi(val phase: UpdatePhase = UpdatePhase.Idle, val autoCheck: Boolean = false)

data class IncomingTextUi(val id: Long, val peerLabel: String, val text: String)

enum class TransferStatus { Waiting, Transferring, Resuming, Done, Declined, Failed, Cancelled }

data class TransferUi(
    val id: Long,
    val direction: TransferDirection,
    val peerLabel: String,
    val fileCount: Int,
    val totalBytes: Long,
    val bytesDone: Long,
    val status: TransferStatus,
    val firstName: String,
    val detail: String = ""
)

data class InviteUi(val code: String, val kind: PairKind, val expiresAtEpochSec: Long)

data class PairingPromptUi(val sas: String, val peerLabel: String, val peerId: String)

sealed interface PairingStatus {
    data object Connecting : PairingStatus
    data class Paired(val label: String) : PairingStatus
    data class Failed(val reason: String) : PairingStatus
}

data class OfferFileUi(val path: String, val size: Long, val risky: Boolean)

data class OfferUi(val peerLabel: String, val peerId: String, val files: List<OfferFileUi>, val totalBytes: Long, val id: Long = 0)

enum class VaultPhase { NotSetUp, Locked, Unlocked }

enum class UnlockError { Wrong, DeviceKeyMissing, Damaged, Storage }

enum class KeyProtection { AndroidKeystore, MacKeychain, WindowsDpapi, SecretService, File }

data class SecurityUi(
    val autoLockSeconds: Int = 300,
    val scrambledPad: Boolean = false,
    val hasDuressPin: Boolean = false,
    val keyProtection: KeyProtection? = null,
    val biometricAvailable: Boolean = false,
    val biometricEnabled: Boolean = false
)

enum class BiometricNotice { Invalidated, PinRequired, Failed }

data class PromptText(val title: String, val subtitle: String, val cancel: String)

object AutoLockOptions {
    const val IMMEDIATE = 0
    const val NEVER = -1
    val ALL = listOf(IMMEDIATE, 60, 300, 900, 3600, NEVER)
}

enum class BeamPhase { Preparing, Ready, Sending, Done, Expired, Cancelled, Failed }

data class BeamUi(
    val code: String?,
    val expiresAtEpochSec: Long,
    val phase: BeamPhase,
    val fileCount: Int,
    val totalBytes: Long,
    val detail: String = ""
)

object BeamTtl {
    val OPTIONS = listOf(600L, 3600L, 86_400L)
    const val DEFAULT = 3600L
}

sealed interface BeamOpenStatus {
    data object Connecting : BeamOpenStatus
    data object Connected : BeamOpenStatus
    data class Failed(val reason: String) : BeamOpenStatus
}

data class BeemUiState(
    val vault: VaultPhase = VaultPhase.NotSetUp,
    val unlocking: Boolean = false,
    val unlockError: UnlockError? = null,
    val lockoutUntilMillis: Long = 0,
    val security: SecurityUi = SecurityUi(),
    val biometricNotice: BiometricNotice? = null,
    val generating: Boolean = false,
    val beemId: String = "",
    val deviceLabel: String = "",
    val tor: TorUi = TorUi(TorPhase.Starting),
    val peers: List<PeerUi> = emptyList(),
    val selected: List<SelectedFileUi> = emptyList(),
    val transfers: List<TransferUi> = emptyList(),
    val invite: InviteUi? = null,
    val beam: BeamUi? = null,
    val beamOpen: BeamOpenStatus? = null,
    val pairingPrompt: PairingPromptUi? = null,
    val pairingStatus: PairingStatus? = null,
    val incomingOffer: OfferUi? = null,
    val downloadDir: String = "",
    val askOwnDevices: Boolean = false,
    val shareSerial: Long = 0,
    val sharedText: String? = null,
    val incomingTexts: List<IncomingTextUi> = emptyList(),
    val update: UpdateUi = UpdateUi(),
    val lanBoost: Boolean = false,
    val ringSyncedAtEpochSec: Long? = null,
    val removedFromRing: Boolean = false,
    val bridges: String = ""
)

interface BeemController {
    val state: StateFlow<BeemUiState>
    val defaultDeviceLabel: String

    fun completeOnboarding(label: String, pin: String)
    fun unlock(pin: String)
    fun unlockWithBiometric(text: PromptText)
    fun setBiometric(enabled: Boolean, text: PromptText)
    fun lockNow()
    fun resetEverything()
    fun changePin(current: String, new: String, onResult: (PinProblem?) -> Unit)
    fun setDuressPin(current: String, duress: String, onResult: (PinProblem?) -> Unit)
    fun clearDuressPin()
    fun setAutoLock(seconds: Int)
    fun setScrambledPad(enabled: Boolean)
    fun onBackground()
    fun onForeground()

    fun addFiles(files: List<OutgoingFile>)
    fun addSharedFiles(files: List<OutgoingFile>)
    fun shareText(text: String)
    fun clearSharedText()
    fun updateText(text: String)
    fun sendText(peerKey: String)
    fun dismissIncomingText(id: Long)
    fun checkForUpdate()
    fun installUpdate()
    fun setAutoUpdateCheck(enabled: Boolean)
    fun setLanBoost(enabled: Boolean)
    fun removeFile(index: Int)
    fun clearFiles()
    fun send(peerKey: String)
    fun createBeam(ttlSeconds: Long)
    fun cancelBeam()
    fun dismissBeam()
    fun openBeam(code: String)
    fun clearBeamOpen()
    fun cancelTransfer(id: Long)

    fun createInvite(kind: PairKind)
    fun dropInvite()
    fun pairWithCode(code: String)
    fun answerPairing(match: Boolean)
    fun clearPairingStatus()
    fun removePeer(key: String)
    fun renameDevice(label: String)
    fun syncNow()

    fun answerOffer(accept: Boolean)

    fun setAskOwnDevices(enabled: Boolean)
    fun setBridges(config: String)
}
