package dev.stade.beemio.security

const val PIN_MIN = 6
const val PIN_MAX = 16
private val LOCKOUT_SECONDS = mapOf(3 to 5L, 4 to 15L, 5 to 30L, 6 to 60L, 7 to 300L, 8 to 900L, 9 to 3600L)
private const val LOCKOUT_MAX_SECONDS = 86_400L

enum class PinProblem { Length, NotDigits, SameAsPin, WrongPin, LockedOut, Storage }

object PinRules {
    fun check(pin: String): PinProblem? {
        if (pin.length !in PIN_MIN..PIN_MAX) return PinProblem.Length
        if (!pin.all { it in '0'..'9' }) return PinProblem.NotDigits
        return null
    }

    fun lockoutSecondsAfter(failures: Int): Long =
        if (failures >= 10) LOCKOUT_MAX_SECONDS else LOCKOUT_SECONDS[failures] ?: 0L
}
