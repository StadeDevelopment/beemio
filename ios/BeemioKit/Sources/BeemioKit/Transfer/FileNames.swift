import Foundation

public enum FileNames {
    private static let nameByteLimit = 200
    private static let depthLimit = 16
    private static let pathByteLimit = 1024
    private static let slash = UInt16(UInt8(ascii: "/"))
    private static let backslash = UInt16(UInt8(ascii: "\\"))
    private static let dot = UInt16(UInt8(ascii: "."))
    private static let space = UInt16(UInt8(ascii: " "))
    private static let underscore = UInt16(UInt8(ascii: "_"))
    private static let forbidden = Set("<>:\"/\\|?*".utf16)
    private static let reserved: Set<String> = {
        let numbered = ["COM", "LPT"].flatMap { stem in (1...9).map { stem + String($0) } }
        return Set(["CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$"] + numbered)
    }()
    private static let riskyExtensions: Set<String> = [
        "exe", "msi", "msix", "appx", "bat", "cmd", "com", "scr", "pif", "cpl", "ps1", "psm1", "vbs", "vbe",
        "js", "jse", "wsf", "wsh", "hta", "lnk", "url", "reg", "dll", "sys", "jar", "jnlp", "msc", "inf",
        "apk", "xapk", "apks", "aab",
        "app", "dmg", "pkg", "mpkg", "command", "workflow", "terminal", "scpt", "applescript",
        "sh", "bash", "zsh", "run", "bin", "desktop", "appimage", "deb", "rpm", "py", "pl", "rb",
        "docm", "xlsm", "pptm", "iso", "img", "vhd", "vhdx"
    ]
    private static let archiveExtensions: Set<String> = ["zip", "gz", "7z", "rar", "tar", "xz", "bz2"]

    public static func segment(_ raw: String) -> String { segment(units: Array(raw.utf16)) }

    public static func relativePath(_ raw: String) -> [String] { relativePath(units: Array(raw.utf16)) }

    static func segment(units raw: [UInt16]) -> String {
        var units = replacingLoneSurrogates(raw).compactMap { unit -> UInt16? in
            if isInvisible(unit) { return nil }
            return forbidden.contains(unit) ? underscore : unit
        }
        units = CodeUnits.trimmed(units)
        while let last = units.last, last == dot || last == space { units.removeLast() }
        for index in units.indices {
            guard units[index] == dot else { break }
            units[index] = underscore
        }
        if units.isEmpty { units = Array("file".utf16) }
        var stem = Array(units.prefix { $0 != dot })
        while let last = stem.last, CodeUnits.isWhitespace(last) { stem.removeLast() }
        var name = String(decoding: units, as: UTF16.self)
        if reserved.contains(String(decoding: stem, as: UTF16.self).uppercased()) { name = "_" + name }
        return truncated(name, bytes: nameByteLimit)
    }

    static func relativePath(units raw: [UInt16]) -> [String] {
        let parts = raw.map { $0 == backslash ? slash : $0 }
            .split(separator: slash)
            .filter { $0 != [dot] && $0 != [dot, dot] }
            .map { segment(units: Array($0)) }
        guard !parts.isEmpty else { return ["file"] }
        let kept = parts.suffix(depthLimit)
        var total = 0
        var output = [String]()
        for part in kept.reversed() {
            total += part.utf8.count + 1
            if total > pathByteLimit { break }
            output.insert(part, at: 0)
        }
        return output.isEmpty ? [parts[parts.count - 1]] : output
    }

    public static func isRisky(_ name: String) -> Bool {
        let pieces = name.lowercased().split(separator: ".", omittingEmptySubsequences: false).map(String.init)
        guard pieces.count > 1, let last = pieces.last else { return false }
        if riskyExtensions.contains(last) { return true }
        return pieces.count > 2 && archiveExtensions.contains(last) && riskyExtensions.contains(pieces[pieces.count - 2])
    }

    static func unique(_ name: String, isTaken: (String) -> Bool) -> String? {
        guard isTaken(name) else { return name }
        let (stem, suffix) = split(name, suffixLimit: nil)
        for number in 1...9999 {
            let candidate = truncated("\(stem) (\(number))\(suffix)", bytes: nameByteLimit + 8)
            if !isTaken(candidate) { return candidate }
        }
        return nil
    }

    private static func truncated(_ name: String, bytes limit: Int) -> String {
        guard name.utf8.count > limit else { return name }
        let (stem, suffix) = split(name, suffixLimit: 16)
        return DeviceLabel.truncated(stem, units: .max, bytes: limit - suffix.utf8.count) + suffix
    }

    private static func split(_ name: String, suffixLimit: Int?) -> (stem: String, suffix: String) {
        let units = Array(name.utf16)
        guard let index = units.lastIndex(of: dot), index > 0, units.count - index <= suffixLimit ?? .max else { return (name, "") }
        return (String(decoding: units[..<index], as: UTF16.self), String(decoding: units[index...], as: UTF16.self))
    }

    private static func replacingLoneSurrogates(_ raw: [UInt16]) -> [UInt16] {
        var output = [UInt16]()
        var index = 0
        while index < raw.count {
            let unit = raw[index]
            if UTF16.isLeadSurrogate(unit), index + 1 < raw.count, UTF16.isTrailSurrogate(raw[index + 1]) {
                output += [unit, raw[index + 1]]
                index += 2
                continue
            }
            output.append(UTF16.isSurrogate(unit) ? underscore : unit)
            index += 1
        }
        return output
    }

    private static func isInvisible(_ unit: UInt16) -> Bool {
        switch unit {
        case 0..<0x20, 0x7f...0x9f, 0x200b...0x200f, 0x202a...0x202e, 0x2060...0x2069, 0xfff9...0xfffb,
             0x061c, 0xfeff, 0x00ad, 0x180e: true
        default: false
        }
    }
}
