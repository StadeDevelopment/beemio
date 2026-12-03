package dev.stade.beemio.transfer

const val MAX_NAME_BYTES = 200
const val MAX_PATH_DEPTH = 16
const val MAX_PATH_BYTES = 1024

private val WINDOWS_RESERVED = setOf(
    "CON", "PRN", "AUX", "NUL",
    "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
    "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    "CONIN$", "CONOUT$"
)

private const val FORBIDDEN = "<>:\"/\\|?*"

private val RISKY_EXTENSIONS = setOf(
    "exe", "msi", "msix", "appx", "bat", "cmd", "com", "scr", "pif", "cpl", "ps1", "psm1", "vbs", "vbe",
    "js", "jse", "wsf", "wsh", "hta", "lnk", "url", "reg", "dll", "sys", "jar", "jnlp", "msc", "inf",
    "apk", "xapk", "apks", "aab",
    "app", "dmg", "pkg", "mpkg", "command", "workflow", "terminal", "scpt", "applescript",
    "sh", "bash", "zsh", "run", "bin", "desktop", "appimage", "deb", "rpm", "py", "pl", "rb",
    "docm", "xlsm", "pptm", "iso", "img", "vhd", "vhdx"
)

private fun isInvisibleOrControl(c: Char): Boolean {
    val code = c.code
    if (code < 0x20 || code == 0x7F) return true
    if (code in 0x80..0x9F) return true
    if (code in 0x200B..0x200F) return true
    if (code in 0x202A..0x202E) return true
    if (code in 0x2060..0x2069) return true
    if (code == 0x061C || code == 0xFEFF || code == 0x00AD || code == 0x180E) return true
    if (code in 0xFFF9..0xFFFB) return true
    if (c.isSurrogate()) return false
    return false
}

private fun utf8Length(s: String): Int = s.encodeToByteArray().size

private fun truncateUtf8(s: String, maxBytes: Int): String {
    if (utf8Length(s) <= maxBytes) return s
    val sb = StringBuilder()
    var used = 0
    var i = 0
    while (i < s.length) {
        val cp = if (s[i].isHighSurrogate() && i + 1 < s.length) s.substring(i, i + 2) else s.substring(i, i + 1)
        val len = utf8Length(cp)
        if (used + len > maxBytes) break
        sb.append(cp)
        used += len
        i += cp.length
    }
    return sb.toString()
}

private fun stripLoneSurrogates(s: String): String {
    val sb = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        when {
            c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate() -> {
                sb.append(c).append(s[i + 1]); i += 2; continue
            }
            c.isSurrogate() -> sb.append('_')
            else -> sb.append(c)
        }
        i++
    }
    return sb.toString()
}

object FileNames {

    fun sanitizeSegment(raw: String): String {
        var s = stripLoneSurrogates(raw)
        s = buildString {
            for (c in s) {
                when {
                    isInvisibleOrControl(c) -> Unit
                    FORBIDDEN.indexOf(c) >= 0 -> append('_')
                    else -> append(c)
                }
            }
        }
        s = s.trim().trimEnd('.', ' ')
        val dots = s.takeWhile { it == '.' }.length
        if (dots > 0) s = "_".repeat(dots) + s.substring(dots)
        if (s.isEmpty()) s = "file"
        val stem = s.substringBefore('.').trimEnd().uppercase()
        if (stem in WINDOWS_RESERVED) s = "_$s"
        s = truncatePreservingExtension(s, MAX_NAME_BYTES)
        return s
    }

    fun sanitizeRelativePath(raw: String): List<String> {
        val parts = raw.replace('\\', '/').split('/')
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .map { sanitizeSegment(it) }
        val kept = if (parts.isEmpty()) listOf("file") else parts.takeLast(MAX_PATH_DEPTH)
        var total = 0
        val out = ArrayList<String>()
        for (p in kept.asReversed()) {
            total += utf8Length(p) + 1
            if (total > MAX_PATH_BYTES) break
            out.add(0, p)
        }
        return out.ifEmpty { listOf(kept.last()) }
    }

    fun isRisky(name: String): Boolean {
        val lower = name.lowercase()
        val ext = lower.substringAfterLast('.', "")
        if (ext in RISKY_EXTENSIONS) return true
        val inner = lower.removeSuffix(".$ext").substringAfterLast('.', "")
        return inner in RISKY_EXTENSIONS && ext in setOf("zip", "gz", "7z", "rar", "tar", "xz", "bz2")
    }

    fun uniqueName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val dot = name.lastIndexOf('.')
        val (stem, ext) = if (dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
        for (n in 1..9999) {
            val candidate = truncatePreservingExtension("$stem ($n)$ext", MAX_NAME_BYTES + 8)
            if (!taken(candidate)) return candidate
        }
        throw IllegalStateException("no free file name")
    }

    private fun truncatePreservingExtension(s: String, maxBytes: Int): String {
        if (utf8Length(s) <= maxBytes) return s
        val dot = s.lastIndexOf('.')
        val ext = if (dot > 0 && s.length - dot <= 16) s.substring(dot) else ""
        val stem = if (ext.isEmpty()) s else s.substring(0, dot)
        return truncateUtf8(stem, maxBytes - utf8Length(ext)) + ext
    }
}
