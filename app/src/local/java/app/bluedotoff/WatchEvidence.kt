package app.bluedotoff

import android.content.Context
import app.bluedotoff.adb.WatchExitReason
import app.bluedotoff.adb.WatchPhase
import app.bluedotoff.core.LocalAdbState
import org.json.JSONArray
import org.json.JSONObject

/** Diagnostic-only histories with independent retention. IDs join the two sides locally, never in mail. */
internal object WatchEvidence {
    enum class Origin { VISIT, AUTOMATIC, DEATH, RESTART, SHIZUKU_READY, PERIODIC, RECHECK }
    private val idPattern = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
    private val hostStages = LocalAdbState.entries.map { it.name }.toSet() + setOf(
        "WIRELESS_REQUIRED", "WIRELESS_ENABLE_REFUSED", "WIRELESS_ENABLE_FAILED", "WIRELESS_PREPARATION",
        "RESIDENT_LAUNCH", "LAUNCH_CLEANUP", "HANDSHAKE_TIMEOUT", "HANDSHAKE_WAIT", "HANDSHAKE_UNAVAILABLE","VISIT_ENDED",
        "USB_OFF","USB_UNREADABLE")
    val helperStages = setOf("PROFILE", "PACKAGE_CALLBACK", "PROCESS_CALLBACK", "CLIENT_HANDSHAKE")
    private val errorKinds = setOf("SECURITY", "REMOTE", "REFLECTION", "IO", "STATE", "OTHER")
    private val exitReasons = WatchExitReason.entries.map { it.name }.toSet()
    private val gates = setOf("USB_OFF", "USB_UNREADABLE", "WIFI_DISCONNECTED", "SCREEN_NOT_ACTIVE",
        "SHIZUKU_MISSING", "SHIZUKU_OFF", "SHIZUKU_ROOT", "SHIZUKU_NOT_ALLOWED", "AUTO_RECOVERY_PAUSED")
    private const val LIMIT = 12

    private fun prefs(c: Context) = c.getSharedPreferences("watch-evidence", Context.MODE_PRIVATE)
    private fun rows(c: Context, key: String): List<JSONObject> {
        val raw = prefs(c).getString(key, null) ?: return emptyList()
        val array = JSONArray(raw)
        return (maxOf(0, array.length() - LIMIT) until array.length()).mapNotNull { array.optJSONObject(it) }
    }

    @Synchronized private fun update(c: Context, key: String, id: String, edit: (JSONObject) -> Unit) {
        if (!idPattern.matches(id)) return
        runCatching {
            val rows = runCatching { rows(c, key) }.getOrDefault(emptyList()).toMutableList()
            val row = rows.find { it.optString("id") == id } ?: JSONObject().put("id", id)
                .put("at", System.currentTimeMillis()).also { rows.add(it) }
            edit(row)
            // Repeated deliberate stops must not displace the two most recent observed deaths.
            val keep = if (key=="exits" && rows.size>LIMIT) {
                val deaths=rows.filter { it.optBoolean("died") }.takeLast(2)
                val recent=rows.filterNot { it in deaths }.takeLast(LIMIT-deaths.size)
                rows.filter { it in deaths || it in recent }
            } else rows.takeLast(LIMIT)
            prefs(c).edit().putString(key, JSONArray(keep).toString()).apply()
        }
    }

    // Diagnostic hints only. Never use a receipt for ownership, work authorization or quotas.
    fun phase(c: Context, id: String, phase: WatchPhase) = update(c,"starts",id) {
        if (!it.has(phase.name)) it.put(phase.name,System.currentTimeMillis())
    }
    fun admitted(c: Context, id: String, origin: Origin, shizuku: Boolean, charged: Boolean) =
        update(c,"starts",id) {
            it.put("origin",origin.name).put("shizuku",shizuku).put("charged",charged)
        }
    fun entered(c: Context, id: String, stage: String) {
        if (stage in hostStages) update(c, "starts", id) { it.put("entered", stage) }
    }
    fun hostFailure(c: Context, id: String, stage: String) {
        if (stage in hostStages) update(c, "starts", id) { it.put("host", stage) }
    }
    fun helperFailure(c: Context, id: String, stage: String, errorKind: String, external: Boolean=false) {
        if (stage in helperStages) update(c, "starts", id) {
            it.put("helper", stage).put("error", errorKind.takeIf { kind -> kind in errorKinds } ?: "OTHER")
            if (external) it.put("external", true)
        }
    }
    fun attached(c: Context, id: String, external: Boolean=false) = update(c, "starts", id) {
        it.put("attached", true).put("linkedAt",System.currentTimeMillis())
        if (external) it.put("external", true)
    }
    fun refused(c: Context, id: String) = update(c, "starts", id) { it.put("refused", true) }
    fun availableAfterStart(c: Context, id: String) = update(c, "starts", id) { it.put("available", true) }
    private fun JSONObject.link(attempt: String) { if(idPattern.matches(attempt)) put("launch",attempt) }
    fun exit(c: Context, id: String, reason: String, attempt: String="") {
        if (reason in exitReasons) update(c, "exits", id) {
            if (!it.has("reason")) it.put("reason", reason)
            it.link(attempt)
        }
    }
    fun died(c: Context, id: String, attempt: String="") = update(c, "exits", id) {
        it.put("died",true)
        it.link(attempt)
    }
    fun stopRequested(c: Context, id: String, reason: WatchNotification.Reason, attempt: String) = update(c,"exits",id) {
        it.put("request",reason.name)
        it.link(attempt)
    }

    // Discard obsolete or unrecognized reasons before trimming the small history.
    private fun holds(c: Context): List<JSONObject> = runCatching {
        rows(c,"pauses").filter { row ->
            WatchRecoveryJob.Reason.entries.any { it!=WatchRecoveryJob.Reason.INELIGIBLE && it.name==row.optString("reason") }
        }
    }.getOrDefault(emptyList())

    @Synchronized fun blocked(c: Context, gate: String, block: WatchRecoveryJob.Block? = null) {
        if (gate !in gates || block?.reason == WatchRecoveryJob.Reason.INELIGIBLE) return
        runCatching {
            val prefs=prefs(c)
            val now=System.currentTimeMillis()
            val reason=block?.reason?.name
            val delay=block?.untilElapsed?.let { (it-android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0) }
            if (prefs.getString("gate",null)!=gate || prefs.getString("gateReason",null)!=reason ||
                now-prefs.getLong("gateAt",0) !in 0L..59_999L) {
                val edit=prefs.edit()
                if (gate=="AUTO_RECOVERY_PAUSED" && reason!=null) {
                    val recent=holds(c).takeLast(3)
                    val entry=JSONObject().put("when",now).put("reason",reason).put("ms",delay?:-1L)
                    edit.putString("pauses",JSONArray(recent+entry).toString())
                }
                edit.putString("gate",gate).putLong("gateAt",now).putString("gateReason",reason)
                    .putLong("gateDelay",delay?:-1L).apply()
            }
        }
    }

    // Approximate offsets from the first recorded event, not measured process lifetimes.
    private fun offset(start: JSONObject, at: Long): String {
        val base=start.optLong("at")
        if (base<=0 || at<base) return ""
        val seconds=(at-base)/1000
        return when {
            seconds<60 -> " +$seconds s"
            seconds<86_400 -> " +"+(seconds/60)+" min"
            else -> " +1 day or more"
        }
    }

    /** The retained authentication receipts can describe events, never gap-free uptime. */
    @Synchronized internal fun linkTimes(c:Context):List<Long> = rows(c,"starts")
        .filter{it.optBoolean("attached")}.map{it.optLong("linkedAt")}.filter{it>0}

    @Synchronized fun report(c: Context): String = runCatching {
        buildString {
            val now=System.currentTimeMillis()
            val starts=rows(c,"starts")
            for (row in rows(c, "exits")) {
                val reason = row.optString("reason").takeIf { it in exitReasons }
                append("Helper exit: ").append(WatchDiagnostics.age(row.optLong("at"),now)).append(" | ")
                val launch=row.optString("launch")
                val start=if (idPattern.matches(launch)) starts.indexOfFirst { it.optString("id")==launch } else -1
                if(start>=0) append("start #").append(start+1).append(offset(starts[start],row.optLong("at"))).append("; ")
                if (row.optBoolean("died")) append("active Binder died; ")
                WatchNotification.Reason.entries.find { it.name==row.optString("request") }?.let {
                    append("app requested stop (${it.name}); ")
                }
                appendLine(reason?.let { "helper reported $it" } ?: "no helper exit reason received")
            }
            for ((index,row) in starts.withIndex()) {
                append("Start attempt: #").append(index+1).append(" | ").append(WatchDiagnostics.age(row.optLong("at"),now))
                if(row.optBoolean("external"))append(" | external launch")
                Origin.entries.firstOrNull { it.name==row.optString("origin") }?.let {
                    append(" | ").append(it.name).append(if(row.optBoolean("shizuku")) " Shizuku" else " direct")
                    append(" | auto slot charged=").append(row.optBoolean("charged"))
                }
                row.optString("entered").takeIf { it in hostStages }?.let { append(" | entered $it") }
                row.optString("host").takeIf { it in hostStages }?.let { append(" | app: $it") }
                row.optString("helper").takeIf { it in helperStages }?.let { append(" | helper: $it") }
                row.optString("error").takeIf { it in errorKinds }?.let { append(" ($it)") }
                if (row.optBoolean("refused")) append(" | app declined initial contact")
                if (row.optBoolean("attached")) {
                    append(" | Binder linked")
                    if(row.has("linkedAt"))append(offset(row,row.optLong("linkedAt")))
                }
                else if (row.optBoolean("available")) append(" | app observed an available helper")
                else if (!row.has("host") && !row.has("helper") && !row.optBoolean("refused")) {
                    append(" | outcome not recorded")
                }
                for(phase in WatchPhase.entries)if(row.has(phase.name))
                    append(" | ").append(phase.name).append(offset(row,row.optLong(phase.name)))
                appendLine()
            }
            if(starts.isNotEmpty())appendLine("Offsets are approximate, relative to the first record for each start. Clock changes may affect them.")
            if(starts.any { it.optBoolean("attached") })appendLine("Helper replies are best-effort receipts. Missing receipts do not prove failure.")
            // 114 could label an obsolete request as a budget hold. Keep genuine older holds.
            prefs(c).getString("gate", null)?.takeIf { it in gates }?.let {
                if (it=="AUTO_RECOVERY_PAUSED" && prefs(c).all["gateReason"]==WatchRecoveryJob.Reason.INELIGIBLE.name)
                    return@let
                appendLine("Last start blocked before launch: ${WatchDiagnostics.age(prefs(c).getLong("gateAt", 0),now)} | $it")
                if (it=="AUTO_RECOVERY_PAUSED") runCatching {
                    val p=prefs(c)
                    val reason=WatchRecoveryJob.Reason.entries.firstOrNull { r->r.name==p.getString("gateReason",null) }
                    val delay=p.getLong("gateDelay",-1)
                    if (reason!=null) {
                        append("Automatic start pause: ").append(reason.name)
                        if (delay in 0L..86_400_000L) append(" | minimum wait at decision: ").append(delay).append(" ms")
                        appendLine()
                    }
                }
            }
            for(entry in holds(c).takeLast(4)){
                val reason=WatchRecoveryJob.Reason.valueOf(entry.getString("reason"))
                append("Recent automatic hold: ").append(WatchDiagnostics.age(entry.optLong("when"),now)).append(" | ").append(reason.name)
                entry.optLong("ms",-1L).takeIf { it in 0..86_400_000L }?.let { append(" | wait at decision ").append(it).append(" ms") }
                appendLine()
            }
            UpdateRecheck.report(c)?.let { appendLine(it) }
        }.trimEnd()
    }.getOrDefault("Detailed watch evidence unavailable.")
}
