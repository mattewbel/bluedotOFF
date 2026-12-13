package app.bluedotoff.core

/** Same engines/journal/settling checks as foreground work; fresh registration is authoritative on every event. */
class WatchEngine(private val port:TargetPort,private val journal:Journal,private val now:()->Long,private val boot:()->String,
    private val wait:(Long)->Unit={Thread.sleep(it)},private val observe:(String,Snapshot,Boolean)->Unit={_,_,_->},
    private val onSkip:(List<String>,String)->Unit={_,_->},private val beforeAttempt:(List<Entry>)->Unit={},
    private val onReread:(List<String>,Boolean)->Unit={_,_->},
    private val onRead:(List<String>)->Unit={},
    private val onReadUnavailable:(List<Entry>,Exception)->Boolean={_,_->false},
    private val onVerificationRetry:(RetrySummary)->Unit={}) {
    /** One unit. Delay is requested time, not exposure time. An attempt can stop before any write. */
    data class RetrySummary(val waits:Int,val plannedMs:Long,val attempts:Int,val verified:Boolean)
    fun reapply(packages:Set<String>,canStart:()->Boolean,onUnhidden:(String)->Unit,onResult:(BatchResult)->Unit)=synchronized(SafetyEngine.writeLock) {
        val firmware=port.compatibleFirmware()
        for(unit in WatchPolicy.units(journal.entries(),packages)) {
            if(!canStart())break
            // Do not trust the queued event's registration list, identity, version or flags.
            val names=unit.map{it.identity.packageName}
            val latest=WatchPolicy.units(journal.entries(),names.toSet()).firstOrNull{it.map{e->e.identity.packageName}==names}?:continue
            try {
                val currentBoot=boot()
                // A write left unconfirmed before a restart (e.g. power lost mid-write) stays for the user, unread (Codex, R-1).
                if(latest.any{WatchPolicy.interrupted(it)&&it.bootSession!=currentBoot}){onSkip(names,"interruptedBeforeRestart");continue}
                var fresh=try{latest.map{port.read(it.identity.packageName)}}catch(error:Exception){
                    if(onReadUnavailable(latest,error))continue else throw error
                }
                // Report only successful reads. The caller can count distinct package names across units;
                // this includes already-hidden apps and does not expose package names in diagnostics storage.
                runCatching { onRead(names) }
                fun settle(read:List<Snapshot>)=read.associateBy{it.identity.packageName}.let{s->latest.map{e->Reconcile.read(e,s[e.identity.packageName],firmware.key,currentBoot,s){port.read(e.identity.packageName)}}}
                var reconciled=settle(fresh)
                // A read can land while Android rewrites an app's permission flags (they are read one call at a time), and
                // "권한 상태 확인 필요" takes the app out of the watch until bluedotOFF is opened (Toss, Fold7 2026-11-09,
                // inferred). Only a second read that still differs is saved; one that matches goes on as usual.
                if(reconciled.any{it.state==TargetState.UNSUPPORTED_STATE}){
                    wait(REREAD_MS)
                    fresh=latest.map{port.read(it.identity.packageName)};reconciled=settle(fresh)
                    onReread(names,reconciled.none{it.state==TargetState.UNSUPPORTED_STATE})
                }
                if(reconciled!=latest){
                    val saved=if(reconciled.size==1)journal.commit(reconciled.single()) else journal.commitGroup(reconciled)
                    if(!saved)throw JournalPersistenceException()
                }
                // Settled above without a write. One that bluedotOFF had hidden before is now marked for the usual retry.
                if(latest.any(WatchPolicy::interrupted)){onSkip(names,INTERRUPTED);continue}
                val skip=WatchPolicy.skipReason(latest,fresh,firmware,currentBoot)
                if(skip!=null){onSkip(names,skip);continue}
                if(!canStart())continue
                beforeAttempt(latest)
                fresh.filter{it.bit==SENSITIVITY_BIT}.forEach{onUnhidden(it.identity.packageName)}
                val results=hide(names,fresh,reconciled,firmware,canStart)
                results.forEach{e->onResult(BatchResult(e.identity.packageName,e,if(e.state==TargetState.APPLIED)"" else e.error.ifBlank{"WATCH_VERIFICATION_FAILED"}))}
                if(results.any{it.state!=TargetState.APPLIED})break
            }catch(e:Exception){names.forEach{onResult(BatchResult(it,error=e.message?:"WATCH_FAILED"))};break}
        }
    }
    companion object{const val REREAD_MS=1_500L;const val RETRIES=5;const val INTERRUPTED="interruptedSettled"}
    /** Right after an app update Android can reset the flag again while the write is being verified (Toss on the Fold7,
     *  2026-10-18: two re-hides, the third rolled back and stayed locked). If every app is then exactly as it was before
     *  the write, nothing else changed: wait, re-check with the watch rules and try again, at most [RETRIES] more times
     *  (3 until 1.3.2; Toss reached the third one within two days, Fold7 2026-11-11).
     *  Only when the write itself went through and a later check failed (a setter error is not retried). Groups alike. */
    private fun hide(names:List<String>,before:List<Snapshot>,records:List<Entry>,firmware:Firmware,canStart:()->Boolean):List<Entry> {
        var checked=false
        var returned=false
        val watched:(String,Snapshot,Boolean)->Unit={phase,s,wrote->
            if(wrote){
                checked=true
                // A read error followed by rollback alone must not qualify for the shorter wait.
                if(s.bit==SENSITIVITY_BIT && before.any{it.copy(lastLocationAccess=s.lastLocationAccess)==s})returned=true
            }
            observe(phase,s,wrote)
        }
        val run={if(names.size==1)listOf(SafetyEngine(port,journal,now,boot,wait,watched).userOne(names.single(),true,canStart))
            else SharedGroupEngine(port,journal,now,boot,wait,watched).execute(names,true,canStart)}
        // The apps' location use may tick between reads; everything else must match the pre-write read.
        fun unchanged(current:List<Snapshot>)=current.zip(before).all{(s,b)->s.copy(lastLocationAccess=b.lastLocationAccess)==b}
        var results=run()
        var waits=0
        var plannedMs=0L
        var attempts=0
        var completed=false
        try {
            for(index in 0 until RETRIES){
                if(!checked||results.any{it.state!=TargetState.FAILED_SAFE}||!unchanged(names.map(port::read)))return results
                // Only the first observed return gets a short wait. Repeated churn keeps the normal spacing.
                val delay=if(index==0 && returned)750L else 5_000L
                waits++
                plannedMs+=delay
                wait(delay)
                val again=names.map(port::read)
                if(!canStart()||!unchanged(again)||WatchPolicy.skipReason(records,again,firmware,boot())!=null)return results
                if(!(if(records.size==1)journal.commit(records.single()) else journal.commitGroup(records)))throw JournalPersistenceException()
                checked=false
                returned=false
                attempts++
                results=run()
                completed=results.isNotEmpty() && results.all{it.state==TargetState.APPLIED}
            }
            return results
        } finally {
            if(waits>0)reportRetry(RetrySummary(waits,plannedMs,attempts,completed))
        }
    }

    // Keep the observer isolated even on early returns through the retry loop.
    private fun reportRetry(summary:RetrySummary) {
        runCatching { onVerificationRetry(summary) }
    }
}
