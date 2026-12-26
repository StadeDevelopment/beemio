import Foundation

enum DeviceLabel {
    static let unitLimit = 32
    static let pairingByteLimit = 64
    static let ringByteLimit = 128
    static let platformLimit = 16
    static let fallback = "Device"

    static func outgoing(_ label: String) -> String {
        truncated(label, units: unitLimit, bytes: pairingByteLimit)
    }

    static func platform(_ name: String) -> String {
        truncated(name, units: platformLimit, bytes: pairingByteLimit)
    }

    static func incoming(_ bytes: Data) -> String {
        let text = String(decoding: bytes, as: UTF8.self)
        let kept = String(String.UnicodeScalarView(text.unicodeScalars.filter { $0.value >= 0x20 && $0.value != 0x7f }))
        let trimmed = CodeUnits.trimmed(Array(kept.utf16))
        return trimmed.isEmpty ? fallback : String(decoding: trimmed, as: UTF16.self)
    }

    static func truncated(_ text: String, units: Int, bytes: Int) -> String {
        var output = String.UnicodeScalarView()
        var usedUnits = 0
        var usedBytes = 0
        for scalar in text.unicodeScalars {
            usedUnits += UTF16.width(scalar)
            usedBytes += UTF8.width(scalar)
            guard usedUnits <= units, usedBytes <= bytes else { break }
            output.append(scalar)
        }
        return String(output)
    }
}

enum CodeUnits {
    static func isWhitespace(_ unit: UInt16) -> Bool {
        switch unit {
        case 0x09...0x0d, 0x1c...0x20, 0xa0, 0x1680, 0x2000...0x200a, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000: true
        default: false
        }
    }

    static func trimmed(_ units: [UInt16]) -> [UInt16] {
        guard let first = units.firstIndex(where: { !isWhitespace($0) }),
              let last = units.lastIndex(where: { !isWhitespace($0) })
        else { return [] }
        return Array(units[first...last])
    }
}
