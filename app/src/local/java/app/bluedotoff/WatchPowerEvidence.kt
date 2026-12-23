package app.bluedotoff

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/** Passive, bounded context for reading a watch disconnect. Power readings do not identify its cause. */
internal object WatchPowerEvidence {
    private const val PREFS = "watch-power-evidence"
    private const val CURRENT = "current"
    private const val DISCONNECT = "disconnect"
    private const val SAMPLE_INTERVAL_MS = 60_000L
    private const val PERSIST_INTERVAL_MS = 300_000L
    private const val EXIT_LIMIT = 4
    private const val LABEL_CURRENT = "Latest confirmed authenticated contact"
    private const val LABEL_CHECKPOINT = "Last saved authenticated contact checkpoint (may lag)"
    private const val LABEL_DISCONNECT = "Contact before latest observed disconnect"

    internal class Ticket(val generation: Long, val sequence: Long, val contactAt: Long)
    internal data class PowerSample(val sampledAt: Long, val powerSave: String, val idle: String,
                                    val restricted: String, val exempt: String, val interactive: String = "unknown") {
        fun json() = JSONObject().put("sampledAt", sampledAt)
            .put("powerSave", powerSave).put("idle", idle).put("restricted", restricted).put("exempt", exempt)
            .put("interactive", interactive)
        fun same(other: PowerSample) = powerSave == other.powerSave && idle == other.idle &&
            restricted == other.restricted && exempt == other.exempt && interactive == other.interactive
    }

    private var generation = 0L
    private var latestIssuedSequence = 0L
    private var alive = false
    private var latestContactAt: Long? = null
    private var lastSampleRequestElapsed = Long.MIN_VALUE
    private var lastPersistElapsed = Long.MIN_VALUE
    private var snapshot: PowerSample? = null

    private fun prefs(context: Context) = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun read(context: Context, key: String): JSONObject? = runCatching {
        prefs(context).getString(key, null)?.let(::JSONObject)
    }.getOrNull()

    /** New authenticated owner/session boundary. Keep this short; it makes no system service calls. */
    @Synchronized fun beginSession(context: Context) {
        generation++
        latestIssuedSequence = 0
        alive = true
        latestContactAt = null
        lastSampleRequestElapsed = Long.MIN_VALUE
        lastPersistElapsed = Long.MIN_VALUE
        snapshot = null
        runCatching { prefs(context).edit().remove(CURRENT).apply() }
    }

    /** Reserve after authenticated contact is accepted while the caller holds its ownership lock. */
    @Synchronized fun reserveContact(sampleAvailable: Boolean = true): Ticket? {
        if (!alive) return null
        val elapsed = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        latestContactAt = wall
        val shouldSample = lastSampleRequestElapsed == Long.MIN_VALUE || elapsed - lastSampleRequestElapsed >= SAMPLE_INTERVAL_MS
        if (!sampleAvailable || !shouldSample) return null
        lastSampleRequestElapsed = elapsed
        return Ticket(generation, ++latestIssuedSequence, wall)
    }

    private fun observed(context: Context): PowerSample {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        fun known(value: Boolean?) = value?.let { if (it) "yes" else "no" } ?: "unknown"
        val save = runCatching { pm?.isPowerSaveMode }.getOrNull()
        val idle = runCatching { pm?.isDeviceIdleMode }.getOrNull()
        val restricted = runCatching { am?.isBackgroundRestricted }.getOrNull()
        val exempt = runCatching {
            pm?.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrNull()
        val interactive = runCatching { pm?.isInteractive }.getOrNull()
        return PowerSample(System.currentTimeMillis(), known(save), known(idle), known(restricted), known(exempt), known(interactive))
    }

    /** Power/ActivityManager reads happen outside caller locks; stale or post-death samples are discarded. */
    fun sample(context: Context, ticket: Ticket) {
        val measured = runCatching { observed(context) }.getOrNull()
        accept(context, ticket, measured)
    }

    @Synchronized internal fun accept(context: Context, ticket: Ticket, measured: PowerSample?) {
        if (!alive || ticket.generation != generation || ticket.sequence != latestIssuedSequence) return
        if (measured != null) snapshot = measured
        val old = read(context, CURRENT)
        val baseline = old?.let(::snapshotFrom)
        val changed = measured != null && (baseline == null || snapshot?.same(baseline) == false)
        val elapsed = SystemClock.elapsedRealtime()
        val checkpoint = lastPersistElapsed == Long.MIN_VALUE || elapsed - lastPersistElapsed >= PERSIST_INTERVAL_MS
        if (changed || checkpoint || old == null) {
            val current = JSONObject().put("contactAt", latestContactAt ?: ticket.contactAt)
            snapshot?.let { current.put("power", it.json()) }
            runCatching { prefs(context).edit().putString(CURRENT, current.toString()).apply() }
            lastPersistElapsed = elapsed
        }
    }

    private fun snapshotFrom(obj: JSONObject): PowerSample? = runCatching {
        val p = obj.getJSONObject("power")
        fun state(key: String) = p.optString(key).takeIf { it == "yes" || it == "no" || it == "unknown" } ?: "unknown"
        val sampledAt = p.optLong("sampledAt").takeIf { it > 0 } ?: return null
        PowerSample(sampledAt, state("powerSave"), state("idle"), state("restricted"), state("exempt"), state("interactive"))
    }.getOrNull()

    /** Freeze only this session's last accepted contact and invalidate in-flight samples. */
    @Synchronized fun died(context: Context) {
        generation++
        alive = false
        val contactAt = latestContactAt
        val currentPower = snapshot
        val frozen = JSONObject().put("observedAt", System.currentTimeMillis()).put("contactAt", contactAt ?: JSONObject.NULL)
        currentPower?.let { frozen.put("power", it.json()) }
        runCatching {
            prefs(context).edit().putString(DISCONNECT, frozen.toString()).remove(CURRENT).apply()
        }
        latestContactAt = null
    }

    private fun time(at: Long?): String = at?.let { WatchDiagnostics.age(it) } ?: "unknown"

    private fun queryExitHistory(context: Context): JSONArray {
        val out = JSONArray()
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return out
            // Explicit report action only. Filter to the exact main app process and app UID.
            val ownUid = Process.myUid()
            am.getHistoricalProcessExitReasons(context.packageName, 0, EXIT_LIMIT).orEmpty()
                .filter { belongsToMainAppExit(it.realUid, ownUid, it.processName, context.packageName) }
                .take(EXIT_LIMIT).forEach { info ->
                    out.put(JSONObject().put("at", info.timestamp).put("reason", safeExitReason(info.reason)))
                }
        }
        return out
    }

    internal fun belongsToMainAppExit(realUid: Int, appUid: Int, processName: String?, packageName: String) =
        realUid == appUid && processName == packageName

    internal fun safeExitReason(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "self exit"
        ApplicationExitInfo.REASON_SIGNALED -> "signal"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency died"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "resource limit"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user requested"
        ApplicationExitInfo.REASON_USER_STOPPED -> "user stopped"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "package updated"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "package state changed"
        else -> "other"
    }

    fun report(context: Context): String = buildString {
        appendLine("Power context (passive observations; not proof of Samsung sleep-list membership or a disconnect cause):")
        synchronized(WatchPowerEvidence) {
            val checkpoint = if (alive) null else read(context, CURRENT)
            if (checkpoint != null) appendContact(LABEL_CHECKPOINT, checkpoint)
            else appendContact(LABEL_CURRENT, latestContactAt, if (alive) snapshot else null)
            val disconnect = read(context, DISCONNECT)
            disconnect?.optLong("observedAt")?.takeIf { it > 0 }?.let {
                appendLine("Last authenticated helper disconnect observed ${time(it)}")
            }
            appendContact(LABEL_DISCONNECT, disconnect)
        }
        val exits = queryExitHistory(context)
        if (exits.length() == 0) appendLine("Other main app-process exit history: unavailable or no records")
        else {
            appendLine("Recent other main app-process exits (events are separate from helper disconnect; no cause attribution):")
            for (i in 0 until minOf(EXIT_LIMIT, exits.length())) {
                val row = exits.optJSONObject(i) ?: continue
                appendLine("- ${time(row.optLong("at").takeIf { it > 0 })}: ${row.optString("reason", "unknown")}")
            }
        }
    }

    private fun StringBuilder.appendContact(label: String, obj: JSONObject?) {
        if (obj == null) { appendLine("$label: unknown"); return }
        appendContact(label, obj.optLong("contactAt").takeIf { it > 0 }, snapshotFrom(obj))
    }

    private fun StringBuilder.appendContact(label: String, contactAt: Long?, power: PowerSample?) {
        if (contactAt == null && power == null) { appendLine("$label: unknown"); return }
        if (contactAt != null) appendLine("$label, ${time(contactAt)}")
        val sample = power
        if (sample == null) appendLine("  power state: unknown (no sample in this session)")
        else appendLine("  sampled ${time(sample.sampledAt)}: power save ${sample.powerSave}, device idle ${sample.idle}, background restricted ${sample.restricted}, battery-optimization exempt ${sample.exempt}, interactive at sample ${sample.interactive}")
    }
}
