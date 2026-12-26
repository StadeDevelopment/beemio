package dev.stade.beemio.core

import dev.stade.beemio.alice
import dev.stade.beemio.bob
import dev.stade.beemio.crypto
import dev.stade.beemio.pipe
import dev.stade.beemio.pq
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class PairingAnswerTest {

    @Test
    fun aRefusalIsReportedAsARefusalEvenWhenTheOtherDeviceHasLeft() = runBlocking<Unit>(Dispatchers.Default) {
        val psk = crypto.randomBytes(PSK_LEN)
        val (a, b) = pipe()
        val (mine, theirs) = coroutineScope {
            val r = async {
                SecureChannel.respond(b, crypto, pq, bob) { listOf(PskCandidate("invite", HandshakeMode.Pairing, psk, null)) }!!
            }
            SecureChannel.initiate(a, crypto, pq, alice, HandshakeMode.Pairing, psk, bob.public.fingerprint(crypto)) to r.await()
        }
        val info = DeviceInfo("Device", "macos", ByteArray(ONION_KEY_LEN) { 1 })
        val left = async {
            PairingSession(crypto).run(theirs, PairKind.Contact, info, 1) { _, _, _ -> false }.also { theirs.close() }
        }
        val result = PairingSession(crypto).run(mine, PairKind.Contact, info, 1) { _, _, _ -> left.await(); true }
        assertEquals(PairingResult.PeerDeclined, result)
    }
}
