package app.bluedotoff

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import android.os.SystemClock
import app.bluedotoff.adb.WatchClient

/** One delayed handoff per app replacement. It never starts a helper or modifies the admission history.
 * Use another ID so scheduling while the original worker finishes cannot stop/replace that worker. */
internal object UpdateRecheck {
    const val ID = 0x7b0b
    const val KEY = "updateRecovery"
    private fun prefs(c: Context) = c.getSharedPreferences("update-recheck", Context.MODE_PRIVATE)
    private fun scheduler(c: Context) = c.getSystemService(JobScheduler::class.java)

    fun key(c: Context): String? = runCatching {
        val boot = BootSession.current(c)
        if (!boot.startsWith("count:")) return null
        val mode = WatchRecoveryJob.mode(c) ?: return null
        val installed = c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime
        "$boot/$installed/$mode"
    }.getOrNull()

    @Synchronized fun pending(c: Context, key: String): Boolean =
        prefs(c).getString("waiting", null) == key &&
            scheduler(c).getPendingJob(ID)?.extras?.let {
                it.getString(KEY)==key && it.getLong(RestartRecoveryJob.GENERATION,0L)==BootFollowUp.generation(c)
            }==true

    /** Track the current replacement while the ordinary job can be shared with boot or READY.
     * This is only a hint for handling an actual timed refusal. It never authorizes a start. */
    @Synchronized fun noteReplacement(c: Context, key: String) {
        if (key != key(c) || !RestartRecoveryJob.eligible(c) || WatchClient.available(c)) return
        val p = prefs(c)
        if (p.getString("used", null) == key || p.getString("replacement", null) == key) return
        // The tagged job still works without this fallback if storage fails.
        if (!p.edit().putString("replacement", key).commit()) {
            p.edit().remove("replacement").apply()
            WatchLog.event("state","updateRecheck markerSaveFailed")
        }
    }

    @Synchronized fun sharedReplacement(c: Context): String? {
        val p = prefs(c)
        if (!p.contains("replacement") && !p.contains("waiting")) return null
        val current = key(c) ?: return null
        return current.takeIf { p.getString("replacement", null) == it || pending(c, it) }
    }

    @Synchronized fun forgetReplacement(c: Context, expected: String?) {
        if (expected != null && prefs(c).getString("replacement", null) == expected)
            prefs(c).edit().remove("replacement").apply()
    }


    enum class Result { WAITING, RETRY_SCHEDULE, DONE }
    private enum class Outcome { WAITING, SCHEDULE_REFUSED, CANCELLED, HANDED_OFF, HANDOFF_REFUSED, INELIGIBLE }

    @Synchronized fun defer(c: Context, key: String, until: Long, stopped: () -> Boolean): Result {
        val generation=BootFollowUp.generation(c)
        if (stopped() || !RestartRecoveryJob.eligible(c) || key != key(c) || WatchClient.available(c))
            return Result.DONE
        val p = prefs(c)
        if (p.getString("used", null) == key) return if (pending(c, key)) Result.WAITING else Result.DONE
        val delay = (until - SystemClock.elapsedRealtime()).coerceAtLeast(1_000L)
        val job = JobInfo.Builder(ID, ComponentName(c, RestartRecoveryJob::class.java))
            .setExtras(PersistableBundle().apply {
                putString(KEY, key)
                putLong(RestartRecoveryJob.GENERATION,generation)
            })
            .setMinimumLatency(delay)
            .apply { if (key.endsWith("/wireless")) setRequiredNetwork(RestartRecoveryJob.wifi) }
            .build()
        if (stopped()) return Result.DONE
        val joined = p.getString("replacement", null) == key
        val saved = p.edit().remove("replacement").putString("used", key).putString("waiting", key)
            .putString("outcome", Outcome.WAITING.name).commit()
        val accepted = saved && !stopped() && runCatching {
            scheduler(c).schedule(job) == JobScheduler.RESULT_SUCCESS
        }.getOrDefault(false)
        if (accepted && !stopped()) return Result.WAITING
        if (accepted) runCatching { scheduler(c).cancel(ID) }
        // Bound a retry of scheduling itself, including when preferences cannot be persisted.
        val retry = saved && !stopped() && p.getString("refused", null) != key
        val edit = p.edit().remove("waiting").putString("outcome", Outcome.SCHEDULE_REFUSED.name)
        if (retry || stopped()) edit.remove("used")
        if (retry) edit.putString("refused", key)
        if (joined && (retry || stopped())) edit.putString("replacement", key)
        return if (edit.commit() && retry) Result.RETRY_SCHEDULE else Result.DONE
    }

    /** Synchronous scheduler handoff only. The ordinary job checks current consent and admission again. */
    @Synchronized fun deliver(c: Context, extras: PersistableBundle) {
        val expected = extras.getString(KEY) ?: return
        val generation=extras.getLong(RestartRecoveryJob.GENERATION,0L)
        // Stale deliveries must not consume a newer waiting marker with the same key.
        if(generation!=BootFollowUp.generation(c))return
        val p = prefs(c)
        if (p.getString("waiting", null) != expected) return
        if (!p.edit().remove("waiting").putString("outcome", Outcome.HANDOFF_REFUSED.name).commit()) return
        val status = when {
            expected != key(c) || !RestartRecoveryJob.eligible(c) || WatchClient.available(c) -> Outcome.INELIGIBLE
            RestartRecoveryJob.schedule(c, resetTries = false, update = expected, onlyIfMissing = true, expectedGeneration = generation)
                .getOrDefault(false) -> Outcome.HANDED_OFF
            else -> Outcome.HANDOFF_REFUSED
        }
        p.edit().putString("outcome", status.name).apply()
    }

    @Synchronized fun cancel(c: Context) {
        val p = prefs(c)
        if (p.contains("replacement")) p.edit().remove("replacement").apply()
        if (!p.contains("waiting")) return
        p.edit().remove("waiting").putString("outcome", Outcome.CANCELLED.name).apply()
        runCatching { scheduler(c).cancel(ID) }
    }

    fun report(c: Context): String? = runCatching {
        val p = prefs(c)
        val outcome = Outcome.entries.firstOrNull { it.name == p.getString("outcome", null) } ?: return null
        val current = key(c)
        val pending = current != null && pending(c, current)
        "Update quota recheck pending: $pending | last outcome: ${outcome.name}"
    }.getOrNull()
}
