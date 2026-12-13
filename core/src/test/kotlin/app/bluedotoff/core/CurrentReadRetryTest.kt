package app.bluedotoff.core

import org.junit.Assert.*
import org.junit.Test

class CurrentReadRetryTest {
    @Test fun schedulesInitialAndThreeAdditionalReadsAtExactIntervals() {
        val retry = CurrentReadRetry()
        assertEquals(5_000L, retry.fail("owner/unit/revision", 0L))
        assertEquals(1, retry.pendingCount(0L))

        assertFalse(retry.ready("owner/unit/revision", 4_999L))
        assertTrue(retry.ready("owner/unit/revision", 5_000L))
        assertEquals(20_000L, retry.fail("owner/unit/revision", 5_000L))

        assertFalse(retry.ready("owner/unit/revision", 19_999L))
        assertTrue(retry.ready("owner/unit/revision", 20_000L))
        assertEquals(50_000L, retry.fail("owner/unit/revision", 20_000L))

        assertFalse(retry.ready("owner/unit/revision", 49_999L))
        assertTrue(retry.ready("owner/unit/revision", 50_000L))
        assertNull(retry.fail("owner/unit/revision", 50_000L))
        assertEquals(0, retry.pendingCount(50_000L))
        assertFalse(retry.ready("owner/unit/revision", 50_000L))
    }

    @Test fun duplicateFailureBeforeRetryAdmissionDoesNotSpendBudgetOrMoveDeadline() {
        val retry = CurrentReadRetry()
        val firstDue = retry.fail("unit", 1_000L)
        repeat(5) { assertEquals(firstDue, retry.fail("unit", 2_000L + it)) }
        assertEquals(1, retry.pendingCount(2_010L))
        assertTrue(retry.ready("unit", checkNotNull(firstDue)))
        assertEquals(21_000L, retry.fail("unit", checkNotNull(firstDue)))
    }

    @Test fun episodeRemainsCountedWhileRetryIsRunning() {
        val retry = CurrentReadRetry()
        assertEquals(5_000L, retry.fail("unit", 0L))
        assertTrue(retry.ready("unit", 5_000L))
        assertEquals(1, retry.pendingCount(5_001L))
    }

    @Test fun exhaustedKeyCannotStartAgainUntilExplicitlyCleared() {
        val retry = CurrentReadRetry()
        retry.fail("unit", 0L)
        retry.ready("unit", 5_000L); retry.fail("unit", 5_000L)
        retry.ready("unit", 20_000L); retry.fail("unit", 20_000L)
        retry.ready("unit", 50_000L); assertNull(retry.fail("unit", 50_000L))

        assertNull(retry.fail("unit", 60_000L))
        assertFalse(retry.ready("unit", 60_000L))
        assertEquals(0, retry.pendingCount(60_000L))

        retry.clear("unit")
        assertEquals(65_000L, retry.fail("unit", 60_000L))
        retry.clearAll()
        assertEquals(75_000L, retry.fail("unit", 70_000L))
    }

    @Test fun clockReversalClosesEpisodeUntilClear() {
        val retry = CurrentReadRetry()
        assertEquals(15_000L, retry.fail("unit", 10_000L))
        assertFalse(retry.ready("unit", 9_999L))
        assertEquals(0, retry.pendingCount(9_999L))
        assertNull(retry.fail("unit", 10_000L))
        assertFalse(retry.ready("unit", 10_000L))

        retry.clear("unit")
        assertEquals(5_000L, retry.fail("unit", 0L))
    }

    @Test fun episodeExpiresAtTwoMinutesAndDoesNotSilentlyRestart() {
        val retry = CurrentReadRetry()
        assertEquals(5_000L, retry.fail("unit", 0L))
        assertEquals(0, retry.pendingCount(CurrentReadRetry.MAX_LIFETIME_MS))
        assertFalse(retry.ready("unit", CurrentReadRetry.MAX_LIFETIME_MS))
        assertNull(retry.fail("unit", CurrentReadRetry.MAX_LIFETIME_MS + 1))
        assertEquals(0, retry.pendingCount(CurrentReadRetry.MAX_LIFETIME_MS + 1))

        retry.clear("unit")
        assertEquals(CurrentReadRetry.MAX_LIFETIME_MS + 5_001L,
            retry.fail("unit", CurrentReadRetry.MAX_LIFETIME_MS + 1))
    }
}
