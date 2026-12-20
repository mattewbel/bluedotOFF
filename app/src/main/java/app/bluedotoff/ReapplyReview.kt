package app.bluedotoff

import android.content.Context
import app.bluedotoff.adb.WirelessWork
import app.bluedotoff.adb.WatchClient
import app.bluedotoff.core.*

data class ReapplyReviewRow(val packages:List<String>,val label:String,val reason:String="",val restoreRequested:Boolean=false)
data class ReapplyReviewState(val rows:List<ReapplyReviewRow> = emptyList(),val loading:Boolean=true,val error:String="",val generation:Long=0)
internal data class ReapplyReviewPlan(val rows:List<ReapplyReviewRow>,val requests:Map<String,ReviewedReapply.Request>,val retryable:Boolean=false)

internal object ReapplyReview {
    /** No writes or reconciliation here. The displayed decision is bound to these exact records. */
    fun read(port:TargetPort,journal:Journal,targets:Set<String>,canRead:()->Boolean):ReapplyReviewPlan {
        val all=journal.entries().filter{it.identity.userId==0}.associateBy{it.identity.packageName}
        val firmware=port.compatibleFirmware()
        check(firmware.osSupported&&firmware.abiProfile.isNotBlank()){"COMPATIBILITY_FAILED"}
        val units=targets.mapNotNull{all[it]}.map{e->e.groupIdentities.map{it.packageName}.ifEmpty{listOf(e.identity.packageName)}.sorted()}.distinct()
        val requests=linkedMapOf<String,ReviewedReapply.Request>();var retryable=false;var incomplete=false
        val rows=units.map { names ->
            check(canRead()){"작업을 멈췄어요."}
            val records=names.mapNotNull(all::get)
            var reason=if(incomplete)"현재 앱 상태를 확인하지 못했어요." else if(records.size!=names.size)"묶음에 든 앱을 모두 확인하지 못했어요." else ""
            val fresh=mutableListOf<Snapshot>()
            if(reason.isBlank())for(e in records) {
                try { fresh+=port.read(e.identity.packageName) }
                catch(error:Exception){
                    when {
                        CurrentReadIssue.retryable(error)->{retryable=true;incomplete=true;reason="현재 앱 상태를 확인하지 못했어요."}
                        error is android.content.pm.PackageManager.NameNotFoundException->reason="현재 관리 중인 앱이 아니에요."
                        else->throw error
                    }
                    break
                }
            }
            if(reason.isBlank()) {
                reason=records.zip(fresh).firstNotNullOfOrNull{(e,s)->ReviewedReapply.blocked(e,s,firmware.key)}?:""
                if(reason.isBlank()&&names.size>1)reason=runCatching{SharedGroupPolicy.validate(fresh)}.exceptionOrNull()?.message?:""
                if(reason.isBlank()&&names.size>1&&records.any{it.groupIdentities.map{it.packageName}.sorted()!=names.sorted()})reason="함께 설정되는 앱을 확인해야 해요."
            }
            if(reason.isBlank())records.zip(fresh).forEach{(e,s)->requests[e.identity.packageName]=ReviewedReapply.Request(e,s,firmware.key)}
            ReapplyReviewRow(names,records.joinToString(", "){it.label.ifBlank{it.identity.packageName}}.ifBlank{names.joinToString(", ")},reason,records.any{it.restoreRequested})
        }
        return ReapplyReviewPlan(rows,requests,retryable)
    }

    /** Same existing session and writer ownership. The confirmation itself never survives process death. */
    fun apply(app:Context,plan:ReapplyReviewPlan,selected:Set<String>,canStart:()->Boolean,report:(BatchProgress)->Unit,
        helpers:BatchHelpers?=null,wait:(Long)->Unit={Thread.sleep(it)},elapsed:()->Long={System.nanoTime()/1_000_000}):BatchOutcome {
        val units=plan.rows.filter{row->row.reason.isBlank()&&row.packages.isNotEmpty()&&row.packages.all{it in selected}}
        require(units.flatMap{it.packages}.toSet()==selected&&selected.isNotEmpty())
        val journal=JournalStore(app);val results=mutableListOf<BatchResult>();val observed=linkedMapOf<String,Snapshot>();val wrote=mutableSetOf<String>()
        var warning="";var failure="";var stop=false;var cursor=0;var unsettledWindow:Set<String> = emptySet()
        fun process(session:BatchHelpers) {
            fun remember(result:BatchResult) {
                results+=result
                if(!result.success) {
                    observed.remove(result.packageName);stop=true
                    if(failure.isBlank())failure=result.error
                }
                // Display/notification faults cannot discard results for writes already in flight.
                // Stop new admissions but keep receiving every settled result from this window.
                try {
                    ReapplyHistoryStore(app).record(result,ReapplySource.MANUAL,rewrote=result.packageName in wrote)
                    if(result.success)WatchClient.clearCompletedRetry(app,result.packageName)
                    report(BatchProgress(results.size,selected.size,BatchPhase.CHECKING))
                } catch(error:Exception) {stop=true;if(failure.isBlank())failure=error.message?:UiText.GENERIC_ERROR}
            }
            while(cursor<units.size && !stop && canStart()) {
                val before=cursor
                report(BatchProgress(results.size,selected.size,BatchPhase.CONNECTING))
                session.run { active ->
                    val observe:(String,Snapshot,Boolean)->Unit={phase,s,changed->active.recordVerification(phase,s,changed);if(changed)wrote+=s.identity.packageName;if(phase=="settled_1500ms")observed[s.identity.packageName]=s}
                    if(units[cursor].packages.size==1) {
                        val chunk=units.drop(cursor).takeWhile{it.packages.size==1}.take(BatchWindow.MAX_TARGETS)
                        val expected=chunk.map{plan.requests.getValue(it.packages.single())}
                        unsettledWindow=chunk.flatMap{it.packages}.toSet()
                        val window=SafetyEngine(active,journal,System::currentTimeMillis,{BootSession.current(app)},wait,observe)
                            .userReviewedReapplyWindow(expected,{!stop&&canStart()},elapsed,::remember)
                        unsettledWindow=emptySet()
                        cursor+=window.started;stop=stop||window.stopped||window.started==0
                        if(failure.isBlank())failure=window.reason
                    } else {
                        val groups=units.drop(cursor).takeWhile{it.packages.size>1}.take(8).map{it.packages}
                        val expected=groups.flatten().map{plan.requests.getValue(it)}
                        var started=0
                        unsettledWindow=groups.flatten().toSet()
                        SharedGroupEngine(active,journal,System::currentTimeMillis,{BootSession.current(app)},wait,observe,reviewed=expected)
                            .executeWindow(groups,true,{!stop&&canStart()},elapsed){names,outcome->
                                started++
                                outcome.fold({entries->entries.map{BatchResult.of(it.identity.packageName,it)}},
                                    {error->names.map{BatchResult(it,error=error.message?:UiText.GENERIC_ERROR)}}).forEach(::remember)
                            }
                        unsettledWindow=emptySet()
                        cursor+=started
                        if(started<groups.size)stop=true
                    }
                }
                // A withdrawn session may return without handing out a backend. Never spin on it.
                if(cursor==before)stop=true
            }
        }
        try {
            if(helpers!=null)process(helpers) else WirelessWork.runBatch(app,true,onCleanup={warning=it},hold=true,background=false){session->process(BatchHelpers{work->session.run(work)})}
        }catch(error:Exception){if(failure.isBlank())failure=error.message?:UiText.GENERIC_ERROR}
        val done=results.map{it.packageName}.toSet()
        if(done.size<selected.size&&failure.isBlank())failure="작업을 멈췄어요."
        results+=(selected-done).map{BatchResult(it,error=if(it in wrote||it in unsettledWindow)"작업 결과를 아직 확인하지 못했어요. 앱 목록에서 다시 확인해 주세요." else "작업을 멈춰서 이 앱은 바꾸지 않았어요.")}
        val latest=try{journal.entries()}catch(_:Exception){if(failure.isBlank())failure="작업 뒤 복원 기록을 확인하지 못했어요. 다시 확인해 주세요.";emptyList()}
        runCatching{ReapplyNotification.clear(app)}
        val succeeded=results.filter{it.success}.map{it.packageName}.toSet()
        return BatchOutcome(true,results,latest,observed.filterKeys{it in succeeded}.values.toList(),warning,failure,confirmedWrites=results.count{it.success&&it.packageName in wrote})
    }
}
