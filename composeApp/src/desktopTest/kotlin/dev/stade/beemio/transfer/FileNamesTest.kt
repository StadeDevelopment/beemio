package dev.stade.beemio.transfer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FileNamesTest {

    private fun path(raw: String) = FileNames.sanitizeRelativePath(raw).joinToString("/")

    @Test
    fun traversalIsFlattenedAway() {
        assertEquals("etc/passwd", path("../../etc/passwd"))
        assertEquals("Windows/System32/x.dll", path("..\\..\\Windows\\System32\\x.dll"))
        assertEquals("etc/hosts", path("/etc/hosts"))
        assertEquals("file", path(""))
        assertEquals("file", path("../.."))
    }

    @Test
    fun driveLettersAndColonsCannotSurvive() {
        val p = path("C:\\Users\\x\\a.txt")
        assertFalse(p.contains(':'), p)
        assertFalse(p.contains('\\'), p)
    }

    @Test
    fun windowsReservedNamesArePrefixed() {
        assertEquals("_CON", FileNames.sanitizeSegment("CON"))
        assertEquals("_nul.txt", FileNames.sanitizeSegment("nul.txt"))
        assertEquals("_com1.tar.gz", FileNames.sanitizeSegment("com1.tar.gz"))
        assertEquals("CONSOLE.txt", FileNames.sanitizeSegment("CONSOLE.txt"))
    }

    @Test
    fun bidiOverridesCannotDisguiseExtensions() {
        val spoof = "invoice\u202Efdp.exe"
        val clean = FileNames.sanitizeSegment(spoof)
        assertEquals("invoicefdp.exe", clean)
        assertTrue(FileNames.isRisky(clean))
        assertEquals("ab.txt", FileNames.sanitizeSegment("a\u200Bb\u2066.txt"))
    }

    @Test
    fun controlCharactersAndTrailingDotsGo() {
        assertEquals("ab", FileNames.sanitizeSegment("a\u0000b\n"))
        assertEquals("report", FileNames.sanitizeSegment("report. . "))
        assertEquals("a_b_c", FileNames.sanitizeSegment("a<b>c"))
    }

    @Test
    fun hiddenFilesAreMadeVisible() {
        assertEquals("_bashrc", FileNames.sanitizeSegment(".bashrc"))
        assertEquals("__ssh", FileNames.sanitizeSegment("..ssh"))
    }

    @Test
    fun longNamesKeepTheirExtension() {
        val name = "x".repeat(500) + ".pdf"
        val clean = FileNames.sanitizeSegment(name)
        assertTrue(clean.endsWith(".pdf"))
        assertTrue(clean.encodeToByteArray().size <= MAX_NAME_BYTES)
        val multi = "ğ".repeat(300) + ".txt"
        assertTrue(FileNames.sanitizeSegment(multi).encodeToByteArray().size <= MAX_NAME_BYTES)
    }

    @Test
    fun loneSurrogatesAreReplaced() {
        assertEquals("a_b", FileNames.sanitizeSegment("a\uD800b"))
    }

    @Test
    fun depthIsLimited() {
        val deep = (1..100).joinToString("/") { "d$it" } + "/f.txt"
        assertTrue(FileNames.sanitizeRelativePath(deep).size <= MAX_PATH_DEPTH)
        assertEquals("f.txt", FileNames.sanitizeRelativePath(deep).last())
    }

    @Test
    fun riskyDetection() {
        assertTrue(FileNames.isRisky("setup.EXE"))
        assertTrue(FileNames.isRisky("run.sh"))
        assertTrue(FileNames.isRisky("app.apk"))
        assertTrue(FileNames.isRisky("payload.exe.zip"))
        assertFalse(FileNames.isRisky("photo.jpg"))
        assertFalse(FileNames.isRisky("archive.zip"))
    }

    @Test
    fun uniqueNamesCount() {
        val taken = setOf("a.txt", "a (1).txt")
        assertEquals("a (2).txt", FileNames.uniqueName("a.txt") { it in taken })
        assertEquals("b", FileNames.uniqueName("b") { false })
    }
}
