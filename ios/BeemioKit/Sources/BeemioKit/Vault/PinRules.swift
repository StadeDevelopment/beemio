import Foundation

public enum PinProblem: Equatable, Sendable {
    case length
    case notDigits
    case sameAsPin
    case wrongPin
    case lockedOut
    case unavailable
}

public enum PinRules {
    public static let lengths = 6...16
    private static let waits: [Int: Int64] = [3: 5, 4: 15, 5: 30, 6: 60, 7: 300, 8: 900, 9: 3600]

    public static func problem(with pin: String) -> PinProblem? {
        guard lengths.contains(pin.utf16.count) else { return .length }
        return pin.utf16.allSatisfy { (0x30...0x39).contains($0) } ? nil : .notDigits
    }

    static func lockoutSeconds(afterFailures failures: Int) -> Int64 {
        failures >= 10 ? 86_400 : waits[failures] ?? 0
    }
}
