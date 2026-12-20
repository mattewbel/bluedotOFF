package app.bluedotoff

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.bluedotoff.core.WatchPolicy
import app.bluedotoff.adb.WatchClient
import app.bluedotoff.adb.WirelessControls
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** R-1 (1.2.0): after a restart, once Wi-Fi is up, start the background watch and re-hide what the
 *  restart unhid, without opening the app. Only for users who turned on background watch and automatic wireless debugging
 *  management (they already allowed both to run without the app open). Wireless debugging is on only while the watch
 *  starts, as when the app is opened; the re-hide runs through the watch's connection with the app-open checks and windows.
 *  If anything is missing (no Wi-Fi, Auto Blocker, USB debugging off) the restart notices stay and opening the app works.
 *  Shizuku mode (1.3.6): no Wi-Fi needed, Shizuku starts the watch; [ShizukuStart.observe] schedules a run once Shizuku is up. */
class RestartRecoveryJob:JobService() {
    companion object {
        const val ID=0x7b08
        private const val MAX_TRIES=3
        fun eligible(c:Context)=WatchRecoveryJob.mode(c)!=null&&BackgroundWatch.enabled(c)&&!app.bluedotoff.adb.ShizukuStart.accessBlocked(c)&&WatchClient.transportEnabled(c)&&(app.bluedotoff.adb.ShizukuStart.chosen(c)||WirelessControls(c).let{it.consent&&it.granted})&&
            c.getSharedPreferences("ui-state",Context.MODE_PRIVATE).getBoolean("autoReapply",true)
        /** The OS update broadcast is a restart trigger even when the older build had no safety reservation.
         * Never invent a helper-death episode, reset budgets or replace a pending recovery. */
        internal fun packageReplaced(c:Context)=runCatching {
            if(WatchRecoveryJob.mode(c)==null || !eligible(c) || WatchClient.available(c))return@runCatching
            val generation=BootFollowUp.generation(c)
            val update=UpdateRecheck.key(c)
            if(update!=null&&UpdateRecheck.pending(c,update))return@runCatching
            if(update!=null)UpdateRecheck.noteReplacement(c,update)
            val submitted=schedule(c,resetTries=false,update=update,onlyIfMissing=true,expectedGeneration=generation)
            if(!submitted.getOrDefault(false))UpdateRecheck.forgetReplacement(c,update)
            submitted.getOrThrow()
        }
        // A switch to Shizuku has a READY callback. Direct mode has no equivalent.
        // Carry only usable ordinary work from a selected automatic mode, never a
        // delayed quota handoff, old boot token, disabled session, or manual PC start.
        internal fun leavingShizuku(c:Context):Long?=runCatching{
            val generation=BootFollowUp.generation(c)
            generation.takeIf { WatchRecoveryJob.mode(c)=="shizuku" && eligible(c) && usablePending(c) }
        }.getOrNull()

        internal fun directModeSelected(c:Context,previous:Long?){
            if(previous==null)return
            runCatching {
                // Exactly one cancellation, for this switch. A second revocation wins.
                val next=previous+1
                if(BootFollowUp.generation(c)==next && WatchRecoveryJob.mode(c)=="wireless" &&
                    eligible(c) && !WatchClient.available(c)) {
                    check(schedule(c,resetTries=false,expectedGeneration=next).getOrThrow())
                }
            }.onFailure{WatchLog.event("state","restartRecovery modeHandoffFailed")}
        }

        internal const val GENERATION="requestGeneration"

        // Sharing a job and starting it have the same identity test. Age only limits the late scan.
        internal fun accepts(c:Context, extras:android.os.PersistableBundle?):Boolean {
            if((extras?.getLong(GENERATION,0L)?:0L)!=BootFollowUp.generation(c))return false
            val update=extras?.getString(UpdateRecheck.KEY)
            // A completed late scan retires only its ticket. An independently tagged
            // current update in the same generation still owns ordinary recovery.
            if(update!=null)return update==UpdateRecheck.key(c)
            if(extras?.containsKey("recoveryBoot")!=true)return true
            val t=BootFollowUp.active(c,fresh=false)?:return false
            return extras.getString("recoveryBoot")==t.boot && extras.getLong("recoveryStart",-1)==t.start
        }
        internal fun usablePending(c:Context):Boolean {
            val job=c.getSystemService(JobScheduler::class.java).getPendingJob(ID)?:return false
            return accepts(c,job.extras)
        }
        // Serialize the pending-job check with every in-process submission of this ID.
        @Synchronized internal fun schedule(c:Context,resetTries:Boolean=true,update:String?=null,
                onlyIfMissing:Boolean=false,requiredTicket:BootFollowUp.Ticket?=null,
                expectedGeneration:Long?=null)=runCatching{
            val scheduler=c.getSystemService(JobScheduler::class.java)
            // Never enter the UpdateRecheck monitor here (deliver holds it). A fresh request
            // may replace a revoked generation, but a usable pending/running job owns the work.
            val generation=BootFollowUp.generation(c)
            if(expectedGeneration!=null && (generation!=expectedGeneration || !eligible(c)))return@runCatching false
            if(update!=null && update!=UpdateRecheck.key(c))return@runCatching false
            if(requiredTicket!=null && requiredTicket!=BootFollowUp.active(c))return@runCatching false
            if((!resetTries||onlyIfMissing) && usablePending(c))return@runCatching true
            if(resetTries)c.getSharedPreferences("ui-state",Context.MODE_PRIVATE).edit().putInt("restartRecoveryTries",0).apply()
            val ticket=BootFollowUp.active(c)
            if(requiredTicket!=null && requiredTicket!=ticket)return@runCatching false
            if(generation!=BootFollowUp.generation(c))return@runCatching false
            fun job(expedited:Boolean)=JobInfo.Builder(ID,ComponentName(c,RestartRecoveryJob::class.java)).apply{
                if(!app.bluedotoff.adb.ShizukuStart.chosen(c))setRequiredNetwork(wifi)
                setExtras(android.os.PersistableBundle().apply{
                    putLong(GENERATION,generation)
                    if(ticket!=null){
                        putString("recoveryBoot",ticket.boot)
                        putLong("recoveryStart",ticket.start)
                    }
                    if(update!=null)putString(UpdateRecheck.KEY,update)
                })
            }
                .apply{if(expedited&&android.os.Build.VERSION.SDK_INT>=31)setExpedited(true)}.build()
            // Expedited: runs ahead of other apps' boot jobs (Fold7 reboot 8 waited 4 min in the queue); a regular job if refused.
            runCatching{scheduler.schedule(job(true))}.getOrDefault(JobScheduler.RESULT_FAILURE)==JobScheduler.RESULT_SUCCESS ||
                scheduler.schedule(job(false))==JobScheduler.RESULT_SUCCESS
        }
        /** Any Wi-Fi, metered or not; a VPN on top of Wi-Fi (e.g. a DNS filter, as on the owner's Fold7) has no NOT_VPN. */
        internal val wifi get()=android.net.NetworkRequest.Builder().addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        /** A recovery that ends (done or out of tries) leaves the next one (e.g. Shizuku turned on again later) all its tries;
         *  a stopped or retried run keeps the count (device test 2026-11-29, Codex and Gemini review). */
        internal fun storedTries(stopped:Boolean,again:Boolean,tries:Int)=if(stopped||again)tries else 0
        internal fun countsAsTry(stopped:Boolean,shizuku:Boolean,wifi:Boolean)=!stopped&&(shizuku||wifi)
        /** What Home counts as open: apps still to re-apply plus registered apps that need the user's check (writes an
         *  interrupted run left unconfirmed, safe failures, locks). Only the first are re-applied here (Codex review). */
        internal fun left(entries:List<app.bluedotoff.core.Entry>)=UiModel(entries=entries).let{it.reapplyCount+it.otherCheckCount}
        /** A timed-out/interrupted wait is not completion. Close subsequent admission checks;
         * a unit that already passed its check keeps the existing safety/settling path. */
        internal fun awaitBatch(done:CountDownLatch,permit:java.util.concurrent.atomic.AtomicBoolean,timeoutMillis:Long=9*60_000L):Boolean {
            var completed=false
            try{completed=done.await(timeoutMillis,TimeUnit.MILLISECONDS);return completed}
            finally{if(!completed)permit.set(false)}
        }
    }
    // One stop token per run: the system may stop a run and start the next one on the same service object (Fold7,
    // 2026-10-19). Start and stop arrive as separate JobParameters objects (Codex review), so the stop goes to the run
    // started last: the system never starts this job again before the running one was stopped.
    private val runs=java.util.concurrent.ConcurrentHashMap.newKeySet<java.util.concurrent.atomic.AtomicBoolean>()
    @Volatile private var current:java.util.concurrent.atomic.AtomicBoolean?=null
    override fun onStartJob(params:JobParameters):Boolean {
        val c=applicationContext
        if(params.jobId==UpdateRecheck.ID){
            runCatching { UpdateRecheck.deliver(c,params.extras) }
                .onFailure { WatchLog.event("state","updateRecheck handoffFailed") }
            return false
        }
        val update=params.extras?.getString(UpdateRecheck.KEY)
        if(!accepts(c,params.extras))return false
        val generation=BootFollowUp.generation(c)
        if(generation!=(params.extras?.getLong(GENERATION,0L)?:0L))return false
        // A recovery ended by a turned-off setting leaves the next one all its tries too (Codex review).
        if(!eligible(c)){c.getSharedPreferences("ui-state",Context.MODE_PRIVATE).edit().putInt("restartRecoveryTries",0).apply();return false}
        val ticket=BootFollowUp.active(c)
        if (!ForegroundState.active) RestartProgressNotification.show(this, params)
        val stop=java.util.concurrent.atomic.AtomicBoolean().also{runs+=it;current=it}
        Thread{
            var again=false
            try {
            // A visible activity owns the connection. Yield without consuming one of the boot attempts.
            val yielded=java.util.concurrent.atomic.AtomicBoolean(ticket!=null&&ForegroundState.active)
            var waitUntil:Long?=null
            val retry=yielded.get()||runCatching{recover(c,{ block -> waitUntil=block.untilElapsed }){
                if(ticket!=null&&ForegroundState.active)yielded.set(true)
                !stop.get()&&!yielded.get()&&generation==BootFollowUp.generation(c)&&(ticket==null||BootFollowUp.active(c,fresh=false)==ticket)
            }}.onFailure{if(!stop.get()&&!yielded.get())WatchLog.event("state","restartRecovery failure="+it.javaClass.simpleName)}
                .getOrDefault(true)
            if(generation!=BootFollowUp.generation(c))return@Thread
            val prefs=c.getSharedPreferences("ui-state",Context.MODE_PRIVATE)
            // A stopped run or a moment without Wi-Fi is not a failed try; Shizuku mode needs no Wi-Fi, so every run counts there
            // (Gemini review: an uncounted Shizuku run would retry forever). Shizuku starting later schedules a fresh run.
            val deferred=ticket!=null&&(yielded.get()||ForegroundState.active||runs.size>1)
            // A time-based refusal made before launch is not a failed connection. Preserve the
            // original retry count during a single update wait. Other recovery routes are unchanged.
            val until=waitUntil
            // The replacement broadcast can arrive after an ordinary job starts.
            // Check for a matching replacement only after recovery; never use it to permit a start.
            val related=update ?: if(!stop.get())UpdateRecheck.sharedReplacement(c) else null
            val paused=related!=null && retry && until!=null
            if(related!=null && retry && until!=null && !stop.get()){
                when(UpdateRecheck.defer(c,related,until){stop.get()||generation!=BootFollowUp.generation(c)}){
                    UpdateRecheck.Result.WAITING -> {
                        WatchLog.event("state","restartRecovery updateRecheckPending")
                        return@Thread
                    }
                    UpdateRecheck.Result.RETRY_SCHEDULE -> {
                        again=eligible(c)
                        WatchLog.event("state","restartRecovery updateScheduleRefused")
                        return@Thread
                    }
                    UpdateRecheck.Result.DONE -> Unit
                }
            }
            if(generation!=BootFollowUp.generation(c))return@Thread
            val counted=if(paused)false else if(ticket!=null)!stop.get()&&!deferred else
                countsAsTry(stop.get(),app.bluedotoff.adb.ShizukuStart.chosen(c),WifiConnection.connected(c))
            val tries=prefs.getInt("restartRecoveryTries",0)+if(counted)1 else 0
            again=!paused&&(retry||deferred)&&tries<MAX_TRIES&&eligible(c)&&(ticket==null||ticket==BootFollowUp.active(c,fresh=deferred))
            // A stopped run writes nothing: a newer run may already have cleared the count (Codex review).
            if(!stop.get())prefs.edit().putInt("restartRecoveryTries",storedTries(false,again,tries)).apply()
            if(!again&&!stop.get()&&runs.size==1)UpdateRecheck.forgetReplacement(c,related)
            if(!again&&!stop.get()&&ticket!=null)BootFollowUp.cancel(c,ticket)
            // A bounded startup failure still leaves the existing unresolved-work reminder.
            if(retry&&!again&&!stop.get()&&eligible(c))runCatching {
                if(left(JournalStore(c).entries())>0)ReapplyNotification.show(c,null,checkInApp=true)
            }.onFailure{WatchLog.event("state","restartRecovery finalJournalReadFailed=${it.javaClass.simpleName}")}
            WatchLog.event("state","restartRecovery retry=$retry tries=$tries")
            } catch(error:Exception) {
                again=false
                runCatching{WatchLog.event("state","restartRecovery finishFailed=${error.javaClass.simpleName}")}
            } finally {
                runs.remove(stop)
                if(!stop.get())jobFinished(params,again && generation==BootFollowUp.generation(c))
            }
        }.start()
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean {
        if(params.jobId==UpdateRecheck.ID)return false
        current?.set(true)
        WatchLog.event("state","restartRecovery systemStop reason=${if(android.os.Build.VERSION.SDK_INT>=31)params.stopReason else -1}")
        return true
    }
    /** False when done (or when an open screen does the same work itself); true to try again later. */
    private fun recover(c:Context,onBlocked:((WatchRecoveryJob.Block)->Unit)?,notStopped:()->Boolean):Boolean {
        // Settings turned off during a run (e.g. "앱을 열 때 자동 재적용") stop it before the next app, like a system stop (Codex R3).
        val deadline=android.os.SystemClock.elapsedRealtime()+9*60_000L
        val canStart={notStopped()&&android.os.SystemClock.elapsedRealtime()<deadline&&eligible(c)}
        val ticket=BootFollowUp.active(c)
        if(ForegroundState.active)return ticket!=null
        // The system starts this run while the stopped one is still starting the watch; let that finish (Fold7, 2026-10-19).
        val othersUntil=android.os.SystemClock.elapsedRealtime()+60_000
        while(runs.size>1&&canStart()&&android.os.SystemClock.elapsedRealtime()<othersUntil)Thread.sleep(200)
        if(!canStart()||runs.size>1)return true
        var blocked:WatchRecoveryJob.Block?=null
        if(!WatchClient.ensureStarted(c,afterRestart=true,origin=WatchEvidence.Origin.RESTART,onBlocked={blocked=it},stillWanted=canStart)){
            // An owner can attach during admission. A later batch failure is never a quota wait.
            blocked?.let{onBlocked?.invoke(it)}
            return true
        }
        if(!canStart())return true // Stopped while the watch started: the next run re-applies.
        WatchLog.event("state","restartRecovery watchAvailable=true")
        val store=JournalStore(c)
        val wanted={canStart()&&!ForegroundState.active}
        fun idle():Boolean {
            while(BatchRuntime.state.value.busy){
                if(!wanted()||android.os.SystemClock.elapsedRealtime()>=deadline)return false
                Thread.sleep(100)
            }
            return wanted()
        }
        var unsupported=false
        var scanSafe=true
        fun execute(plan:RestartBatch.Plan):BatchOutcome? {
            // Failure to acquire, complete or clean up this lease must never open another here.
            scanSafe=false
            if(!idle())return null
            val done=CountDownLatch(1)
            val permit=java.util.concurrent.atomic.AtomicBoolean(true)
            var completed:BatchOutcome?=null
            val targets=plan.names
            val started=BatchRuntime.start(targets.size,hide=true,auto=true){report->
                try {
                    BatchPipeline.run(c,targets,plan.groups,hide=true,show=false,auto=true,beforeUninstall=false,
                        reapplying=emptySet(),autoSource=ReapplySource.RESTART,canStart={permit.get()&&wanted()},
                        background=true,report=report,expectedInstalls=plan.rows.mapValues{it.value.identity},pinned=plan.rows)
                        .also{completed=it}
                }finally{done.countDown()}
            }
            if(!started||!awaitBatch(done,permit,(deadline-android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)))return null
            val outcome=completed?:return null
            unsupported=outcome.unsupportedFirmware
            scanSafe=!unsupported&&!outcome.interruptedByException&&outcome.cleanupWarning.isBlank()&&
                outcome.attemptedCount>0&&outcome.results.take(outcome.attemptedCount).none(RestartBatch::uncertain)
            val successes=outcome.results.count{it.success}
            val failed=outcome.results.take(outcome.attemptedCount).firstOrNull{!it.handled}
            WatchLog.event("state","restartRecovery targets="+targets.size+" succeeded="+successes+" left="+left(outcome.entries)+
                " attempted="+outcome.attemptedCount+" state="+failed?.entry?.state+" phase="+failed?.entry?.lastFailure?.phase+
                " exception="+outcome.interruptedByException+" cleanup="+outcome.cleanupWarning.isNotBlank())
            if(successes>0)ReapplyNotification.clear(c)
            LifecycleEvents.changed()
            return outcome
        }
        // Start the helper straight away, but don't settle a new boot against an early, stale OFF.
        if(ticket!=null&&!BootFollowUp.waitUntil(ticket,BootFollowUp.SETTLE,wanted))return true
        if(!idle())return ticket!=null||!ForegroundState.active
        val first=RestartBatch.plan(store.entries())
        // A cluster of persistent preflight failures must not head every OS retry.
        val tries=c.getSharedPreferences("ui-state",Context.MODE_PRIVATE).getInt("restartRecoveryTries",0)
        val initial=RestartBatch.rotate(first,tries)
        var retry=RestartBatch.drain(initial,store::entries,wanted,::execute)
        if(unsupported) {
            WatchLog.event("state","restartRecovery unsupportedFirmware")
            if(wanted())ReapplyNotification.show(c,null,checkInApp=true)
            return false
        }
        // Even if independent preflight failures exhausted this pass, check late returns.
        if(scanSafe&&ticket!=null&&wanted()) {
            if(!BootFollowUp.waitUntil(ticket,BootFollowUp.VERIFY,wanted)||!idle())return true
            val scan=WatchClient.exclusive(c){session->session.run{backend->
                BootFollowUp.scan(store,backend,ticket.boot){wanted()&&!BatchRuntime.state.value.busy}
            }}
            if(scan.interrupted)return true
            WatchLog.event("state","restartRecovery lateReturned="+scan.returned.size+" unreadable="+scan.unreadable+" changed="+scan.changed.size)
            if(scan.changed.isNotEmpty()&&wanted())WatchClient.signal(c,scan.changed)
            if(scan.returned.isNotEmpty()){
                val rows=store.entries()
                retry=RestartBatch.drain(RestartBatch.plan(rows,scan.returned),store::entries,wanted,::execute)||retry
                if(RestartBatch.outstanding(store.entries(),scan.returned.keys))retry=true
            }
            retry=retry||scan.unreadable>0||scan.changed.isNotEmpty()
        }
        val entries=store.entries()
        val remaining=left(entries)
        if(initial.rows.isEmpty())WatchLog.event("state","restartRecovery targets=0 left="+remaining)
        if(wanted()){
            // FAILED_SAFE retries keep their own delay and daily budget, including after host death.
            entries.filter(WatchPolicy::retrying).map{it.identity.packageName}.toSet().takeIf{it.isNotEmpty()}?.let{WatchClient.signal(c,it)}
            if(remaining>0)ReapplyNotification.show(c,null,checkInApp=true)
        }
        // Include unchanged eligible preflight failures, even if the very last app failed.
        // This is evaluated after the late scan, independently from the in-run stop latch.
        if(wanted()&&RestartBatch.outstanding(entries,initial.rows.keys))retry=true
        return if(ticket!=null)retry||!wanted() else retry&&!ForegroundState.active
    }
}
