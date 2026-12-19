package dev.stade.beemio.transport.tor

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class TorExtractionMarkerTest {

    @Test
    fun upgradingTheBundleChangesTheMarker() {
        val previous = TorBinaryLoader.extractionMarker("macos-aarch64", mapOf(".ok-15.0.23" to "e8ea3f66"))
        val current = TorBinaryLoader.extractionMarker("macos-aarch64", mapOf(".ok-15.0.26" to "a3febb61"))
        assertNotEquals(previous, current)
        assertNotEquals("v1-macos-aarch64", current)
        assertTrue(current.contains("15.0.26"))
    }

    @Test
    fun theSameVersionWithAnotherDigestChangesTheMarker() {
        val first = TorBinaryLoader.extractionMarker("linux-x86_64", mapOf(".ok-15.0.26" to "19cf1872"))
        val second = TorBinaryLoader.extractionMarker("linux-x86_64", mapOf(".ok-15.0.26" to "00000000"))
        assertNotEquals(first, second)
    }

    @Test
    fun aMissingOrAmbiguousStampIsRefused() {
        assertFailsWith<IllegalStateException> { TorBinaryLoader.extractionMarker("macos-aarch64", emptyMap()) }
        assertFailsWith<IllegalStateException> {
            TorBinaryLoader.extractionMarker("macos-aarch64", mapOf(".ok-15.0.23" to "a", ".ok-15.0.26" to "b"))
        }
    }
}
