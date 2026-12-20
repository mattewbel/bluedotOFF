package app.bluedotoff

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class NightRecapTest {
    private val seoul = ZoneId.of("Asia/Seoul")
    private fun time(s: String) = Instant.parse(s).toEpochMilli()
    private fun row(id: String, at: Long, source: ReapplySource = ReapplySource.BACKGROUND,
                    success: Boolean = true, rewrote: Boolean = true) =
        ReapplyHistoryItem(id, "demo.app", "Demo", at, success, source, rewrote)

    @Test fun countsOnlyObservedUniqueAutomaticWritesInLocalNight() {
        val start = time("2026-12-17T13:00:00Z")
        val end = time("2026-12-17T22:00:00Z")
        val now = end + 1000
        val rows = listOf(row("a", start), row("a", start),
            row("b", end - 1, ReapplySource.RESTART), row("before", start - 1),
            row("end", end), row("future", now + 1),
            row("open", start, ReapplySource.APP_OPEN), row("manual", start, ReapplySource.MANUAL),
            row("failed", start, success = false), row("check", start, rewrote = false))
        assertEquals(NightRecap(2, 2, end - 1),
            NightRecap.compute(rows, listOf(start, start, end - 1, end, now + 1), now, seoul))
    }

    @Test fun beforeSevenCapsAtNowIncludingCurrentInstant() {
        val now = time("2026-12-17T20:00:00Z")
        assertEquals(NightRecap(1, 1, now), NightRecap.compute(
            listOf(row("a", now), row("b", now + 1)), listOf(now, now + 1), now, seoul))
    }

    @Test fun localCalendarHandlesDaylightSavingTransition() {
        val zone = ZoneId.of("America/New_York")
        val start = time("2026-03-08T03:00:00Z")
        val end = time("2026-03-08T11:00:00Z")
        assertEquals(NightRecap(1, 1, start), NightRecap.compute(
            listOf(row("a", start), row("b", start - 1), row("c", end)),
            listOf(end - 1, end), end + 1000, zone))
    }

    @Test fun emptyHistoryHasNoLastHide() {
        assertEquals(NightRecap(0, 0, null), NightRecap.compute(emptyList(), emptyList(),
            time("2026-12-17T04:00:00Z"), seoul))
    }
}
