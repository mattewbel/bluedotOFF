package app.bluedotoff.adb

/** Helper-main-thread hint only. Never authorizes a write or replaces the normal trailing checks.
 * A package/configuration event must not consume a later real permission event's fast opportunity.
 * The fixed gap also limits callbacks caused by our own setter, independently of window resets. */
internal class WatchPermissionSignals(private val gapMs:Long=3_000) {
    private val last=mutableMapOf<String,Long>()
    fun offer(changed:Set<String>,targets:Set<String>,now:Long):Set<String> {
        last.keys.retainAll(targets)
        val immediate=changed.filterTo(linkedSetOf()){name->
            name in targets && last[name]?.let{now>=it && now-it>=gapMs}!=false
        }
        immediate.forEach{last[it]=now}
        return immediate
    }
}
