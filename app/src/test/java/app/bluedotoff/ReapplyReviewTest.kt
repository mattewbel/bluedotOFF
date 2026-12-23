package app.bluedotoff

import android.app.Application
import android.os.Parcel
import app.bluedotoff.core.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class ReapplyReviewTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private val journalFile get()=File(app.noBackupFilesDir,"original-bit-journal.json")
    private val historyFile get()=File(app.filesDir,"reapply-history.jsonl")
    private val firmware=Firmware("samsung",37,"90000","review-fingerprint","review-build","fixture","verified")
    private val ordinaryPkg="test.review.ordinary"
    private val lockedPkg="test.review.locked"
    private val ordinaryId=Identity(ordinaryPkg,0,10503,listOf("ordinary-signer"),10,2,30)
    private val lockedId=Identity(lockedPkg,0,10504,listOf("locked-signer"),11,3,40)

    private fun snapshot(id:Identity,bit:Int=0x300)=Snapshot(id,id.packageName,listOf(id.packageName),
        true,true,true,false,if(bit==0)0x200 else 0x200 or bit,0x300,0,4,4,false,
        peersAuthoritative=true,singletonVerified=true)

    private fun entry(id:Identity,s:Snapshot,state:TargetState=TargetState.NEEDS_REAPPLY_UPDATE,
        originalBit:Int=SENSITIVITY_BIT,restoreRequested:Boolean=false,group:List<Identity> = emptyList())=Entry(
        id,id.packageName,originalBit,true,state,500,firmware.key,"boot",true,
        invariantDigest=s.invariantDigest(),settlingVerified=true,groupIdentities=group,
        restoreRequested=restoreRequested)

    private inner class Port(initial:Map<String,Snapshot>):BinderBackend(app) {
        val snapshots=initial.toMutableMap()
        val reads=mutableListOf<String>()
        val writes=mutableListOf<Pair<String,Int>>()
        val verified=mutableListOf<Pair<String,String>>()
        var readFailure:((String)->Exception?)?=null
        override fun liveShellServer()=true
        override fun verify()=firmware
        override fun compatibleFirmware()=firmware
        override fun read(packageName:String):Snapshot {
            reads+=packageName
            readFailure?.invoke(packageName)?.let{throw it}
            return checkNotNull(snapshots[packageName]){"no fixture snapshot for $packageName"}
        }
        override fun writeFineBit(packageName:String,originalBit:Int) {
            writes+=packageName to originalBit
            val before=checkNotNull(snapshots[packageName])
            snapshots[packageName]=before.copy(fineFlags=(before.fineFlags and SENSITIVITY_BIT.inv()) or originalBit)
        }
        override fun writeFineGroupChecked(expected:List<Snapshot>,wanted:Int) {
            val fresh=expected.map{read(it.identity.packageName)}
            check(SharedGroupPolicy.ownership(expected,fresh))
            check(SharedGroupPolicy.same(expected,fresh,expected.first().bit))
            expected.forEach{writeFineBit(it.identity.packageName,wanted)}
        }
        override fun recordVerification(phase:String,s:Snapshot,wrote:Boolean) { verified+=s.identity.packageName to phase }
        override fun <T> transact(service:String,descriptor:String,method:String,input:(Parcel)->Unit,output:(Parcel)->T):T =
            error("unexpected Binder transaction in fake backend")
    }

    private fun helpers(port:Port)=BatchHelpers{work->work(port)}
    private fun save(vararg entries:Entry) { entries.forEach{assertTrue(JournalStore(app).commit(it))} }
    private fun plan(port:Port,targets:Set<String>)=ReapplyReview.read(port,JournalStore(app),targets){true}

    @Before fun clean() {
        journalFile.delete();File(journalFile.path+".new").delete();historyFile.delete()
    }

    @After fun cleanup() {
        journalFile.delete();File(journalFile.path+".new").delete();historyFile.delete()
    }

    @Test fun stillHiddenAfterUpdateRechecksOnlyTheHiddenAppAndNeverOffersAWrite() {
        val hidden=snapshot(ordinaryId.copy(versionCode=3,lastUpdateTime=90),0)
        val visible=snapshot(lockedId)
        val original=entry(ordinaryId,hidden)
        save(original,entry(lockedId,visible))
        val port=Port(mapOf(ordinaryPkg to hidden,lockedPkg to visible))
        val result=kotlinx.coroutines.runBlocking {
            ReapplyReview.confirm(setOf(ordinaryPkg,lockedPkg)){plan(port,it)}
        }
        assertEquals(listOf(ordinaryPkg,lockedPkg,ordinaryPkg),port.reads)
        assertEquals(setOf(lockedPkg),result.requests.keys)
        assertEquals(original,result.hidden.getValue(ordinaryPkg).entry)
        assertFalse(result.rows.first().selectable)
        assertTrue(result.rows.first().hidden)
        assertThrows(IllegalArgumentException::class.java){
            ReapplyReview.apply(app,result,setOf(ordinaryPkg),{true},{},helpers(port))
        }
        assertTrue(port.writes.isEmpty())
        assertEquals(original,JournalStore(app).entries().single{it.identity==ordinaryId})
    }
    @Test fun indicatorReturningDuringConfirmationRequiresAnExplicitChoice() {
        val hidden=snapshot(ordinaryId,0)
        save(entry(ordinaryId,hidden))
        val port=Port(mapOf(ordinaryPkg to hidden))
        val result=kotlinx.coroutines.runBlocking {
            ReapplyReview.confirm(setOf(ordinaryPkg)){names->
                if(port.reads.isNotEmpty())port.snapshots[ordinaryPkg]=snapshot(ordinaryId)
                plan(port,names)
            }
        }
        assertTrue(result.hidden.isEmpty())
        assertTrue(result.rows.single().selectable)
        assertEquals(SENSITIVITY_BIT,result.requests.getValue(ordinaryPkg).snapshot.bit)
        assertTrue(port.writes.isEmpty())
    }
    @Test fun changedInstallDuringConfirmationCannotSupplySuccessOrSelection() {
        val hidden=snapshot(ordinaryId,0)
        save(entry(ordinaryId,hidden))
        val port=Port(mapOf(ordinaryPkg to hidden))
        val result=kotlinx.coroutines.runBlocking {
            ReapplyReview.confirm(setOf(ordinaryPkg)){names->
                if(port.reads.isNotEmpty())port.snapshots[ordinaryPkg]=snapshot(ordinaryId.copy(versionCode=5))
                plan(port,names)
            }
        }
        assertTrue(result.hidden.isEmpty());assertTrue(result.requests.isEmpty())
        assertFalse(result.rows.single().selectable)
        assertTrue(result.rows.single().reason.isNotEmpty())
    }
    @Test fun allHiddenSharedUnitIsNeverSplitAndRestoreRequestsKeepConsent() {
        val names=listOf(ordinaryPkg,lockedPkg)
        val peers=names.map{snapshot(ordinaryId.copy(packageName=it),0).copy(
            peers=names,sharedUserId="fixture.group",applicationScope=ApplicationScope.GROUPS)}
        val rows=peers.map{entry(it.identity,it,group=peers.map{p->p.identity}).copy(sharedUserId=it.sharedUserId)}
        save(*rows.toTypedArray())
        val port=Port(peers.associateBy{it.identity.packageName})
        val hidden=plan(port,setOf(ordinaryPkg))
        assertEquals(names.toSet(),hidden.hidden.keys)
        assertTrue(hidden.requests.isEmpty());assertFalse(hidden.rows.single().selectable)
        save(rows.first().copy(restoreRequested=true))
        val restore=plan(port,setOf(ordinaryPkg))
        assertTrue(restore.rows.single().restoreRequested)
        assertTrue(restore.rows.single().selectable)
        assertEquals(names.toSet(),restore.requests.keys)
        assertTrue(port.writes.isEmpty())
    }

    @Test fun ordinaryAndStrictLockedRowsBecomeExactManualRequestsAndShowRestoreIntent() {
        val ordinary=snapshot(ordinaryId)
        val locked=snapshot(lockedId,0)
        val ordinaryEntry=entry(ordinaryId,ordinary,TargetState.NEEDS_REAPPLY_POLICY)
        val lockedEntry=entry(lockedId,locked,TargetState.FAILED_ROLLBACK,restoreRequested=true)
        save(ordinaryEntry,lockedEntry)
        val port=Port(mapOf(ordinaryPkg to ordinary,lockedPkg to locked))

        val result=plan(port,setOf(ordinaryPkg,lockedPkg))

        assertEquals(2,result.rows.size)
        assertTrue(result.rows.all{it.reason.isBlank()})
        assertTrue(result.rows.single{it.packages==listOf(lockedPkg)}.restoreRequested)
        assertFalse(result.rows.single{it.packages==listOf(ordinaryPkg)}.restoreRequested)
        assertEquals(ReviewedReapply.Request(ordinaryEntry,ordinary,firmware.key),result.requests[ordinaryPkg])
        assertEquals(ReviewedReapply.Request(lockedEntry,locked,firmware.key),result.requests[lockedPkg])
        assertTrue(port.writes.isEmpty())
    }

    @Test fun reinstallMismatchIsBlockedAndNeverMarkedRetryable() {
        val saved=snapshot(ordinaryId)
        val changed=snapshot(ordinaryId.copy(firstInstallTime=99L))
        save(entry(ordinaryId,saved))
        val port=Port(mapOf(ordinaryPkg to changed))

        val result=plan(port,setOf(ordinaryPkg))

        assertTrue(result.rows.single().reason.isNotBlank())
        assertTrue(result.rows.single().reason.contains("새로 설치"))
        assertFalse(result.retryable)
        assertFalse(ordinaryPkg in result.requests)
        assertTrue(port.writes.isEmpty())
    }

    @Test fun oneBlockedSharedMemberExcludesTheWholeGroupAndPartialSelectionIsRejected() {
        val names=listOf("test.review.groupa","test.review.groupb").sorted()
        val ids=names.mapIndexed{i,p->Identity(p,0,10600,listOf("shared-signer"),20L+i,1,40L+i)}
        val groupSnapshots=ids.mapIndexed{i,id->Snapshot(id,id.packageName,names,true,true,true,false,
            0x300,0x300,0,4,4,false,sharedUserId="review.shared",
            peersAuthoritative=i==0,singletonVerified=true)}
        val groupEntries=ids.mapIndexed{i,id->entry(id,groupSnapshots[i],group=ids)}
        save(*groupEntries.toTypedArray())
        val port=Port(names.zip(groupSnapshots).toMap())

        val result=plan(port,names.toSet())

        assertEquals(1,result.rows.size)
        assertEquals(names,result.rows.single().packages)
        assertTrue(result.rows.single().reason.isNotBlank())
        assertTrue(names.none{it in result.requests})
        assertTrue(port.writes.isEmpty())
        try {
            ReapplyReview.apply(app,result,setOf(names.first()),{true},{},helpers(port))
            fail("partial shared group selection must be rejected")
        } catch (_:IllegalArgumentException) {}
        assertTrue(port.writes.isEmpty())
    }

    @Test fun incompleteCurrentStateIsRetryableButOrdinaryErrorsAndConfirmedMismatchesAreNot() {
        val current=snapshot(ordinaryId)
        save(entry(ordinaryId,current))
        val incomplete=Port(mapOf(ordinaryPkg to current)).apply {
            readFailure={CurrentStateUnavailableException("fixture incomplete state")}
        }
        val retryable=plan(incomplete,setOf(ordinaryPkg))
        assertTrue(retryable.retryable)
        assertTrue(retryable.rows.single().reason.isNotBlank())
        assertTrue(retryable.requests.isEmpty())

        val ordinaryFailure=Port(mapOf(ordinaryPkg to current)).apply {
            readFailure={IllegalStateException("fixture non-retryable failure")}
        }
        val nonRetryable=runCatching{plan(ordinaryFailure,setOf(ordinaryPkg))}.exceptionOrNull()
        assertTrue(nonRetryable is IllegalStateException)
        assertFalse(CurrentReadIssue.retryable(checkNotNull(nonRetryable) as Exception))

        val mismatch=Port(mapOf(ordinaryPkg to snapshot(ordinaryId.copy(uid=10999))))
        val blocked=plan(mismatch,setOf(ordinaryPkg))
        assertFalse(blocked.retryable)
        assertTrue(blocked.requests.isEmpty())
        assertTrue(listOf(incomplete,ordinaryFailure,mismatch).all{it.writes.isEmpty()})
    }

    @Test fun corruptJournalFailsClosedAndIsNotAGetterRetry() {
        journalFile.writeText("{\"schema\":1,\"payload\":\"[]\",\"checksum\":\"bad\"}")
        val port=Port(emptyMap())

        val failure=try {
            ReapplyReview.read(port,JournalStore(app),setOf(ordinaryPkg)){true}
            fail("corrupt journal must fail closed")
            null
        } catch(error:Exception) { error }

        assertNotNull(failure)
        assertFalse(CurrentReadIssue.retryable(checkNotNull(failure)))
        assertTrue(port.reads.isEmpty())
        assertTrue(port.writes.isEmpty())
    }

    @Test fun originalOffRecordCanBeReappliedAndSavedOriginalRemainsZero() {
        val visible=snapshot(ordinaryId)
        val saved=entry(ordinaryId,visible,TargetState.NEEDS_REAPPLY_POLICY,originalBit=0)
        save(saved)
        val port=Port(mapOf(ordinaryPkg to visible))
        val reviewed=plan(port,setOf(ordinaryPkg))

        val result=ReapplyReview.apply(app,reviewed,setOf(ordinaryPkg),{true},{},helpers(port))

        assertTrue(result.results.single().success)
        assertEquals(listOf(ordinaryPkg to 0),port.writes)
        assertEquals(0x200,port.snapshots.getValue(ordinaryPkg).fineFlags)
        val stored=JournalStore(app).entries().single()
        assertEquals(0,stored.originalBit)
        assertEquals(TargetState.APPLIED,stored.state)
        assertTrue(stored.enabled)
        assertFalse(stored.restoreRequested)
    }

    @Test fun reviewedLockedApplyUsesTheSameHelperAndPreservesOriginal256Record() {
        val hidden=snapshot(lockedId,0)
        val saved=entry(lockedId,hidden,TargetState.FAILED_ROLLBACK,restoreRequested=true)
        save(saved)
        val port=Port(mapOf(lockedPkg to hidden))
        val reviewed=plan(port,setOf(lockedPkg))
        assertTrue(reviewed.rows.single().restoreRequested)

        val result=ReapplyReview.apply(app,reviewed,setOf(lockedPkg),{true},{},helpers(port))

        assertTrue(result.results.single().success)
        assertTrue(port.writes.isEmpty()) // The fresh state was already OFF; verify it without a redundant setter.
        val stored=JournalStore(app).entries().single()
        assertEquals(256,stored.originalBit)
        assertEquals(saved.identity,stored.identity)
        assertEquals(saved.invariantDigest,stored.invariantDigest)
        assertEquals(TargetState.APPLIED,stored.state)
        assertFalse(stored.restoreRequested)
        assertTrue(stored.settlingVerified)
    }

    @Test fun stateOrJournalChangeAfterPreviewRefusesWithOriginalRecordUntouched() {
        val visible=snapshot(ordinaryId)
        val saved=entry(ordinaryId,visible)
        save(saved)
        val port=Port(mapOf(ordinaryPkg to visible))
        val reviewed=plan(port,setOf(ordinaryPkg))

        port.snapshots[ordinaryPkg]=visible.copy(coarseGranted=false)
        val changedState=ReapplyReview.apply(app,reviewed,setOf(ordinaryPkg),{true},{},helpers(port))
        assertFalse(changedState.results.single().success)
        assertTrue(port.writes.isEmpty())
        assertEquals(saved,JournalStore(app).entries().single())

        // A fresh preview is also bound to the exact stored record, not merely its package name.
        port.snapshots[ordinaryPkg]=visible
        val second=ReapplyReview.read(port,JournalStore(app),setOf(ordinaryPkg)){true}
        val changedRecord=saved.copy(lastVerifiedTime=saved.lastVerifiedTime+1)
        assertTrue(JournalStore(app).commit(changedRecord))
        val rejected=ReapplyReview.apply(app,second,setOf(ordinaryPkg),{true},{},helpers(port))
        assertFalse(rejected.results.single().success)
        assertTrue(port.writes.isEmpty())
        assertEquals(changedRecord,JournalStore(app).entries().single())
        assertEquals(visible,port.snapshots.getValue(ordinaryPkg))
    }

    @Test fun twoHundredReviewedTargetsUseFiveHelpersAndRetainEveryCheck() {
        // Keep 200 selectable targets (including protected restores) plus 66 already hidden.
        val snapshots=(0 until 266).map { n -> snapshot(ordinaryId.copy(packageName="test.window.app$n",uid=12000+n),if(n%3==0)0 else 0x300) }
        save(*snapshots.mapIndexed { n,s -> entry(s.identity,s,if(n%4==0)TargetState.FAILED_ROLLBACK else TargetState.NEEDS_REAPPLY_UPDATE,
            originalBit=if(n%5==0)0 else 256,restoreRequested=n%4==0) }.toTypedArray())
        val port=Port(snapshots.associateBy{it.identity.packageName})
        val reviewed=plan(port,port.snapshots.keys)
        val selected=reviewed.rows.filter{it.selectable}.flatMap{it.packages}.toSet()
        val skipped=snapshots.filterIndexed{n,s->s.bit==0 && n%4!=0}.map{it.identity.packageName}.toSet()
        assertEquals(66,skipped.size)
        assertEquals(skipped,reviewed.hidden.keys)
        assertEquals(port.snapshots.keys-skipped,selected)
        assertTrue(reviewed.rows.all{it.reason.isBlank()})
        var sessions=0;var time=0L
        val result=ReapplyReview.apply(app,reviewed,selected,{true},{},BatchHelpers{work->sessions++;work(port)},wait={time+=it},elapsed={time})
        assertEquals("completed=" + result.results.count { it.success } + ", writes=" + result.confirmedWrites +
            ", batch=" + result.error + ", first failure=" + result.results.firstOrNull { !it.success }?.error, 5, sessions)
        assertEquals(200,result.results.size)
        assertTrue(result.results.all{it.success})
        assertEquals(snapshots.count{it.bit!=0},result.confirmedWrites)
        assertTrue("virtual overlapping wait: $time",time<=30_000)
        selected.forEach { pkg -> assertEquals(setOf("before","preflight","immediate","settled_500ms","settled_1500ms"),port.verified.filter{it.first==pkg}.map{it.second}.toSet()) }
        val saved=JournalStore(app).entries()
        assertEquals(266,saved.size)
        assertTrue(saved.filter{it.identity.packageName in selected}.all{it.state==TargetState.APPLIED&&it.settlingVerified})
        assertTrue(saved.filter{it.identity.packageName in skipped}.all{it==reviewed.hidden.getValue(it.identity.packageName).entry})
        assertTrue(port.verified.none{it.first in skipped})
    }

    @Test fun reviewedSharedGroupsReuseHelpersWithoutMixingTheirRecords() {
        val snapshots=(0 until 9).flatMap { group ->
            val names=listOf("test.window.group${group}a","test.window.group${group}b")
            names.map { name -> snapshot(ordinaryId.copy(packageName=name,uid=15000+group)).copy(peers=names,sharedUserId="window.$group",applicationScope=ApplicationScope.GROUPS) }
        }
        val entries=snapshots.map { s -> entry(s.identity,s,group=snapshots.filter{it.identity.uid==s.identity.uid}.map{it.identity}).copy(sharedUserId=s.sharedUserId) }
        save(*entries.toTypedArray())
        val port=Port(snapshots.associateBy{it.identity.packageName});val selected=entries.map{it.identity.packageName}.toSet()
        val reviewed=plan(port,selected)
        assertTrue(reviewed.rows.joinToString{it.reason},reviewed.rows.all{it.reason.isBlank()})
        var sessions=0;var time=0L
        val result=ReapplyReview.apply(app,reviewed,selected,{true},{},BatchHelpers{work->sessions++;work(port)},wait={time+=it},elapsed={time})
        assertEquals(2,sessions)
        assertEquals(18,result.results.size)
        assertTrue(result.results.joinToString{it.error},result.results.all{it.success})
        assertEquals(3_000L,time)
        val saved=JournalStore(app).entries().associateBy{it.identity.packageName}
        entries.forEach { e -> assertEquals(e.groupIdentities,saved.getValue(e.identity.packageName).groupIdentities) }
    }

    @Test fun unexpectedWindowExitNeverClaimsAnAttemptedWriteWasUntouched() {
        val current=snapshot(ordinaryId)
        val next=snapshot(lockedId)
        save(entry(ordinaryId,current),entry(lockedId,next))
        val port=Port(mapOf(ordinaryPkg to current,lockedPkg to next))
        val selected=linkedSetOf(ordinaryPkg,lockedPkg)
        val reviewed=plan(port,selected)
        var time=0L
        val result=ReapplyReview.apply(app,reviewed,selected,{
            if(port.writes.isNotEmpty())throw IllegalStateException("fixture unexpected eligibility error")
            true
        },{},helpers(port),wait={time+=it},elapsed={time})
        assertTrue(port.writes.isNotEmpty())
        val attempted=result.results.single{it.packageName==ordinaryPkg}
        assertFalse(attempted.success)
        assertEquals("작업 결과를 아직 확인하지 못했어요. 앱 목록에서 다시 확인해 주세요.",attempted.error)
        assertTrue(result.error.isNotBlank())
    }

    @Test fun checkingReporterFailureKeepsEveryStartedSingleResultAndStopsTheNextChunk() {
        val snapshots=(0 until 50).map { n ->
            snapshot(ordinaryId.copy(packageName="test.window.report$n",uid=16000+n))
        }
        val entries=snapshots.map { entry(it.identity,it) }
        save(*entries.toTypedArray())
        val port=Port(snapshots.associateBy{it.identity.packageName})
        val selected=entries.map{it.identity.packageName}.toCollection(linkedSetOf())
        val reviewed=plan(port,selected)
        // The first window admits twelve in-flight checks. A post-preview invariant change
        // makes one of those checks fail after the other checks have already started.
        val failedPkg=selected.elementAt(5)
        var time=0L
        val result=ReapplyReview.apply(app,reviewed,selected,{true},{progress->
            if(progress.phase==BatchPhase.CHECKING&&progress.completed>0)throw IllegalStateException("fixture reporter failed")
        },helpers(port),wait={delay->
            time+=delay
            if(time==500L)port.snapshots[failedPkg]=port.snapshots.getValue(failedPkg).copy(coarseGranted=false)
        },elapsed={time})

        assertEquals(50,result.results.size)
        val byName=result.results.associateBy{it.packageName}
        val started=selected.take(HideWindowOutcome.MAX_IN_FLIGHT).toSet()
        assertTrue("all already-started names have results",started.all{it in byName})
        assertTrue("the remaining second chunk is not admitted",(selected-started).all{byName.getValue(it).success.not()})
        assertTrue("a started item records the real failed verification",byName.getValue(failedPkg).success.not())
        assertTrue("other started items record successful checks",started.filter{it!=failedPkg}.all{byName.getValue(it).success})
        assertEquals(started,port.writes.map{it.first}.toSet())
        assertTrue(result.error.isNotBlank())
        assertTrue(time<=2_000L)
    }

    @Test fun sharedGroupReporterFailureKeepsBothMemberResultsAndDoesNotStartFollowingSingles() {
        val names=listOf("test.window.report.group.a","test.window.report.group.b").sorted()
        val ids=names.map{p->ordinaryId.copy(packageName=p,uid=17000)}
        val groupSnapshots=ids.map{id->snapshot(id).copy(peers=names,sharedUserId="report.shared",
            applicationScope=ApplicationScope.GROUPS,peersAuthoritative=true)}
        val groupEntries=ids.mapIndexed{i,id->entry(id,groupSnapshots[i],group=ids).copy(sharedUserId="report.shared")}
        val singleSnapshot=snapshot(ordinaryId.copy(packageName="test.window.report.after-group",uid=17100))
        val singleEntry=entry(singleSnapshot.identity,singleSnapshot)
        save(*(groupEntries+singleEntry).toTypedArray())
        val allSnapshots=groupSnapshots+singleSnapshot
        val port=Port(allSnapshots.associateBy{it.identity.packageName})
        val selected=(names+singleSnapshot.identity.packageName).toCollection(linkedSetOf())
        val reviewed=plan(port,selected)
        var time=0L
        val result=ReapplyReview.apply(app,reviewed,selected,{true},{progress->
            if(progress.phase==BatchPhase.CHECKING&&progress.completed>0)throw IllegalStateException("fixture reporter failed")
        },helpers(port),wait={time+=it},elapsed={time})

        val byName=result.results.associateBy{it.packageName}
        assertEquals(3,result.results.size)
        assertTrue("both started group members retain successful outcomes",names.all{byName.getValue(it).success})
        assertFalse("the later single is reported as unstarted",byName.getValue(singleSnapshot.identity.packageName).success)
        assertEquals(names.toSet(),port.writes.map{it.first}.toSet())
        val saved=JournalStore(app).entries().associateBy{it.identity.packageName}
        assertTrue(names.all{saved.getValue(it).state==TargetState.APPLIED&&saved.getValue(it).settlingVerified})
        assertEquals(singleEntry,saved.getValue(singleEntry.identity.packageName))
        assertTrue(result.error.isNotBlank())
    }

    @Test fun connectedWindowsReportCheckingBeforeWorkWithoutAdvancingCompletion() {
        val single=snapshot(ordinaryId)
        val names=listOf("test.review.progressa","test.review.progressb")
        val peers=names.map{snapshot(ordinaryId.copy(packageName=it,uid=17100)).copy(
            peers=names,sharedUserId="review.progress",applicationScope=ApplicationScope.GROUPS)}
        val groupEntries=peers.map{entry(it.identity,it,group=peers.map{p->p.identity}).copy(sharedUserId=it.sharedUserId)}
        save(entry(ordinaryId,single),*groupEntries.toTypedArray())
        val port=Port((listOf(single)+peers).associateBy{it.identity.packageName})
        val selected=linkedSetOf(ordinaryPkg,names[0],names[1])
        val reviewed=plan(port,selected)
        val readsBefore=port.reads.size
        var readsAtChecking=-1
        var sessions=0
        var time=0L
        val seen=mutableListOf<Triple<Int,BatchPhase,Int>>()
        val result=ReapplyReview.apply(app,reviewed,selected,{true},{progress->
            seen+=Triple(sessions,progress.phase,progress.completed)
            if(readsAtChecking<0&&progress.phase==BatchPhase.CHECKING)readsAtChecking=port.reads.size
        },BatchHelpers{work->sessions++;work(port)},wait={time+=it},elapsed={time})

        assertTrue(result.results.joinToString{it.error},result.results.all{it.success})
        assertEquals(readsBefore,readsAtChecking)
        assertEquals(listOf(
            Triple(0,BatchPhase.CONNECTING,0),Triple(1,BatchPhase.CHECKING,0),Triple(1,BatchPhase.CHECKING,1),
            Triple(1,BatchPhase.CONNECTING,1),Triple(2,BatchPhase.CHECKING,1),
            Triple(2,BatchPhase.CHECKING,2),Triple(2,BatchPhase.CHECKING,3)),seen)
    }

    @Test fun failingOrCancelledCheckingReportLeavesTheTargetUntouched() {
        val visible=snapshot(ordinaryId)
        val saved=entry(ordinaryId,visible)
        save(saved)
        listOf(IllegalStateException("fixture progress failure"),
            java.util.concurrent.CancellationException("fixture cancelled")).forEach { error ->
            val port=Port(mapOf(ordinaryPkg to visible))
            val reviewed=plan(port,setOf(ordinaryPkg))
            val readsBefore=port.reads.size
            val result=ReapplyReview.apply(app,reviewed,setOf(ordinaryPkg),{true},{progress->
                if(progress.phase==BatchPhase.CHECKING)throw error
            },helpers(port))
            assertFalse(result.results.single().success)
            assertEquals("작업을 멈춰서 이 앱은 바꾸지 않았어요.",result.results.single().error)
            assertEquals(error.message,result.error)
            assertEquals(readsBefore,port.reads.size)
            assertTrue(port.writes.isEmpty())
            assertEquals(saved,JournalStore(app).entries().single())
            assertFalse(historyFile.exists())
        }
    }

    @Test fun cancellationWhileConnectingStillPreventsWrites() {
        val visible=snapshot(ordinaryId)
        val saved=entry(ordinaryId,visible)
        save(saved)
        val port=Port(mapOf(ordinaryPkg to visible))
        val reviewed=plan(port,setOf(ordinaryPkg))
        var connected=false
        val seen=mutableListOf<BatchProgress>()
        val result=ReapplyReview.apply(app,reviewed,setOf(ordinaryPkg),{!connected},{seen+=it},
            BatchHelpers{work->connected=true;work(port)})
        assertEquals(listOf(BatchProgress(0,1,BatchPhase.CONNECTING),BatchProgress(0,1,BatchPhase.CHECKING)),seen.take(2))
        assertFalse(result.results.single().success)
        assertTrue(port.writes.isEmpty())
        assertEquals(saved,JournalStore(app).entries().single())
    }

    @Test fun pipelineWindowsReportCheckingBeforeTouchingTargets() {
        val names=listOf(ordinaryPkg,lockedPkg)
        listOf(emptyMap<String,List<String>>(),names.associateWith{names}).forEach { groups ->
            val port=Port(mapOf(ordinaryPkg to snapshot(ordinaryId),lockedPkg to snapshot(lockedId)))
            val seen=mutableListOf<BatchProgress>()
            val result=BatchPipeline.run(app=app,targets=names,groupMap=groups,hide=true,show=false,auto=false,
                beforeUninstall=false,reapplying=emptySet(),autoSource=ReapplySource.MANUAL,canStart={true},background=false,
                report={progress->
                    seen+=progress
                    if(progress.phase==BatchPhase.CHECKING)throw IllegalStateException("fixture progress failure")
                },connectedHelpers=helpers(port))
            assertEquals(listOf(BatchProgress(0,2,BatchPhase.CONNECTING),BatchProgress(0,2,BatchPhase.CHECKING)),seen)
            assertTrue(port.reads.isEmpty())
            assertTrue(port.writes.isEmpty())
            assertEquals(2,result.results.size)
            assertTrue(result.results.none{it.success})
            assertEquals(0,result.attemptedCount)
            assertTrue(result.interruptedByException)
            assertEquals("fixture progress failure",result.error)
        }
    }
}
