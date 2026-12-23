package app.bluedotoff

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import app.bluedotoff.adb.PcStart
import app.bluedotoff.adb.ShizukuStart
import app.bluedotoff.adb.WatchClient
import app.bluedotoff.adb.WirelessControls
import java.util.concurrent.atomic.AtomicBoolean

/** Recover a confirmed dead owner, not a delayed heartbeat. Starting a new helper hands eligible
 * records to the existing watch engine; this job never reads or changes restoration records. */
class WatchRecoveryJob : JobService() {
    internal enum class Reason { INELIGIBLE, UNCONFIRMED_HOUR, UNCONFIRMED_DAY, HOUR, DAY, SPACING, EPISODE, STORAGE }
    internal data class Block(val reason: Reason, val untilElapsed: Long? = null)

    companion object {
        const val ID = 0x7b09
        private const val WINDOW = 60 * 60_000L
        private const val LIFETIME = 30 * 60_000L
        private const val MAX_STARTS = 3
        private const val DAY = 24 * WINDOW
        private const val MAX_DAILY_STARTS = 6
        private const val NORMAL_SAFETY = 3
        private const val MAX_PACED = 13
        private const val MAX_PACED_SAFETY = 8
        private const val MAX_UNANSWERED = 2
        private val lock = Any()
        private fun prefs(c: Context) = c.getSharedPreferences("watch-recovery", Context.MODE_PRIVATE)
        internal data class Episode(val token: String, val boot: String, val mode: String, val created: Long, val tries: Int)

        internal fun mode(c: Context): String? = when {
            // An unreadable setting cannot authorize a start, but must not erase a confirmed death.
            !BackgroundWatch.enabled(c) || ShizukuStart.accessBlocked(c) || WatchClient.transportState(c) == WatchClient.UsbState.OFF -> null
            ShizukuStart.chosen(c) -> "shizuku"
            PcStart.chosen(c) -> null
            WirelessControls(c).let { it.consent && it.granted } -> "wireless"
            else -> null
        }
        internal fun episode(c: Context): Episode? = synchronized(lock) {
            val p = prefs(c)
            val token = p.getString("token", null) ?: return null
            Episode(token, p.getString("boot", "").orEmpty(), p.getString("mode", "").orEmpty(),
                p.getLong("created", 0), p.getInt("tries", 0))
        }
        private fun valid(c: Context, e: Episode) = e.boot == BootSession.current(c) && e.mode == mode(c) &&
            SystemClock.elapsedRealtime() - e.created in 0..LIFETIME

        /** Called while WatchClient still serializes this owner's death with attach and explicit stop. */
        internal fun died(c: Context) {
            // An OFF observation here can race the earlier death sample and the main-thread observer.
            // Retire all old work when this admission is ineligible, outside the recovery lock.
            val route = mode(c) ?: run { cancel(c); return }
            synchronized(lock) {
            if (route != mode(c)) return
            WatchRecheck.cancel(c)
            val boot = BootSession.current(c)
            val p = prefs(c)
            val token = java.util.UUID.randomUUID().toString()
            if (!p.edit().putString("token", token).putString("boot", boot).putString("mode", route)
                    .putString("deathBoot", boot)
                    .putLong("created", SystemClock.elapsedRealtime()).putInt("tries", 0)
                    .putString("outcome", "scheduled").commit()) return
            schedule(c, token)
            }
        }

        /** Same-boot process recreation may restore a saved request; a stopped-looking UI alone cannot create one. */
        internal fun resume(c: Context) = synchronized(lock) {
            val e = episode(c) ?: return
            if (!valid(c, e)) { finish(c, e.token, "cancelled"); return }
            if (WatchClient.available(c)) { finish(c, e.token, "connected"); return }
            val scheduler = c.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(ID)?.extras?.getString("token") != e.token) schedule(c, e.token)
        }
        private fun schedule(c: Context, token: String) {
            val e = episode(c)?.takeIf { it.token == token } ?: return
            val scheduler = c.getSystemService(JobScheduler::class.java)
            fun job(expedited: Boolean) = JobInfo.Builder(ID, ComponentName(c, WatchRecoveryJob::class.java))
                .setExtras(PersistableBundle().apply { putString("token", token) })
                .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .apply { if (e.mode == "wireless") setRequiredNetwork(RestartRecoveryJob.wifi) }
                .apply { if (expedited && Build.VERSION.SDK_INT >= 31) setExpedited(true) }.build()
            val accepted = runCatching { scheduler.schedule(job(true)) }.getOrDefault(JobScheduler.RESULT_FAILURE) == JobScheduler.RESULT_SUCCESS ||
                runCatching { scheduler.schedule(job(false)) }.getOrDefault(JobScheduler.RESULT_FAILURE) == JobScheduler.RESULT_SUCCESS
            if (!accepted) prefs(c).edit().putString("outcome", "schedule refused").commit()
        }
        internal fun attached(c: Context) = synchronized(lock) {
            // Only a verified owner contact can replenish the two unanswered
            // slow attempts. A scheduled job, launch request or UI refresh cannot.
            val p=prefs(c)
            if(p.contains("unansweredPaced"))p.edit().remove("unansweredPaced").commit()
            WatchRecheck.cancel(c, connected = true)
            val e = episode(c)
            if(e != null) finish(c, e.token, if(e.boot == BootSession.current(c)) "connected" else "cancelled")
            else if(prefs(c).getString("deathBoot", null) == BootSession.current(c))
                prefs(c).edit().putString("outcome", "connected").commit()
        }
        internal fun cancel(c: Context) {
            UpdateRecheck.cancel(c)
            BootFollowUp.cancel(c)
            WatchSafetyNetJob.cancel(c)
            synchronized(lock) { episode(c)?.let { finish(c, it.token, "cancelled") } }
        }
        private fun finish(c: Context, token: String, outcome: String) = synchronized(lock) {
            val e = episode(c)?.takeIf { it.token == token } ?: return
            val timedOut = outcome == "cancelled" && SystemClock.elapsedRealtime() - e.created > LIFETIME
            val limited = outcome == "limit reached"
            val block = if (limited) automaticBlock(c, record = false) else null
            if (block != null) WatchEvidence.blocked(c, "AUTO_RECOVERY_PAUSED", block)
            // Keep the hourly launch history even after success: repeated short-lived helpers must be bounded.
            if (!prefs(c).edit().remove("token").putString("outcome", outcome).commit()) return
            runCatching { c.getSystemService(JobScheduler::class.java).cancel(ID) }
            if ((!limited && !timedOut) || e.boot != BootSession.current(c) || e.mode != mode(c)) return
            val arm = WatchSafetyNetJob.arm(c)?.takeIf { WatchSafetyNetJob.wanted(c,it.token) } ?: return
            // Calculate again *after* retirement, including the stricter unconfirmed windows.
            val next = automaticBlock(c, record = false)
            if (next != null && next.untilElapsed == null) return
            WatchRecheck.schedule(c, arm, next?.untilElapsed)
        }
        internal fun wanted(c: Context, token: String): Boolean = synchronized(lock) {
            episode(c)?.let { it.token == token && valid(c, it) } == true
        }
        private fun history(c: Context, now: Long, window: Long = WINDOW): List<Long> {
            val p = prefs(c)
            if (p.getString("historyBoot", null) != BootSession.current(c)) return emptyList()
            return p.getString("starts", "").orEmpty().split(',').mapNotNull(String::toLongOrNull)
                .filter { now - it in 0 until window }
        }
        private fun nextStart(times: List<Long>) = times.lastOrNull()?.let { it + if (times.size == 1) 30_000 else 60_000 } ?: 0L

        /** Shared by ALL automatic starters, including unconfirmed contact, Shizuku and boot.
         * Called once per actual start, after single-flight/cooldown and before opening a transport.
         * Persist BEFORE starting so losing the app process cannot erase a consumed attempt. */
        // Lock-free preference read, including from WatchRecheck.claim. Never take the recovery lock there.
        internal fun charged(c: Context, key: String) = prefs(c).getString("chargedOnce", null) == key
        internal fun canAutomaticStart(c: Context): Boolean = automaticBlock(c, record = false) == null
        internal fun admitAutomaticStart(c: Context): Boolean = automaticBlock(c, record = true) == null
        internal fun automaticBlock(c: Context, record: Boolean, safetyToken: String? = null, once: String? = null): Block? = synchronized(lock) {
            val p = prefs(c)
            if (mode(c) == null || !WatchClient.transportEnabled(c)) return Block(Reason.INELIGIBLE)
            val now = SystemClock.elapsedRealtime()
            val daily = history(c, now, DAY)
            val times = daily.filter { now - it < WINDOW }
            val e = episode(c)?.let {
                if (valid(c, it)) it else { if (record) finish(c, it.token, "cancelled"); null }
            }
            val arm = WatchSafetyNetJob.arm(c)
            val armed = arm != null && WatchSafetyNetJob.wanted(c, arm.token)
            val unconfirmed = e == null && armed
            // A safety check must never inherit a newer confirmed episode or a replaced arm.
            if (once != null && (safetyToken == null || charged(c, once))) return Block(Reason.INELIGIBLE)
            if (safetyToken != null && (!unconfirmed || arm?.token != safetyToken || WatchClient.connected() ||
                    (once != null && !WatchRecheck.current(c, once)))) return Block(Reason.INELIGIBLE)
            val safetyTimes = if (p.getString("historyBoot", null) == BootSession.current(c))
                p.getString("safetyStarts", "").orEmpty().split(',').mapNotNull(String::toLongOrNull).filter { now - it in 0 until DAY }
                else emptyList()
            // Preserve both hourly limits and the per-episode bound under sustained pressure.
            if (e != null && e.tries >= MAX_STARTS) return Block(Reason.EPISODE)
            // When several windows overlap, wait for the last one. The deadline never grants permission.
            var block: Block? = null
            fun waitFor(reason: Reason, end: Long) {
                if (end > (block?.untilElapsed ?: now)) block = Block(reason, end)
            }
            val paced=daily.size>=MAX_DAILY_STARTS || (unconfirmed && safetyTimes.size>=NORMAL_SAFETY)
            val unanswered=if(paced && armed && p.getString("historyBoot",null)==BootSession.current(c))
                p.getString("unansweredPaced","").orEmpty().split(',').mapNotNull(String::toLongOrNull)
                    .filter { now-it in 0 until DAY }.sorted()
                else emptyList()
            fun cap(reason: Reason, rows: List<Long>, limit: Int, window: Long, slowLimit: Int=limit, firstGap: Long=0L) {
                if(rows.size<limit)return
                val ordered=rows.sorted()
                val normal=ordered[rows.size-limit]+window
                if(!armed || firstGap==0L){waitFor(reason,normal);return}
                // A live arm from the same boot and mode is required. Never push
                // a previously available slot later, even near a rolling boundary.
                val gap=(firstGap shl (rows.size-limit).coerceAtMost(3)).coerceAtMost(4*WINDOW)
                var slow=ordered.last()+gap
                if(rows.size>=slowLimit)slow=maxOf(slow,ordered[rows.size-slowLimit]+window)
                if(unanswered.size>=MAX_UNANSWERED)slow=maxOf(slow,unanswered[unanswered.size-MAX_UNANSWERED]+DAY)
                waitFor(reason,minOf(normal,slow))
            }
            if (unconfirmed) {
                cap(Reason.UNCONFIRMED_DAY, safetyTimes, NORMAL_SAFETY, DAY, MAX_PACED_SAFETY, 2*WINDOW)
                cap(Reason.UNCONFIRMED_HOUR, safetyTimes, 1, WINDOW)
            }
            cap(Reason.DAY, daily, MAX_DAILY_STARTS, DAY, MAX_PACED, WINDOW/2)
            cap(Reason.HOUR, times, MAX_STARTS, WINDOW)
            waitFor(Reason.SPACING, nextStart(times))
            if (block != null || !record) return block
            val saved = p.edit().putString("historyBoot", BootSession.current(c)).putString("starts", (daily + now).joinToString(","))
                .putString("safetyStarts", (if (unconfirmed) safetyTimes + now else safetyTimes).joinToString(","))
                .apply {
                    if(paced)putString("unansweredPaced",(unanswered+now).joinToString(","))
                    else if(p.getString("historyBoot",null)!=BootSession.current(c))remove("unansweredPaced")
                }
                .apply { if (once != null) putString("chargedOnce", once) }
                .apply { if (e != null) putInt("tries", e.tries + 1).putString("outcome", "starting") }.commit()
            if (saved) null else Block(Reason.STORAGE)
        }
        internal fun automaticBudgetReport(c: Context): String = synchronized(lock) {
            val now = SystemClock.elapsedRealtime(); val p = prefs(c)
            val safety = if (p.getString("historyBoot", null) == BootSession.current(c))
                p.getString("safetyStarts", "").orEmpty().split(',').mapNotNull(String::toLongOrNull).filter { now-it in 0 until DAY }
                else emptyList()
            "Automatic attempts this boot: hour ${history(c,now).size}/3, 24h ${history(c,now,DAY).size}/6 normal (paced ceiling $MAX_PACED); " +
                "unconfirmed hour ${safety.count { now-it < WINDOW }}/1, 24h ${safety.size}/3 normal (paced ceiling $MAX_PACED_SAFETY)."
        }
        internal fun report(c: Context): String = synchronized(lock) {
            val p = prefs(c)
            val outcome = p.getString("outcome", null) ?: return "Automatic watch recovery: no confirmed-death recovery recorded."
            val allowed = setOf("scheduled", "schedule refused", "starting", "connected", "cancelled", "limit reached", "starter unavailable")
            val status = if(outcome == "connected") "reconnected (see individual start attempts for recorded sources)" else outcome.takeIf { it in allowed } ?: "unknown"
            "Last confirmed-death recovery: $status" +
                (if (p.getString("boot", null) == BootSession.current(c)) " (this boot); " else " (previous boot); ") +
                "all automatic start attempts in current boot/hour ${history(c, SystemClock.elapsedRealtime()).size}/$MAX_STARTS; " +
                "saved request active ${episode(c)?.let { valid(c, it) } == true}. This does not identify why the helper exited."
        }
        /** True requests an OS-backoff retry. In-flight starts and a busy batch do not spend a launch. */
        internal fun recover(c: Context, token: String, notStopped: () -> Boolean): Boolean {
            fun wanted(): Boolean {
                if (!notStopped()) return false
                if (wanted(c, token)) return true
                finish(c, token, "cancelled")
                return false
            }
            if (!wanted()) return false
            if (WatchClient.available(c)) { finish(c, token, "connected"); return false }
            val e = episode(c) ?: return false
            val times = synchronized(lock) { history(c, SystemClock.elapsedRealtime()) }
            if (e.tries >= MAX_STARTS || times.size >= MAX_STARTS) { finish(c, token, "limit reached"); return false }
            // Retain the bounded request while USB is UNKNOWN; no transport or quota is used.
            if (!WatchClient.transportEnabled(c)) return wanted()
            val day = automaticBlock(c, false)?.takeIf { it.reason == Reason.DAY }
            if (day != null) {
                if ((day.untilElapsed ?: Long.MAX_VALUE) <= e.created + LIFETIME) {
                    WatchEvidence.blocked(c, "AUTO_RECOVERY_PAUSED", day)
                    return wanted()
                }
                finish(c, token, "limit reached")
                return false
            }
            if (BatchRuntime.state.value.busy || SystemClock.elapsedRealtime() < nextStart(times)) return true
            if (e.mode == "shizuku") {
                when (ShizukuStart.state(c)) {
                    ShizukuStart.State.READY -> Unit
                    // The READY callback can itself meet a cooldown/in-flight start. Keep this job
                    // as the bounded retry path until the same death request expires or is stopped.
                    ShizukuStart.State.OFF -> return wanted()
                    else -> { finish(c, token, "starter unavailable"); return false }
                }
            }
            WatchClient.ensureStarted(c, afterRestart = true, origin = WatchEvidence.Origin.DEATH, stillWanted = ::wanted)
            if (!wanted()) return false
            if (WatchClient.available(c)) { finish(c, token, "connected"); return false }
            if ((episode(c)?.tries ?: 0) >= MAX_STARTS || synchronized(lock) { history(c, SystemClock.elapsedRealtime()).size } >= MAX_STARTS) {
                finish(c, token, "limit reached"); return false
            }
            return true
        }
    }
    private class Run(val token: String, val stopped: AtomicBoolean = AtomicBoolean())
    @Volatile private var current: Run? = null
    override fun onStartJob(params: JobParameters): Boolean {
        val token = params.extras.getString("token") ?: return false
        if (!wanted(this, token)) { synchronized(lock) { finish(this, token, "cancelled") }; return false }
        val run = Run(token).also { current = it }
        Thread({
            val again = runCatching { recover(applicationContext, token) { !run.stopped.get() } }.getOrDefault(true)
            // A stopped old run cannot finish or overwrite the replacement run.
            android.os.Handler(mainLooper).post {
                if (!run.stopped.get() && current === run) {
                    val keep = wanted(this, token)
                    if(!keep)finish(this, token, "cancelled")
                    jobFinished(params, again && keep)
                }
            }
        }, "watch-recovery").start()
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        val token = params.extras.getString("token") ?: return false
        current?.takeIf { it.token == token }?.stopped?.set(true)
        val keep = wanted(this, token)
        if(!keep)finish(this, token, "cancelled")
        return keep
    }
}
