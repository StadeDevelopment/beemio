package dev.stade.beemio

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.stade.beemio.crypto.KdfParams
import dev.stade.beemio.crypto.platformCrypto
import dev.stade.beemio.security.AppVault
import dev.stade.beemio.security.FileDeviceKeyStore
import dev.stade.beemio.security.NoBiometrics
import dev.stade.beemio.service.BeemService
import dev.stade.beemio.service.LocalOutgoingFile
import dev.stade.beemio.transport.androidTorTransport
import dev.stade.beemio.ui.KeyValueStore
import dev.stade.beemio.ui.PairingStatus
import dev.stade.beemio.ui.TorPhase
import dev.stade.beemio.ui.TransferDirection
import dev.stade.beemio.ui.TransferStatus
import dev.stade.beemio.ui.VaultPhase
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class PhonePairingTest {

    private val started = System.currentTimeMillis()

    private fun log(msg: String) = Log.i("BeemioE2E", "[%.1fs] %s".format((System.currentTimeMillis() - started) / 1000.0, msg))

    private suspend fun await(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val ok = withTimeoutOrNull(timeoutMs) {
            while (!condition()) delay(250)
            true
        }
        check(ok == true) { "timed out: $what" }
    }

    @Test
    fun pairsWithADesktopOverTorAndExchangesFiles() = runBlocking<Unit> {
        val args = InstrumentationRegistry.getArguments()
        val code = assertNotNull(args.getString("code"), "pass -e code <pairing code>")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "e2e-phone").apply { deleteRecursively(); mkdirs() }
        val downloads = File(dir, "downloads")
        val kv = object : KeyValueStore {
            val map = ConcurrentHashMap<String, String>()
            override fun read(key: String) = map[key]
            override fun write(key: String, value: String) { map[key] = value }
        }
        val service = BeemService(
            dir, downloads, "android", "Test phone", kv,
            AppVault(dir, platformCrypto(), listOf(FileDeviceKeyStore(File(dir, "device.key"))), KdfParams(8 * 1024, 1, 1)),
            NoBiometrics
        ) { settings, onionKeys -> androidTorTransport(dir, settings, onionKeys) }
        try {
            service.completeOnboarding("Test phone", "482915")
            await("unlocked", 60_000) { service.state.value.vault == VaultPhase.Unlocked }
            await("tor", 400_000) {
                check(service.state.value.tor.phase != TorPhase.Failed) { "tor failed: ${service.state.value.tor.detail}" }
                service.state.value.tor.phase == TorPhase.Ready
            }
            log("phone on Tor as ${service.state.value.beemId}")
            service.pairWithCode(code)
            await("sas", 300_000) {
                val s = service.state.value
                check(s.pairingStatus !is PairingStatus.Failed) { "pairing failed: ${(s.pairingStatus as PairingStatus.Failed).reason}" }
                s.pairingPrompt != null
            }
            log("phone shows ${service.state.value.pairingPrompt!!.sas}")
            service.answerPairing(true)
            await("paired", 120_000) { service.state.value.pairingStatus is PairingStatus.Paired }
            log("paired")
            await("offer from desktop", 600_000) { service.state.value.incomingOffer != null }
            service.answerOffer(true)
            await("file from desktop", 600_000) {
                service.state.value.transfers.any { it.direction == TransferDirection.Incoming && it.status == TransferStatus.Done }
            }
            val saved = service.state.value.transfers.first { it.direction == TransferDirection.Incoming }
            log("saved to ${saved.detail}")
            log("received from-mac.bin")
            val mac = service.state.value.peers.first()
            val out = File(dir, "from-phone.bin").apply { writeBytes(ByteArray(700_000) { (it % 251).toByte() }) }
            service.addFiles(listOf(LocalOutgoingFile(out)))
            service.send(mac.key)
            await("send to desktop", 600_000) {
                service.state.value.transfers.firstOrNull { it.direction == TransferDirection.Outgoing }?.status
                    ?.let { it != TransferStatus.Waiting && it != TransferStatus.Transferring } == true
            }
            val sent = service.state.value.transfers.first { it.direction == TransferDirection.Outgoing }
            assertEquals(TransferStatus.Done, sent.status, sent.detail)
            log("sent from-phone.bin: PASS")
        } finally {
            service.close()
            dir.deleteRecursively()
        }
    }
}
