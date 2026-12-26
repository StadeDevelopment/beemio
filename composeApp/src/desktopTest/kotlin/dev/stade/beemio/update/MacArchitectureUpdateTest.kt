package dev.stade.beemio.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MacArchitectureUpdateTest {
    private fun signedOrder(vararg names: String): ReleaseManifest {
        val rendered = ReleaseManifest("27.1.0", names.sorted().map { ReleaseAsset(it, 1024, "a".repeat(64)) }).render()
        return assertNotNull(ReleaseManifest.parse(rendered))
    }

    private fun selectedByRelease2700(manifest: ReleaseManifest) =
        manifest.assets.firstOrNull { it.name.lowercase().endsWith(".dmg") }

    private val release = signedOrder(
        "Beemio-Intel-27.1.0.dmg", "Beemio-27.1.0.dmg", "Beemio-27.1.0.exe", "Beemio-27.1.0.apk",
        "beemio_27.1.0-1_amd64.deb", "beemio-27.1.0-1.x86_64.rpm"
    )
    private val reversed = ReleaseManifest(release.version, release.assets.reversed())

    @Test
    fun anIntelMacGetsTheIntelImage() {
        for (manifest in listOf(release, reversed)) {
            assertEquals("Beemio-Intel-27.1.0.dmg", manifest.assetFor(".dmg", isIntelMac("Mac OS X", "x86_64"))?.name)
        }
    }

    @Test
    fun anAppleSiliconMacKeepsItsImage() {
        for (manifest in listOf(release, reversed)) {
            assertEquals("Beemio-27.1.0.dmg", manifest.assetFor(".dmg", isIntelMac("Mac OS X", "aarch64"))?.name)
        }
    }

    @Test
    fun aMissingArchitectureIsNeverReplacedByTheOther() {
        assertNull(signedOrder("Beemio-27.1.0.dmg").assetFor(".dmg", intelMac = true))
        assertNull(signedOrder("Beemio-Intel-27.1.0.dmg").assetFor(".dmg", intelMac = false))
    }

    @Test
    fun onlyIntelMacsAreRecognisedAsIntelMacs() {
        assertTrue(isIntelMac("Mac OS X", "x86_64"))
        assertFalse(isIntelMac("Mac OS X", "aarch64"))
        assertFalse(isIntelMac("Windows 11", "amd64"))
        assertFalse(isIntelMac("Linux", "amd64"))
    }

    @Test
    fun theRunningInstallerReportsItsOwnArchitecture() {
        val expected = isIntelMac(System.getProperty("os.name"), System.getProperty("os.arch"))
        assertEquals(expected, platformInstaller().intelMac)
    }

    @Test
    fun installedAppleSiliconReleasesKeepSelectingTheirOwnImage() {
        assertEquals("Beemio-27.1.0.dmg", selectedByRelease2700(release)?.name)
    }

    @Test
    fun aSuffixedNameWouldHaveReachedInstalledAppleSiliconReleases() {
        assertEquals("Beemio-27.1.0-x64.dmg", selectedByRelease2700(signedOrder("Beemio-27.1.0.dmg", "Beemio-27.1.0-x64.dmg"))?.name)
    }
}
