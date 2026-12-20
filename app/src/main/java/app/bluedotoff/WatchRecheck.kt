package app.bluedotoff

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import android.os.SystemClock
import app.bluedotoff.adb.WatchClient

/** A single non-periodic safety check, never an extension of a confirmed-death episode.
 * The token is a cancellation fence, not authority to start. Never acquire recovery/owner locks
 * under this lock. A failed reservation simply leaves the independent periodic check in place. */
internal object WatchRecheck {
    const val ID = 0x7b0c
    // An interrupted wait may be redelivered to a new process. The actual debit, in contrast,
    // is persisted atomically with the automatic-start history, even if the process dies.
    @Volatile private var active: String? = null
    private fun prefs(c: Context) = c.getSharedPreferences("watch-safety-net", Context.MODE_PRIVATE)

    @Synchronized fun schedule(c: Context, arm: WatchSafetyNetJob.Companion.Arm, until: Long?) {
        if (!WatchSafetyNetJob.wanted(c, arm.token) || WatchClient.connected()) return
        val key = java.util.UUID.randomUUID().toString()
        val delay = ((until ?: 0L) - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        val p = prefs(c)
        val ok = runCatching {
            val job = JobInfo.Builder(ID, ComponentName(c, WatchSafetyNetJob::class.java))
                .setMinimumLatency(delay)
                .setExtras(PersistableBundle().apply { putString("token", arm.token); putString("once", key) })
                .apply { if (arm.mode == "wireless") setRequiredNetwork(RestartRecoveryJob.wifi) }.build()
            active = null
            p.edit().putString("once", key).commit() &&
                c.getSystemService(JobScheduler::class.java).schedule(job) == JobScheduler.RESULT_SUCCESS
        }.getOrDefault(false)
        if (!ok) p.edit().remove("once").apply()
        p.edit().putString("recheck", if (ok) "scheduled" else "refused").apply()
    }

    @Synchronized fun cancel(c: Context, connected: Boolean = false) {
        val p = prefs(c)
        val key = p.getString("once", null) ?: return
        // Retire admission now. Cancelling our own running job on contact would also stop
        // its boot follow-up. Let that worker finish normally, still subject to onStopJob.
        val completing = connected && active == key
        active = null
        val result = when {
            connected && WatchRecoveryJob.charged(c, key) -> "contact available, slot charged"
            connected -> "contact available"
            else -> "cancelled"
        }
        p.edit().remove("once").putString("recheck", result).commit()
        if (!completing) runCatching { c.getSystemService(JobScheduler::class.java).cancel(ID) }
    }

    @Synchronized fun claim(c: Context, key: String): Boolean {
        val p = prefs(c)
        if (p.getString("once", null) != key || active != null) return false
        if (WatchRecoveryJob.charged(c, key)) {
            p.edit().remove("once").putString("recheck", "slot charged").commit()
            return false
        }
        active = key
        p.edit().putString("recheck", "checking").apply()
        return true
    }

    fun current(c: Context, key: String) = active == key && prefs(c).getString("once", null) == key

    @Synchronized fun finish(c: Context, key: String, stopped: Boolean) {
        val p = prefs(c)
        if (p.getString("once", null) != key) return
        active = null
        val result = when {
            WatchRecoveryJob.charged(c, key) -> "slot charged"
            stopped -> "stopped"
            else -> "check ended"
        }
        p.edit().remove("once").putString("recheck", result).commit()
    }

    fun report(c: Context): String {
        val last = prefs(c).getString("recheck", null)?.takeIf {
            it in setOf("scheduled", "refused", "cancelled", "checking", "check ended", "stopped", "contact available", "slot charged", "contact available, slot charged")
        } ?: return ""
        return "Last one-off safety check: $last. "
    }
}
