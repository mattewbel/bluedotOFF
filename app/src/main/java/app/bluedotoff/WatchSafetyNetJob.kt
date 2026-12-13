package app.bluedotoff

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.PersistableBundle
import android.os.SystemClock
import app.bluedotoff.adb.WatchClient
import java.util.concurrent.atomic.AtomicBoolean

/** SPECIAL BUILD ONLY. A regular OS check, not proof of death or a recovery-time guarantee.
 * Armed by a verified helper using the process-lifetime owner lock. Never touches the journal. */
class WatchSafetyNetJob : JobService() {
    companion object {
        const val ID = 0x7b0a
        internal const val INTERVAL = 15 * 60_000L
        internal const val CONTACT_GRACE = 90_000L
        private val lock = Any()
        private var coldDeadline = 0L // uptime, shared by the periodic job and Shizuku READY in this process
        private var scheduledToken: String? = null // avoid scheduler IPC on healthy minute contacts
        internal data class Arm(val token: String, val boot: String, val mode: String)
        private fun prefs(c: Context) = c.getSharedPreferences("watch-safety-net", Context.MODE_PRIVATE)
        internal fun arm(c: Context): Arm? {
            val p = prefs(c)
            return p.getString("token", null)?.let { Arm(it, p.getString("boot", "").orEmpty(), p.getString("mode", "").orEmpty()) }
        }
        internal fun wanted(c: Context, token: String): Boolean = arm(c)?.let {
            it.token == token && it.boot == BootSession.current(c) && it.mode == WatchRecoveryJob.mode(c)
        } == true
        internal fun confirmedRecovery(c: Context) = WatchRecoveryJob.episode(c)?.let { WatchRecoveryJob.wanted(c, it.token) } == true
        /** Only called after the normal APK/version/UID/profile/owner validation, never from saved UI state. */
        internal fun attached(c: Context): Unit = synchronized(lock) {
            val mode = WatchRecoveryJob.mode(c) ?: return
            if (!WatchClient.transportEnabled(c)) return
            // This experimental policy must not use a wall-clock estimate as a durable boot identity.
            if (!BootSession.current(c).startsWith("count:")) return
            coldDeadline = 0L // a later contact gap gets its own grace, shared by concurrent starters
            val old = arm(c)
            if (old != null && wanted(c, old.token) && scheduledToken == old.token) return
            if (old == null || !wanted(c, old.token)) {
                if (!prefs(c).edit().putString("token", java.util.UUID.randomUUID().toString())
                        .putString("boot", BootSession.current(c)).putString("mode", mode).commit()) return
            }
            schedule(c)
        }
        internal fun resume(c: Context): Unit = synchronized(lock) {
            val saved = arm(c) ?: return
            if (!wanted(c, saved.token)) cancel(c) else schedule(c)
        }
        private fun schedule(c: Context) {
            val saved = arm(c) ?: return
            val scheduler = c.getSystemService(JobScheduler::class.java)
            // Do not replace a running check, or keep postponing the job on healthy minute contacts.
            if (scheduler.getPendingJob(ID)?.extras?.getString("token") == saved.token) {
                scheduledToken = saved.token
                return
            }
            val job = JobInfo.Builder(ID, ComponentName(c, WatchSafetyNetJob::class.java))
                .setPeriodic(INTERVAL)
                .setExtras(PersistableBundle().apply { putString("token", saved.token) })
                .apply { if (saved.mode == "wireless") setRequiredNetwork(RestartRecoveryJob.wifi) }.build()
            val accepted = runCatching { scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS }.getOrDefault(false)
            prefs(c).edit().putBoolean("scheduled", accepted).commit()
            scheduledToken = if (accepted) saved.token else null
        }
        internal fun cancel(c: Context): Unit = synchronized(lock) {
            // A failed durable invalidation must not authorize later work: wanted() still reads current user settings.
            prefs(c).edit().remove("token").putBoolean("scheduled", false).commit()
            scheduledToken = null
            coldDeadline = 0L
            runCatching { c.getSystemService(JobScheduler::class.java).cancel(ID) }
            Unit
        }
        /** Retire only the stale reservation which caused this delivery, never a replacement token. */
        internal fun retireInvalid(c: Context, token: String?): Unit = synchronized(lock) {
            val saved = arm(c)
            if (saved != null && wanted(c, saved.token)) return
            if (saved == null || saved.token == token) cancel(c)
        }
        /** Common automatic-start grace: a sticky Shizuku callback cannot race ahead of a cold job.
         * The deadline alone NEVER proves absence; the helper's kernel-held singleton is the final gate. */
        internal fun awaitContact(c: Context, notStopped: () -> Boolean): Boolean {
            val saved = arm(c) ?: return true
            // A stale experimental arm cannot veto an otherwise eligible ordinary boot/READY recovery.
            // This job's caller still supplies its own token-bound notStopped predicate.
            if (!wanted(c, saved.token)) return notStopped()
            if (confirmedRecovery(c)) return true
            val deadline = synchronized(lock) {
                if (coldDeadline == 0L) coldDeadline = SystemClock.uptimeMillis() + CONTACT_GRACE
                coldDeadline
            }
            while (SystemClock.uptimeMillis() < deadline) {
                if (!notStopped() || !wanted(c, saved.token) || !WatchClient.transportEnabled(c)) return false
                if (WatchClient.connected() || confirmedRecovery(c)) return true
                Thread.sleep(1_000)
            }
            return notStopped() && wanted(c, saved.token) && WatchClient.transportEnabled(c)
        }
        private fun outcome(c: Context, token: String, value: String) = synchronized(lock) {
            if (arm(c)?.token == token) prefs(c).edit().putString("outcome", value)
                .putString("outcomeBoot", BootSession.current(c)).commit()
        }
        internal fun check(c: Context, token: String, notStopped: () -> Boolean) {
            fun eligible() = notStopped() && wanted(c, token) && WatchClient.transportEnabled(c)
            if (!eligible()) { outcome(c, token, "ineligible; no start"); return }
            if (WatchClient.connected()) {
                BootFollowUp.resumeMissing(c) { eligible() && !confirmedRecovery(c) }
                outcome(c, token, "authenticated helper present")
                return
            }
            if (confirmedRecovery(c)) { outcome(c, token, "confirmed-death recovery has priority"); return }
            if (BatchRuntime.state.value.busy) { outcome(c, token, "busy; deferred"); return }
            if (!WatchRecoveryJob.canAutomaticStart(c)) { outcome(c, token, "automatic budget unavailable"); return }
            outcome(c, token, "contact unconfirmed; waiting")
            WatchClient.ensureStarted(c, afterRestart = true, stillWanted = {
                eligible() && !confirmedRecovery(c) && !BatchRuntime.state.value.busy
            })
            if (eligible() && WatchClient.connected()) BootFollowUp.resumeMissing(c) { eligible() && !confirmedRecovery(c) }
            if (eligible()) outcome(c, token, when {
                WatchClient.connected() -> "contact available after check"
                confirmedRecovery(c) -> "confirmed-death recovery has priority"
                BatchRuntime.state.value.busy -> "busy; deferred"
                else -> "contact remains unconfirmed"
            })
        }
        internal fun report(c: Context): String {
            val p = prefs(c); val saved = arm(c)
            val allowed = setOf("authenticated helper present", "confirmed-death recovery has priority", "busy; deferred",
                "contact unconfirmed; waiting", "contact available after check", "contact remains unconfirmed",
                "ineligible; no start", "check failed", "job stopped", "automatic budget unavailable")
            val pending = runCatching { c.getSystemService(JobScheduler::class.java).getPendingJob(ID) != null }
                .fold({ it.toString() }, { "unknown" })
            return "EXPERIMENTAL safety net: armed ${saved?.let { wanted(c, it.token) } == true}; " +
                "periodic schedule accepted ${p.getBoolean("scheduled", false)}, currently pending $pending; lifetime checks ${p.getInt("checks", 0)}; " +
                "last ${p.getString("outcome", null)?.takeIf { it in allowed } ?: "none"} " +
                "(${if(p.getString("outcomeBoot", null)==BootSession.current(c)) "this boot" else "previous boot or none"}). " +
                "15-minute requested interval; Android may delay it. Unconfirmed contact is not proof of helper death. " +
                WatchRecoveryJob.automaticBudgetReport(c)
        }
    }
    private class Run(val params: JobParameters, val token: String, val stopped: AtomicBoolean = AtomicBoolean())
    @Volatile private var current: Run? = null
    override fun onStartJob(params: JobParameters): Boolean {
        val token = params.extras.getString("token")
        if (token == null || !wanted(this, token)) { retireInvalid(this, token); return false }
        synchronized(lock) { val p = prefs(this); p.edit().putInt("checks", p.getInt("checks", 0).coerceAtMost(Int.MAX_VALUE - 1) + 1).commit() }
        current?.stopped?.set(true)
        val run = Run(params, token).also { current = it }
        Thread({
            runCatching { check(applicationContext, token) { !run.stopped.get() } }
                .onFailure { if (!run.stopped.get()) outcome(applicationContext, token, "check failed") }
            Handler(mainLooper).post {
                if (current === run && !run.stopped.get()) { current = null; jobFinished(params, false) }
            }
        }, "watch-safety-net").start()
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        current?.takeIf { it.token == params.extras.getString("token") }?.let {
            it.stopped.set(true); current = null; outcome(this, it.token, "job stopped")
        }
        return false // Keep the periodic schedule; never request an immediate retry loop.
    }
}
