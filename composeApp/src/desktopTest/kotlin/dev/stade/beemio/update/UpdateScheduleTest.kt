package dev.stade.beemio.update

import dev.stade.beemio.service.isUpdateCheckDue
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UpdateScheduleTest {

    @Test
    fun aLastCheckInTheFutureDoesNotStopChecking() {
        val day = 24 * 3600L
        assertTrue(isUpdateCheckDue(last = 0, now = 10 * day))
        assertTrue(isUpdateCheckDue(last = 9 * day, now = 10 * day))
        assertFalse(isUpdateCheckDue(last = 10 * day - 60, now = 10 * day))
        assertTrue(isUpdateCheckDue(last = 400 * day, now = 10 * day))
    }
}
