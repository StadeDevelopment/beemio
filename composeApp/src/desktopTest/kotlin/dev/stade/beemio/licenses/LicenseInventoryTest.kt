package dev.stade.beemio.licenses

import dev.stade.beemio.ui.i18n.AppLocale
import dev.stade.beemio.ui.i18n.EnglishLicenses
import dev.stade.beemio.ui.i18n.LicenseStrings
import dev.stade.beemio.ui.i18n.localeToStrings
import dev.stade.beemio.ui.licenses.parseLicenseInventory
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LicenseInventoryTest {

    private val root = File("src/commonMain/composeResources/files/licenses")
    private val inventoryText = root.resolve("inventory.json").readText()
    private val inventory = parseLicenseInventory(inventoryText)

    private fun sha256(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    @Test
    fun everyListedTextShipsWithItsRecordedDigest() {
        inventory.texts.forEach { (path, record) ->
            val file = root.resolve("texts/$path")
            assertTrue(file.isFile, "missing $path")
            assertEquals(record.sha256, sha256(file), path)
        }
    }

    @Test
    fun noUnlistedTextShips() {
        val present = root.resolve("texts").walkTopDown().filter { it.isFile }
            .map { it.relativeTo(root.resolve("texts")).invariantSeparatorsPath }.toSet()
        assertEquals(inventory.texts.keys, present)
        assertEquals(setOf("inventory.json", "texts"), root.listFiles()!!.map { it.name }.toSet())
    }

    @Test
    fun everyTextBelongsToAComponentAndEveryComponentIsComplete() {
        assertEquals(inventory.texts.keys, inventory.components.flatMap { it.texts }.toSet())
        assertEquals(inventory.components.size, inventory.components.map { it.id }.toSet().size)
        inventory.components.forEach { component ->
            assertTrue(component.name.isNotBlank() && component.license.isNotBlank() && component.copyright.isNotBlank(), component.id)
            assertTrue(component.source.startsWith("https://"), component.id)
            assertTrue(component.texts.isNotEmpty(), component.id)
        }
    }

    @Test
    fun coreTorAndNativeLibrariesAreListed() {
        val natives = inventory.components.flatMap { it.natives }.toSet()
        assertEquals(
            setOf("libstade_core_ffi.so", "libtor.so", "liblyrebird.so", "libjnidispatch.so", "libandroidx.graphics.path.so", "libimage_processing_util_jni.so"),
            natives
        )
        assertTrue(inventory.components.any { it.id == "stade-core" && it.license == "GPL-3.0-only" })
        assertTrue(inventory.components.any { it.id == "tor" && it.name.contains("15.0.26") })
    }

    @Test
    fun aComponentReferringToAMissingTextIsRefused() {
        val reference = inventoryText.indexOf("\"gpl-3.0.txt\"", inventoryText.indexOf("\"components\""))
        val broken = inventoryText.replaceRange(reference, reference + "\"gpl-3.0.txt\"".length, "\"absent.txt\"")
        assertNotEquals(inventoryText, broken)
        assertFailsWith<IllegalArgumentException> { parseLicenseInventory(broken) }
    }

    private fun fields(strings: LicenseStrings) = listOf(
        strings.title, strings.subtitle, strings.intro, strings.licenseLabel, strings.copyrightLabel, strings.sourceLabel,
        strings.includesLabel, strings.nativeLabel, strings.textsLabel, strings.loading, strings.unavailable
    )

    @Test
    fun everyLanguageHasItsOwnCompleteLicenseStrings() {
        val english = localeToStrings(AppLocale.English).licenses
        AppLocale.entries.forEach { locale ->
            val strings = localeToStrings(locale).licenses
            val values = fields(strings)
            assertEquals(11, values.size)
            values.forEachIndexed { index, value ->
                assertTrue(value.isNotBlank(), "${locale.code} field $index")
                if (locale != AppLocale.English) {
                    assertNotEquals(fields(english)[index], value, "${locale.code} field $index is untranslated")
                }
            }
        }
        assertEquals(EnglishLicenses, english)
    }
}
