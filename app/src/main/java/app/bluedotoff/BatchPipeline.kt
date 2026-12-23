package app.bluedotoff

import android.content.Context
import app.bluedotoff.adb.WirelessWork
import app.bluedotoff.adb.WatchClient
import app.bluedotoff.core.*

/** Each chunk gets a live backend for the duration of its callback. */
internal fun interface BatchHelpers {
    fun run(work:(BinderBackend)->Unit)
}

/** One apply/restore batch, shared by the screen (MainActivity.perform) and the after-restart job (R-1, 1.2.0).
 *  [canStart]: the screen's "still visible" rule or the job's "not stopped"; [background]: no screen holds this batch,
 *  so it never turns wireless debugging on or keeps it (the job uses the running watch's connection). */
internal object BatchPipeline {
    fun run(app:Context,targets:List<String>,groupMap:Map<String,List<String>>,hide:Boolean,show:Boolean,auto:Boolean,beforeUninstall:Boolean,
        reapplying:Set<String>,autoSource:ReapplySource,canStart:()->Boolean,background:Boolean,report:(BatchProgress)->Unit,
        expectedInstalls:Map<String,Identity> = emptyMap(), connectedHelpers:BatchHelpers?=null, assumeOn:Map<String,Int> = emptyMap(), lockedRestore:LockedRestore.Request?=null,
        pinned:Map<String,Entry> = emptyMap(), imported:Map<String,Snapshot> = emptyMap(),
        onOpen:Map<String,OpenRecheck> = emptyMap(), reconnectRetry:(()->Boolean)?=null,heldLinkOnly:Boolean=false,
        idlePort:(()->Int?)?=null):BatchOutcome {
        require(!heldLinkOnly || auto && !background && hide && !show && !beforeUninstall &&
            autoSource==ReapplySource.APP_OPEN && reconnectRetry==null && targets.none { it in groupMap } &&
            targets.toSet()==pinned.keys+onOpen.keys && expectedInstalls.keys==targets.toSet())
        require(heldLinkOnly || onOpen.isEmpty() || pinned.isEmpty())
        require(reconnectRetry==null || (auto && hide && !show && !beforeUninstall && !background &&
            autoSource==ReapplySource.APP_OPEN && pinned.isEmpty() && imported.isEmpty() && lockedRestore==null))
        require(onOpen.isEmpty() || (auto && autoSource==ReapplySource.APP_OPEN && !background && hide && !show &&
            !beforeUninstall && onOpen.keys.all { it in targets && it !in groupMap }))
        require(imported.isEmpty() || (hide && !show && !auto && !beforeUninstall && assumeOn.isEmpty() &&
            imported.keys==targets.toSet() && targets.none{it in groupMap}))
        require(lockedRestore==null || (!hide&&!show&&!auto&&!beforeUninstall&&targets==listOf(lockedRestore.entry.identity.packageName)&&targets.none{it in groupMap}))
        val journal=JournalStore(app)
        val runtimePrefs=app.getSharedPreferences("ui-state",Context.MODE_PRIVATE)
        val results=mutableListOf<BatchResult>()
        val observed=linkedMapOf<String,Snapshot>()
        val rewrote=HashSet<String>()
        val runner=TargetBatch.Runner()
        val history=ReapplyHistoryStore(app)
        val timing=if(background&&auto&&hide&&!show&&autoSource==ReapplySource.RESTART) RestartTiming() else null
        val selection=if(auto) AutomaticReapply(expectedInstalls,pinned,backgroundRestart=timing!=null,onOpen=onOpen) else null
        var pipelineStopped=false
        var interruptedByException=false
        var unsupportedFirmware=false
        var warning=""
        var failure=""
        var cursor=0
        val rememberResult:(BatchResult)->Unit=remember@{result->
            result.skippedAlreadyOff?.let { observed[result.packageName]=it; return@remember }
            val written=result.packageName in rewrote
            if(result.success) {
                if(written)timing?.confirmed()
                WatchClient.clearCompletedRetry(app,result.packageName)
            }
            if(hide&&!show&&(auto||result.packageName in reapplying)){
                val start=android.os.SystemClock.elapsedRealtime()
                history.record(result,if(auto)autoSource else ReapplySource.MANUAL,rewrote=written)
                if(timing!=null)timing.historyMs+=(android.os.SystemClock.elapsedRealtime()-start).coerceAtLeast(0)
            }
        }
        fun process(session:BatchHelpers) {
            // This session and restore-intent saves share LocalAdbSession.exclusive; check a queued batch once here.
            if (selection != null) {
                val registered=journal.entries().filter { it.identity.userId==0 }.associateBy { it.identity.packageName }
                targets.forEach { selection.requireRegistered(it,registered[it]) }
            }
            while(cursor<targets.size&&!runner.stopped&&!pipelineStopped) {
                if(!canStart()){failure="화면을 떠나서 남은 앱은 바꾸지 않았어요. 이미 끝난 적용과 등록 기록은 그대로예요.";break}
                report(BatchProgress(cursor,targets.size,BatchPhase.CONNECTING))
                session.run work@{ active ->
                    // Check under the existing lease, after BatchRuntime owns admission and the
                    // queued selection has been revalidated. Never wait on an extra pre-batch lease.
                    if(timing!=null&&active.compatibleFirmware().let{!it.osSupported||it.abiProfile.isBlank()}){
                        unsupportedFirmware=true
                        failure="이 휴대폰에서는 안전하게 바꿀 수 있는지 확인할 수 없어요. 아무것도 바꾸지 않았어요."
                        return@work
                    }
                    // An app that is already off is registered too (as in 1.3.5): Android can turn it back on at a restart (Fold7, 2026-11-29).
                    val engine=SafetyEngine(active,journal,System::currentTimeMillis,{BootSession.current(app)},automaticReapply=selection,assumeOn=assumeOn,imported=imported,observe={phase,snapshot,wrote->
                        active.recordVerification(phase,snapshot,wrote);if(wrote)rewrote+=snapshot.identity.packageName
                        if(phase=="settled_1500ms")observed[snapshot.identity.packageName]=snapshot
                    })
                    if(targets[cursor] in groupMap){
                        report(BatchProgress(cursor,targets.size,BatchPhase.CHECKING))
                        // Up to 8 consecutive shared groups in this helper (was one helper each: ~2 s start and close per group),
                        // their checks overlapped (1.1.4).
                        val groups=mutableListOf<List<String>>();var at=cursor
                        while(groups.size<8&&at<targets.size){val g=groupMap[targets[at]]?:break;groups+=g;at+=g.size}
                        val delivered=SharedGroupEngine(active,journal,System::currentTimeMillis,{BootSession.current(app)},automaticReapply=selection,observe={phase,s,wrote->active.recordVerification(phase,s,wrote);if(wrote)rewrote+=s.identity.packageName;if(phase=="settled_1500ms")observed[s.identity.packageName]=s})
                            .executeWindow(groups,hide,canStart){group,outcome->
                                val groupResults=outcome.fold({members->members.map{e->BatchResult.of(e.identity.packageName,e)}},{e->
                                    val saved=runCatching{journal.entries()}.getOrDefault(emptyList())
                                    group.map{p->BatchResult(p,saved.lastOrNull{it.identity.packageName==p},e.message?:"공유 앱 묶음을 확인해야 해요.")}
                                })
                                groupResults.forEach(rememberResult)
                                results.addAll(groupResults);cursor+=group.size
                                if(groupResults.any{!it.success}){if(!pipelineStopped)failure=groupResults.first{!it.success}.error;pipelineStopped=true;group.forEach{observed.remove(it)}}
                                report(BatchProgress(cursor,targets.size,BatchPhase.CHECKING))
                            }
                        if(!delivered){interruptedByException=true;pipelineStopped=true}
                    } else if(targets.size>1 || (reconnectRetry!=null && onOpen.isEmpty())) {
                        report(BatchProgress(cursor,targets.size,BatchPhase.CHECKING))
                        val completedBefore=results.size
                        var completed=0
                        val chunk=targets.drop(cursor).takeWhile{it !in groupMap}.take(BatchWindow.MAX_TARGETS)
                        val onResult:(BatchResult)->Unit={result->
                            rememberResult(result)
                            if(!result.handled)observed.remove(result.packageName)
                            completed++;report(BatchProgress(completedBefore+completed,targets.size,BatchPhase.CHECKING))
                        }
                        val window=when{
                            reconnectRetry!=null && onOpen.isEmpty() && cursor+chunk.size==targets.size && results.all{it.success}->
                                engine.reconnectHideWindow(chunk,canStart,reconnectRetry,android.os.SystemClock::elapsedRealtime,onResult)
                            hide->engine.userHideWindow(chunk,canStart=canStart,elapsed=android.os.SystemClock::elapsedRealtime,onResult=onResult)
                            show->engine.userShowWindow(chunk,canStart=canStart,elapsed=android.os.SystemClock::elapsedRealtime,onResult=onResult)
                            else->engine.userRestoreWindow(chunk,canStart=canStart,elapsed=android.os.SystemClock::elapsedRealtime,onResult=onResult)
                        }
                        results.addAll(window.results);cursor+=window.started;pipelineStopped=window.stopped
                        if(window.infrastructureFailure)interruptedByException=true
                        android.util.Log.i("bluedotOFF","window: ${window.started} apps ${if(hide)"hide" else if(show)"show" else "restore"}")
                        if(window.reason.isNotBlank())failure=window.reason
                    } else {
                        val start=android.os.SystemClock.elapsedRealtime()
                        var count=0
                        while(cursor<targets.size&&!runner.stopped&&BatchWindow.next(count,android.os.SystemClock.elapsedRealtime()-start)) {
                            if(!canStart()){failure="화면을 떠나서 남은 앱은 바꾸지 않았어요. 이미 끝난 적용과 등록 기록은 그대로예요.";break}
                            report(BatchProgress(cursor,targets.size,BatchPhase.CHECKING))
                            val pkg=targets[cursor]
                            val result=runner.run(pkg){if(lockedRestore!=null)engine.retryLockedRestore(lockedRestore,canStart) else if(show)engine.userShow(it,canStart) else engine.userOne(it,hide,canStart)}
                            rememberResult(result)
                            results.add(result);cursor++;count++
                            if(!result.handled)observed.remove(pkg)
                            report(BatchProgress(cursor,targets.size,BatchPhase.CHECKING))
                        }
                    }
                    if(hide&&results.any{it.success})check(runtimePrefs.edit().putString("verifiedFirmware",active.compatibleFirmware().key).putInt("settlingSchema",2).commit())
                    report(BatchProgress(cursor,targets.size,BatchPhase.CLOSING))
                }
                // Cleanup failures remain separate from target success. Do not open another lease.
                if(warning.isNotEmpty()||failure.isNotEmpty())break
            }
        }
        try {
            if(connectedHelpers!=null)process(connectedHelpers)
            else WirelessWork.runBatch(app,!background && !heldLinkOnly,onCleanup={if(it.isNotBlank())warning=it},
                hold=!background,background=background,idlePort=idlePort,stillWanted=if(heldLinkOnly)canStart else ({true})) { session ->
                process(BatchHelpers { work -> session.run(work) })
            }
        }catch(e:Exception){interruptedByException=true;failure=e.message?:"현재 상태를 확인하지 못했어요."}
        // The placeholder errors below are for display, never evidence of an attempted write.
        val attempted=cursor
        val untouched=if(runner.stopped||pipelineStopped)"앞선 작업의 복원이나 연결을 먼저 확인해야 해서 바꾸지 않았어요." else "작업을 멈춰서 이 앱은 바꾸지 않았어요."
        while(cursor<targets.size){results.add(BatchResult(targets[cursor++],error=untouched))}
        val confirmedWrites=results.count{it.success&&it.packageName in rewrote}
        val outcome=BatchOutcome(hide,results,journal.entries(),observed.values.toList(),warning,failure,show=show,auto=auto,beforeUninstall=beforeUninstall,confirmedWrites=confirmedWrites,
            attemptedCount=attempted,interruptedByException=interruptedByException,unsupportedFirmware=unsupportedFirmware)
        if(timing!=null)WatchDiagnostics.restartWork(app,timing,targets.size,results.count{it.success})
        if(hide&&!show&&auto&&autoSource==ReapplySource.APP_OPEN){
            val verified=results.filter{it.success}
            WatchDiagnostics.openWork(app,verified.size,confirmedWrites)
        }
        // Restore can resolve a dismissed issue too, including when no Activity survives to consume this outcome.
        runCatching{ReapplyNotification.clear(app)}
        if(!hide&&!show&&ScopePreferences(app).pending!=null&&!ScopePreferences(app).finishRestore(outcome))return outcome.copy(error=outcome.error.ifBlank{"일부 앱의 복원을 확인하지 못해 이전 적용 범위를 유지했어요. 설정에서 다시 확인해주세요."})
        return outcome
    }
}
