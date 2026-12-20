package app.bluedotoff

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** Observed events in the previous local night. Counts do not imply continuous monitoring. */
internal data class NightRecap(val hides: Int, val links: Int, val lastHideAt: Long?) {
    companion object {
        fun compute(
            rows: List<ReapplyHistoryItem>,
            links: List<Long>,
            now: Long = System.currentTimeMillis(),
            zone: ZoneId = ZoneId.systemDefault()
        ): NightRecap {
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val start = today.minusDays(1).atTime(LocalTime.of(22, 0)).atZone(zone).toInstant().toEpochMilli()
            val end = today.atTime(LocalTime.of(7, 0)).atZone(zone).toInstant().toEpochMilli()
            fun inNight(at: Long) = at >= start && at < end && at <= now
            val hides = rows.asSequence().filter {
                it.success && it.rewrote && (it.source == ReapplySource.BACKGROUND || it.source == ReapplySource.RESTART) && inNight(it.at)
            }.distinctBy { it.id }.toList()
            return NightRecap(hides.size, links.filter(::inNight).distinct().size, hides.maxOfOrNull { it.at })
        }
    }
}
