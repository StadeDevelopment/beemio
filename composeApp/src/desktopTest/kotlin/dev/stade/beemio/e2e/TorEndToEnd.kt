package dev.stade.beemio.e2e

import dev.stade.beemio.core.PairKind
import dev.stade.beemio.crypto.KdfParams
import dev.stade.beemio.crypto.platformCrypto
import dev.stade.beemio.security.AppVault
import dev.stade.beemio.security.FileDeviceKeyStore
import dev.stade.beemio.security.NoBiometrics
import dev.stade.beemio.service.BeemService
import dev.stade.beemio.service.LocalOutgoingFile
import dev.stade.beemio.transport.desktopTorTransport
import dev.stade.beemio.ui.UpdatePhase
import dev.stade.beemio.service.DETAIL_LAN
import dev.stade.beemio.update.HttpFailure
import dev.stade.beemio.update.RELEASE_REPO
import dev.stade.beemio.update.TorHttps
import dev.stade.beemio.ui.BeamOpenStatus
import dev.stade.beemio.ui.BeamPhase
import dev.stade.beemio.ui.BeemUiState
import dev.stade.beemio.ui.KeyValueStore
import dev.stade.beemio.ui.PairingStatus
import dev.stade.beemio.ui.TorPhase
import dev.stade.beemio.ui.TransferDirection
import dev.stade.beemio.ui.TransferStatus
import dev.stade.beemio.ui.VaultPhase
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.system.exitProcess

private val crypto = platformCrypto()
private val started = System.currentTimeMillis()

private fun log(msg: String) = println("[%6.1fs] %s".format((System.currentTimeMillis() - started) / 1000.0, msg))

private class MemoryKv : KeyValueStore {
    private val map = ConcurrentHashMap<String, String>()
    override fun read(key: String) = map[key]
    override fun write(key: String, value: String) { map[key] = value }
}

private class Node(val name: String, root: File) {
    val dir = File(root, name).apply { deleteRecursively(); mkdirs() }
    val downloads = File(dir, "downloads")
    val service = BeemService(
        dir = dir,
        downloads = downloads,
        platform = "macos",
        defaultDeviceLabel = name,
        kv = MemoryKv(),
        vault = AppVault(dir, crypto, listOf(FileDeviceKeyStore(File(dir, "device.key"))), KdfParams(8 * 1024, 1, 1)),
        biometric = NoBiometrics,
        torFactory = { settings, onionKeys -> desktopTorTransport(dir, settings, onionKeys) }
    )
    val state: BeemUiState get() = service.state.value
    fun peerKey(label: String) = state.peers.firstOrNull { it.label == label }?.key
}

private suspend fun await(what: String, timeoutMs: Long = 300_000, condition: () -> Boolean) {
    val ok = withTimeoutOrNull(timeoutMs) {
        while (!condition()) delay(250)
        true
    }
    check(ok == true) { "timed out: $what" }
}

private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes())

private fun randomFile(dir: File, name: String, size: Int): File =
    File(dir, name).apply { parentFile.mkdirs(); writeBytes(crypto.randomBytes(size)) }

private suspend fun pair(shower: Node, scanner: Node, kind: PairKind) {
    log("pairing ${scanner.name} -> ${shower.name} ($kind)")
    shower.service.createInvite(kind)
    await("${shower.name} invite") { shower.state.invite != null }
    val code = shower.state.invite!!.code
    var attempt = 0
    while (true) {
        attempt++
        scanner.service.clearPairingStatus()
        scanner.service.pairWithCode(code)
        await("${scanner.name} sas or failure") {
            scanner.state.pairingPrompt != null || scanner.state.pairingStatus is PairingStatus.Failed
        }
        if (scanner.state.pairingPrompt != null) break
        val reason = (scanner.state.pairingStatus as PairingStatus.Failed).reason
        log("  attempt $attempt failed: $reason")
        check(attempt < 8) { "pairing never connected: $reason" }
        delay(15_000)
    }
    await("${shower.name} sas") { shower.state.pairingPrompt != null }
    val a = shower.state.pairingPrompt!!.sas
    val b = scanner.state.pairingPrompt!!.sas
    check(a == b) { "SAS mismatch $a vs $b" }
    log("  both screens show $a")
    shower.service.answerPairing(true)
    scanner.service.answerPairing(true)
    await("paired") {
        shower.state.pairingStatus is PairingStatus.Paired && scanner.state.pairingStatus is PairingStatus.Paired
    }
    shower.service.clearPairingStatus()
    scanner.service.clearPairingStatus()
    log("  paired")
}

private suspend fun sendAndVerify(from: Node, to: Node, file: File) {
    val key = checkNotNull(from.peerKey(to.name)) { "${from.name} does not know ${to.name}" }
    log("sending ${file.name} (${file.length()} bytes) ${from.name} -> ${to.name}")
    val before = to.state.transfers.size
    from.service.addFiles(listOf(LocalOutgoingFile(file)))
    from.service.send(key)
    await("${to.name} is asked", 600_000) { to.state.incomingOffer != null }
    check(to.state.incomingOffer!!.peerLabel == from.name) { "offer shows the wrong sender" }
    log("  ${to.name} asks: files from ${to.state.incomingOffer!!.peerLabel}, download?")
    to.service.answerOffer(true)
    await("${from.name} transfer finished", 600_000) {
        from.state.transfers.firstOrNull()?.status?.let { it != TransferStatus.Waiting && it != TransferStatus.Transferring } == true
    }
    val out = from.state.transfers.first()
    check(out.status == TransferStatus.Done) { "send ended ${out.status}: ${out.detail}" }
    await("${to.name} receive recorded") { to.state.transfers.size > before && to.state.transfers.first().status == TransferStatus.Done }
    val got = File(to.downloads, file.name)
    check(got.isFile && sha(got).contentEquals(sha(file))) { "received file differs" }
    log("  ${to.name} saved an identical copy")
}

private fun dump(nodes: List<Node>) = nodes.forEach { n ->
    log("    ${n.name}: beam=${n.state.beam?.phase} open=${n.state.beamOpen} offer=${n.state.incomingOffer != null} transfers=${n.state.transfers.map { it.firstName + ":" + it.status + ":" + it.bytesDone + "/" + it.totalBytes + ":" + it.detail }}")
}

private suspend fun beamOnly(root: File) {
    val a = Node("Mac", root)
    val d = Node("Stranger", root)
    val e = Node("Second", root)
    val nodes = listOf(a, d, e)
    try {
        nodes.forEach { it.service.completeOnboarding(it.name, "482915") }
        for (n in nodes) await("${n.name} tor", 400_000) { n.state.tor.phase == TorPhase.Ready }
        val f = randomFile(File(root, "fixtures"), "beam.bin", 800_000)
        a.service.addFiles(listOf(LocalOutgoingFile(f)))
        a.service.createBeam(600)
        await("beam ready", 300_000) { a.state.beam?.phase == BeamPhase.Ready || a.state.beam?.phase == BeamPhase.Failed }
        val link = a.state.beam!!.code!!
        log("beam ${a.state.beam?.phase}")
        d.service.openBeam(link)
        await("first offer", 300_000) { d.state.incomingOffer != null || d.state.beamOpen is BeamOpenStatus.Failed }
        check(d.state.incomingOffer != null) { "first recipient never saw the offer: ${d.state.beamOpen}" }
        log("first recipient sees the offer, then its app dies")
        d.service.close()
        await("link reopens for another try", 120_000) { a.state.beam?.phase == BeamPhase.Ready && a.state.beam?.detail == "retry" }
        log("sender kept the link open after a failed attempt (${a.state.beam?.detail})")
        e.service.openBeam(link)
        await("second offer", 300_000) { e.state.incomingOffer != null || e.state.beamOpen is BeamOpenStatus.Failed }
        check(e.state.incomingOffer != null) { "second recipient never saw the offer: ${e.state.beamOpen}" }
        e.service.answerOffer(true)
        await("beam done", 300_000) { a.state.beam?.phase == BeamPhase.Done }
        val got = File(e.downloads, "beam.bin")
        await("file") { got.isFile && got.length() == f.length() }
        check(sha(got).contentEquals(sha(f))) { "beam file differs" }
        log("second recipient got an identical file; link closed: PASS")
    } finally {
        dump(nodes)
        nodes.forEach { runCatching { it.service.close() } }
    }
}

private suspend fun phonePeer(root: File) {
    val mac = Node("Mac", root)
    try {
        mac.service.completeOnboarding("Mac", "482915")
        await("mac tor", 400_000) { mac.state.tor.phase == TorPhase.Ready }
        mac.service.createInvite(PairKind.OwnDevice)
        await("invite") { mac.state.invite != null }
        File(root, "code.txt").writeText(mac.state.invite!!.code)
        log("CODE ${mac.state.invite!!.code}")
        await("phone pairing request", 900_000) { mac.state.pairingPrompt != null }
        log("mac shows ${mac.state.pairingPrompt!!.sas}")
        mac.service.answerPairing(true)
        await("paired", 120_000) { mac.state.pairingStatus is PairingStatus.Paired }
        log("paired with ${mac.state.peers.single().label}")
        val f = randomFile(File(root, "fixtures"), "from-mac.bin", 1_000_000)
        val img = File(root, "fixtures/beemio-test.jpg").apply {
            val bi = java.awt.image.BufferedImage(320, 240, java.awt.image.BufferedImage.TYPE_INT_RGB)
            val g = bi.createGraphics()
            g.color = java.awt.Color(40, 200, 140); g.fillRect(0, 0, 320, 240)
            g.color = java.awt.Color.BLACK; g.drawString("Beemio", 120, 125); g.dispose()
            javax.imageio.ImageIO.write(bi, "jpg", this)
        }
        mac.service.addFiles(listOf(LocalOutgoingFile(f), LocalOutgoingFile(img)))
        mac.service.send(mac.state.peers.single().key)
        await("mac send", 600_000) {
            mac.state.transfers.firstOrNull()?.status?.let { it != TransferStatus.Waiting && it != TransferStatus.Transferring } == true
        }
        log("mac -> phone ${mac.state.transfers.first().status} ${mac.state.transfers.first().detail}")
        await("phone offer", 600_000) { mac.state.incomingOffer != null }
        mac.service.answerOffer(true)
        await("file from phone", 600_000) { File(mac.downloads, "from-phone.bin").isFile }
        await("incoming transfer recorded", 120_000) {
            mac.state.transfers.firstOrNull { it.direction == TransferDirection.Incoming }?.status == TransferStatus.Done
        }
        delay(10_000)
        log("phone -> mac received ${File(mac.downloads, "from-phone.bin").length()} bytes: PASS")
    } finally {
        mac.service.close()
    }
}

private suspend fun extras(root: File) {
    val a = Node("Mac", root)
    val b = Node("Phone", root)
    val nodes = listOf(a, b)
    try {
        nodes.forEach { it.service.completeOnboarding(it.name, "482915") }
        coroutineScope {
            nodes.map { n ->
                async {
                    await("${n.name} tor ready", 400_000) {
                        check(n.state.tor.phase != TorPhase.Failed) { "${n.name} tor failed: ${n.state.tor.detail}" }
                        n.state.tor.phase == TorPhase.Ready
                    }
                }
            }.awaitAll()
        }
        val socks = checkNotNull(a.service.torSocks()) { "no socks port" }
        val http = TorHttps(socks.first, socks.second, setOf("github.com", "githubusercontent.com"))
        val page = http.getBytes("https://github.com/StadeDevelopment", 4L * 1024 * 1024)
        check(page.decodeToString().contains("StadeDevelopment")) { "unexpected page" }
        log("fetched github.com over Tor with remote DNS and a verified certificate (${page.size} bytes)")
        val refused = runCatching { http.getBytes("https://example.com/", 1024) }.exceptionOrNull()
        check(refused is HttpFailure && refused.message!!.contains("not allowed")) { "host allow-list was not enforced" }
        log("  hosts outside the allow-list are refused before connecting")
        a.service.checkForUpdate()
        await("update check finished", 300_000) {
            val p = a.state.update.phase
            p != UpdatePhase.Checking && p != UpdatePhase.Idle
        }
        log("  update check against $RELEASE_REPO ended in ${a.state.update.phase}")

        pair(a, b, PairKind.OwnDevice)
        val text = "https://stade.dev\nŞifre: kopyalanacak metin"
        a.service.updateText(text)
        a.service.sendText(a.peerKey("Phone")!!)
        await("text arrives", 600_000) { b.state.incomingTexts.isNotEmpty() }
        check(b.state.incomingTexts.single().text == text) { "text differs" }
        await("sender sees the receipt", 120_000) { a.state.transfers.firstOrNull()?.status == TransferStatus.Done }
        log("  text beamed Mac -> Phone and acknowledged")

        a.service.setLanBoost(true)
        b.service.setLanBoost(true)
        sendAndVerify(a, b, randomFile(File(root, "fixtures"), "lan.bin", 20 * 1024 * 1024 + 3))
        check(a.state.transfers.first().detail == DETAIL_LAN) { "the transfer did not use the local network" }
        log("  20 MB went over the local network: ${a.state.transfers.first().detail}")
    } finally {
        nodes.forEach { runCatching { it.service.close() } }
    }
}

fun main(args: Array<String>): Unit = runBlocking {
    if ("phone" in args) {
        phonePeer(File("nodes-phone").apply { deleteRecursively(); mkdirs() })
        exitProcess(0)
    }
    if ("extras" in args) {
        extras(File("nodes-extras").apply { deleteRecursively(); mkdirs() })
        exitProcess(0)
    }
    if ("beam" in args) {
        beamOnly(File("nodes-beam").apply { deleteRecursively(); mkdirs() })
        exitProcess(0)
    }
    val root = File("nodes").apply { deleteRecursively(); mkdirs() }
    val fixtures = File(root, "fixtures")
    val a = Node("Mac", root)
    val b = Node("Phone", root)
    val c = Node("Desktop", root)
    val d = Node("Stranger", root)
    val nodes = listOf(a, b, c, d)
    var failed: Throwable? = null
    try {
        nodes.forEach { it.service.completeOnboarding(it.name, "482915") }
        coroutineScope {
            nodes.map { n ->
                async {
                    await("${n.name} unlocked") { n.state.vault == VaultPhase.Unlocked }
                    await("${n.name} tor ready", 400_000) {
                        check(n.state.tor.phase != TorPhase.Failed) { "${n.name} tor failed: ${n.state.tor.detail}" }
                        n.state.tor.phase == TorPhase.Ready
                    }
                    log("${n.name} is on Tor as ${n.state.beemId}")
                }
            }.awaitAll()
        }

        pair(a, b, PairKind.OwnDevice)
        pair(a, c, PairKind.OwnDevice)

        log("waiting for ring sync to introduce Phone and Desktop")
        b.service.syncNow()
        await("Phone learns Desktop through the ring", 400_000) {
            if (b.peerKey("Desktop") == null) b.service.syncNow()
            b.peerKey("Desktop") != null && c.peerKey("Phone") != null
        }
        check(b.state.peers.first { it.label == "Desktop" }.viaRing) { "Desktop should be ring-derived on Phone" }
        log("  Phone and Desktop know each other without ever pairing")

        sendAndVerify(a, b, randomFile(fixtures, "direct.bin", 3 * 1024 * 1024 + 17))
        sendAndVerify(b, c, randomFile(fixtures, "through-ring.bin", 1_500_000))

        log("creating a beam link on Mac")
        val beamFile = randomFile(fixtures, "beam.bin", 800_000)
        a.service.addFiles(listOf(LocalOutgoingFile(beamFile)))
        a.service.createBeam(600)
        await("beam link ready", 300_000) {
            check(a.state.beam?.phase != BeamPhase.Failed) { "beam failed: ${a.state.beam?.detail}" }
            a.state.beam?.phase == BeamPhase.Ready
        }
        val link = a.state.beam!!.code!!
        log("  link is ${link.length} characters")
        var tries = 0
        while (true) {
            tries++
            d.service.openBeam(link)
            await("stranger offer or failure", 300_000) {
                d.state.incomingOffer != null || d.state.beamOpen is BeamOpenStatus.Failed
            }
            if (d.state.incomingOffer != null) break
            log("  open attempt $tries failed: ${(d.state.beamOpen as BeamOpenStatus.Failed).reason}")
            check(tries < 6) { "beam link never opened" }
            d.service.clearBeamOpen()
            delay(20_000)
        }
        val offer = d.state.incomingOffer!!
        check(offer.files.single().path == "beam.bin")
        check(offer.peerId != a.state.beemId) { "beam must not reveal the sender's device identity" }
        log("  stranger sees the offer from ${offer.peerId}, not ${a.state.beemId}")
        d.service.answerOffer(true)
        await("beam delivered", 600_000) { a.state.beam?.phase == BeamPhase.Done }
        val got = File(d.downloads, "beam.bin")
        await("stranger file") { got.isFile && got.length() == beamFile.length() }
        check(sha(got).contentEquals(sha(beamFile))) { "beam file differs" }
        log("  beam delivered and the onion service was closed")

        d.service.clearBeamOpen()
        d.service.openBeam(link)
        await("reused link refused", 300_000) { d.state.beamOpen is BeamOpenStatus.Failed }
        check(d.state.incomingOffer == null)
        log("  reusing the link fails: ${(d.state.beamOpen as BeamOpenStatus.Failed).reason}")

        log("Mac removes Desktop")
        a.service.removePeer(a.peerKey("Desktop") ?: error("no Desktop on Mac"))
        await("Phone forgets Desktop", 400_000) {
            if (b.peerKey("Desktop") != null) b.service.syncNow()
            b.peerKey("Desktop") == null
        }
        log("  Phone dropped Desktop after the ring sync")
        val bKeyOnC = c.peerKey("Phone")
        if (bKeyOnC != null) {
            c.service.addFiles(listOf(LocalOutgoingFile(randomFile(fixtures, "after-removal.bin", 1000))))
            c.service.send(bKeyOnC)
            await("removed device send ends", 400_000) {
                c.state.transfers.firstOrNull { it.direction == TransferDirection.Outgoing && it.firstName == "after-removal.bin" }
                    ?.status?.let { it != TransferStatus.Waiting && it != TransferStatus.Transferring } == true
            }
            val r = c.state.transfers.first { it.firstName == "after-removal.bin" }
            check(r.status != TransferStatus.Done) { "a removed device must not reach the ring" }
            check(!File(b.downloads, "after-removal.bin").exists())
            log("  removed Desktop cannot send to Phone: ${r.status} ${r.detail}")
        }

        a.service.lockNow()
        check(a.state.vault == VaultPhase.Locked)
        log("Mac locked; nothing readable on disk:")
        val marker = a.state.beemId
        val leaks = a.dir.walkTopDown().filter { it.isFile && it.length() < 50_000_000 }
            .filter { f -> f.readBytes().toString(Charsets.ISO_8859_1).contains("Desktop") && f.name.startsWith("vault") }
            .toList()
        check(leaks.isEmpty()) { "plaintext peer label in ${leaks.map { it.name }}" }
        check(!File(a.dir, "tor/onion.key").exists())
        log("  vault files hold no plaintext labels, no tor/onion.key ($marker)")

        log("ALL CHECKS PASSED")
    } catch (e: Throwable) {
        failed = e
        log("FAILED: ${e.message}")
        nodes.forEach { n -> log("  ${n.name}: tor=${n.state.tor} pairing=${n.state.pairingStatus} beam=${n.state.beam?.phase} open=${n.state.beamOpen} transfers=${n.state.transfers.map { it.firstName + ":" + it.status + ":" + it.detail }}") }
    } finally {
        nodes.forEach { runCatching { it.service.close() } }
    }
    exitProcess(if (failed == null) 0 else 1)
}
