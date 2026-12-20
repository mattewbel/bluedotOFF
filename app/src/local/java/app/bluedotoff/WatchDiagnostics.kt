package app.bluedotoff

import android.content.Context
import app.bluedotoff.core.Entry
import app.bluedotoff.core.TargetState
import app.bluedotoff.core.WatchPolicy
import app.bluedotoff.core.WatchEngine
import org.json.JSONArray
import org.json.JSONObject

/** One restart batch. Times refer to successful result callbacks after verification, not screen pixels or setter calls. */
internal class RestartTiming(private val elapsed:()->Long=android.os.SystemClock::elapsedRealtime) {
    private val start=elapsed()
    private val verified=mutableListOf<Long>()
    var historyMs=0L
    fun confirmed(){verified+=(elapsed()-start).coerceAtLeast(0)}
    fun snapshot(total:Int,successful:Int):JSONObject {
        val result=JSONObject().put("at",System.currentTimeMillis()).put("total",total).put("ok",successful)
            .put("writeRows",verified.size).put("elapsed",(elapsed()-start).coerceAtLeast(0)).put("history",historyMs)
        if(verified.isNotEmpty()){
            result.put("first",verified.first()).put("half",verified[(verified.size-1)/2])
                .put("p95",verified[(verified.size*95-1)/100]).put("last",verified.last())
        }
        return result
    }
}

/** Small on-device, privacy-safe history for diagnosing background-watch lifecycle reports. */
internal object WatchDiagnostics {
    // Support messages disclose coarse ages, including for older records. The stored clocks
    // remain local so previous versions and in-process ordering still work.
    internal fun age(at: Long, now: Long = System.currentTimeMillis()): String {
        if (at <= 0 || at > now) return "unknown time"
        return when ((now - at) / 60_000L) {
            0L -> "under 1 min ago"
            in 1L..4L -> "1-4 min ago"
            in 5L..14L -> "5-14 min ago"
            in 15L..59L -> "15-59 min ago"
            in 60L..359L -> "1-5 h ago"
            in 360L..1439L -> "6-23 h ago"
            else -> "at least 1 day ago"
        }
    }

    private const val PREFS = "watch-diagnostics"
    private const val KEY_EVENTS = "events"
    private const val KEY_WORK = "last_work"
    private const val KEY_OPEN_WORK = "last_open_work"
    private const val KEY_LAST_WRITE = "last_successful_write"
    private const val LIMIT = 10
    private const val MAX_COUNT = 9999
    private val openReasons = listOf("pending", "restore", "permissionState", "locked", "manual", "unverified", "other")
    private val watchReasons = listOf("members", "notEligible", "install", "boot", "firmware", "scope", "permission", "otherPermissionState", "group")

    // Only fixed keys and bounded numbers cross the storage boundary. Empty sets leave the
    // previous observation intact, and the report always identifies its age.
    private fun saveHolds(context:Context, key:String, allowed:List<String>, counts:Map<String,Int>) {
        val row=JSONObject().put("at",System.currentTimeMillis())
        var nonempty=false
        for(reason in allowed){
            val count=(counts[reason]?:0).coerceIn(0,MAX_COUNT)
            if(count>0){row.put(reason,count);nonempty=true}
        }
        if(nonempty)context.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            .edit().putString(key,row.toString()).apply()
    }

    fun openHolds(context:Context, entries:List<Entry>, pending:Set<String>) {
        runCatching {
            val counts=mutableMapOf<String,Int>()
            for(e in entries){
                if(!e.enabled||e.managementExcluded)continue
                val reason=when {
                    e.restoreRequested -> "restore"
                    e.identity.packageName in pending -> "pending"
                    e.state==TargetState.APPLIED&&e.settlingVerified -> continue
                    e.state in setOf(TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE,TargetState.PENDING_SHOW) -> "pending"
                    WatchPolicy.eligible(e)||e.needsReapply -> continue
                    e.state==TargetState.FAILED_ROLLBACK -> "locked"
                    e.state==TargetState.UNSUPPORTED_STATE -> "permissionState"
                    e.manualHold -> "manual"
                    !e.settlingVerified -> "unverified"
                    else -> "other"
                }
                counts[reason]=((counts[reason]?:0)+1).coerceAtMost(MAX_COUNT)
            }
            saveHolds(context,"last_open_holds",openReasons,counts)
        }
    }

    fun watchHolds(context:Context, reasons:Map<String,Int>) {
        runCatching { saveHolds(context,"last_watch_holds",watchReasons,reasons) }
    }

    private fun holdReport(context:Context,key:String,allowed:List<String>,label:String):String?=runCatching {
        val raw=context.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getString(key,null)
            ?:return@runCatching null
        val row=JSONObject(raw)
        val counts=allowed.mapNotNull { reason ->
            val n=(row.opt(reason) as? Number)?.toLong()?.coerceIn(0,MAX_COUNT.toLong())?:0L
            if(n>0)"$reason=$n" else null
        }
        if(counts.isEmpty())null else "$label (last nonempty observation, ${age(row.optLong("at"))}): ${counts.joinToString(", ")}."
    }.getOrNull()

    /** Only fixed lifecycle facts are stored; callers cannot attach package names or arbitrary text. */
    enum class Event(val label: String) {
        START_FAILED("Watch start failed (legacy record; multiple reports may refer to one attempt)"),
        RESTART_REQUESTED("A watch start was requested while previous helper contact was outstanding"),
        INIT_FAILED("Watch initialization failed"),
        CONTACT_UNCONFIRMED("Helper contact could not be confirmed"),
        CONTACT_DELAYED("Expected helper contact was delayed"),
        BINDER_DIED("Active helper connection died"),
        ACTIVE_REFUSED("App asked its active helper to exit"),
        SWITCH_DISABLED("Watch turned off from the background watch switch"),
        UNINSTALL_DISABLED("Watch turned off for restore before uninstalling"),
        APP_UPDATED("App updated"),
        USB_OFF("USB debugging reported off"),
        USB_UNKNOWN("USB debugging state could not be read"),
        UNOWNED_USB_UNKNOWN("Unowned helper contact refused while USB debugging state was unavailable"),
        BOOT("Phone restarted"),
        ATTACH_SAME("Existing helper Binder linked"),
        ATTACH_NEW("New helper Binder linked")
    }

    private data class Item(val at: Long, val event: Event)

    /** Best-effort only: a diagnostic storage error must never affect normal app behavior. */
    @Synchronized fun record(context: Context, event: Event) {
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val items = decode(prefs.getString(KEY_EVENTS, null)).toMutableList()
            items += Item(System.currentTimeMillis(), event)
            val json = JSONArray().apply {
                items.takeLast(LIMIT).forEach { item ->
                    put(JSONObject().put("at", item.at).put("event", item.event.name))
                }
            }
            prefs.edit().putString(KEY_EVENTS, json.toString()).apply()
        }
    }

    /** Saves only totals from the most recent completed watch work, never per-app details. */
    fun watchWork(context: Context, checked: Int, rewritten: Int) {
        runCatching {
            val now = System.currentTimeMillis()
            val json = JSONObject().put("at", now).put("countsInitialReads", true)
                .put("checked", checked.coerceAtLeast(0)).put("rewritten", rewritten.coerceAtLeast(0))
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val edit = prefs.edit().putString(KEY_WORK, json.toString())
            if (rewritten > 0) edit.putString(KEY_LAST_WRITE, JSONObject().put("at", now).put("count", rewritten).toString())
            edit.apply()
        }
    }

    /** App-open reapply has a different meaning: checked counts only apps verified as complete. */
    fun openWork(context: Context, checked: Int, rewritten: Int) {
        runCatching {
            val now = System.currentTimeMillis()
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val edit = prefs.edit().putString(KEY_OPEN_WORK, JSONObject().put("at", now)
                .put("checked", checked.coerceAtLeast(0)).put("rewritten", rewritten.coerceAtLeast(0)).toString())
            if (rewritten > 0) edit.putString(KEY_LAST_WRITE, JSONObject().put("at", now).put("count", rewritten).toString())
            edit.apply()
        }
    }

    fun restartWork(context: Context, timing: RestartTiming, total: Int, successful: Int) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit()
                .putString("last_restart_batch",timing.snapshot(total,successful).toString()).apply()
        }
    }

    // Only numeric fields pass from storage to the support report. One run can have several batches.
    private fun restartReport(context: Context):String?=runCatching {
        val stored=context.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            .getString("last_restart_batch",null)?:return@runCatching null
        val row=JSONObject(stored)
        val at=WatchDiagnostics.age(row.getLong("at"))
        val writes=row.getInt("writeRows")
        val times=if(writes==0)"none" else listOf("first","half","p95","last").joinToString("/"){row.getLong(it).toString()}
        "Latest restart/update batch ($at): verified ${row.getInt("ok")}/${row.getInt("total")} apps, ${row.getLong("elapsed")} ms including display history ${row.getLong("history")} ms. "+
            "Confirmed rewritten app results: $writes, first/p50/p95/last from batch start (ms): $times."
    }.getOrNull()

    /** Keep only the last completed retry summary. No package, UID or free-form data. */
    fun verificationRetry(context:Context,summary:WatchEngine.RetrySummary) {
        runCatching {
            val row=JSONObject().put("at",System.currentTimeMillis()).put("waits",summary.waits)
                .put("plannedMs",summary.plannedMs).put("attempts",summary.attempts).put("verified",summary.verified)
            context.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit()
                .putString("last_verification_retry",row.toString()).apply()
        }
    }

    private fun retryReport(context:Context):String?=runCatching {
        val value=context.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            .getString("last_verification_retry",null)?:return@runCatching null
        val row=JSONObject(value)
        val at=WatchDiagnostics.age(row.getLong("at"))
        "Latest watch verification retry ($at), waits="+row.getInt("waits")+
            ", planned wait (ms)="+row.getLong("plannedMs")+", attempts="+row.getInt("attempts")+
            ", verified="+row.getBoolean("verified")
    }.getOrNull()

    /** English text suitable for the user's existing support email and clipboard. */
    fun report(context: Context): String = listOfNotNull(legacyReport(context),restartReport(context),retryReport(context),
        holdReport(context,"last_open_holds",openReasons,"App-open holds"),
        holdReport(context,"last_watch_holds",watchReasons,"Watch skips"),
        WatchEvidence.report(context).ifEmpty { "Build 70+ watch evidence: no start or exit evidence recorded." },
        runCatching { WatchNotification.lastStopNoticeOutcome(context) }.getOrNull(),
        runCatching { WatchPowerEvidence.report(context).trimEnd() }.getOrNull())
        .filter { it.isNotEmpty() }.joinToString("\n")

    private fun legacyReport(context: Context): String = runCatching {
        val items = decode(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_EVENTS, null))
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val work = runCatching { JSONObject(prefs.getString(KEY_WORK, null) ?: "") }.getOrNull()
        val openWork = runCatching { JSONObject(prefs.getString(KEY_OPEN_WORK, null) ?: "") }.getOrNull()
        val lastWrite = runCatching { JSONObject(prefs.getString(KEY_LAST_WRITE, null) ?: "") }.getOrNull()
        buildString {
            appendLine("Background watch local history (latest $LIMIT events; stored on this device; approximate ages)")
            if (work == null) appendLine("Latest background watch pass: not recorded")
            else {
                val unit = if (work.optBoolean("countsInitialReads")) "apps read" else "apps with verification snapshots"
                appendLine("Latest background watch pass (${WatchDiagnostics.age(work.optLong("at"))}): ${work.optInt("checked").coerceAtLeast(0)} $unit; ${work.optInt("rewritten").coerceAtLeast(0)} successful writes")
            }
            if (openWork == null) appendLine("Latest app-open automatic reapply: not recorded")
            else appendLine("Latest app-open automatic reapply (${WatchDiagnostics.age(openWork.optLong("at"))}): ${openWork.optInt("checked").coerceAtLeast(0)} apps verified complete; ${openWork.optInt("rewritten").coerceAtLeast(0)} successful writes")
            if (lastWrite != null && lastWrite.optLong("at") > 0 && lastWrite.optInt("count") > 0)
                appendLine("Last successful write (${WatchDiagnostics.age(lastWrite.optLong("at"))}): ${lastWrite.optInt("count")} apps")
            if (items.isEmpty()) append("No watch events recorded yet.")
            else items.forEach { append(age(it.at)).append("  ").appendLine(it.event.label) }
        }.trimEnd()
    }.getOrElse { "Background watch local history is unavailable." }

    private fun decode(raw: String?): List<Item> = runCatching {
        if (raw.isNullOrBlank()) return emptyList()
        val json = JSONArray(raw)
        (0 until json.length()).mapNotNull { index ->
            val row = json.optJSONObject(index) ?: return@mapNotNull null
            val at = row.optLong("at", -1L).takeIf { it > 0 } ?: return@mapNotNull null
            val event = runCatching { Event.valueOf(row.optString("event")) }.getOrNull() ?: return@mapNotNull null
            Item(at, event)
        }.takeLast(LIMIT)
    }.getOrDefault(emptyList())
}
