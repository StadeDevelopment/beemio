package dev.stade.beemio

import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals

class DeviceLabelTest {

    @Test
    fun aMacIsNamedWithoutResolvingItsAddress() {
        var lookups = 0
        val label = defaultDeviceLabel("macos", { "Synthetic-Mac.local" }) { lookups++; "resolved.local" }
        assertEquals("Synthetic-Mac", label)
        assertEquals(0, lookups)
    }

    @Test
    fun aMacWithoutAReadableNameStillDoesNotResolveItsAddress() {
        var lookups = 0
        assertEquals("Computer", defaultDeviceLabel("macos", { error("synthetic") }) { lookups++; "resolved" })
        assertEquals("Computer", defaultDeviceLabel("macos", { " " }) { lookups++; "resolved" })
        assertEquals(0, lookups)
    }

    @Test
    fun otherPlatformsKeepTheResolvedName() {
        for (platform in listOf("windows", "linux")) {
            assertEquals("synthetic-host", defaultDeviceLabel(platform, { error("synthetic") }) { "synthetic-host.example" })
            assertEquals("Computer", defaultDeviceLabel(platform, { "unused" }) { error("synthetic") })
        }
    }

    @Test
    fun theNativeMacNameIsTheSystemHostName() {
        assumeTrue(platformName == "macos")
        val expected = ProcessBuilder("/bin/hostname").start().inputStream.bufferedReader().readText().trim()
        assertEquals(expected, macHostName())
    }
}
