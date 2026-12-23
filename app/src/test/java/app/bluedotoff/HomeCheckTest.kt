package app.bluedotoff

import app.bluedotoff.core.*
import org.junit.Assert.*
import org.junit.Test

class HomeCheckTest {
    @Test fun watch133VerifiesAllRowsWithoutChangingSavedEntries(){
        val saved=(1..216).map{entry(snapshot(it))}
        val initial=saved.map { it.copy() }
        val current=saved.associate{ e ->
            val id=e.identity.packageName
            id to snapshot(id.substringAfter('.').toInt()).copy(fineFlags=0x200)
        }
        val calls=mutableListOf<String>()
        val outcome=checkNotNull(confirmWatchRows(saved,"fw","count:1"){calls+=it;current.getValue(it)})
        assertEquals(current.keys.toList(),calls)
        assertEquals(current.keys,outcome.names)
        assertEquals(current.values.toList(),outcome.snapshots)
        assertEquals(initial,saved)
        val home=UiModel(gate=Gate.READY,entries=saved,connected=true,scopeResolved=true,
            backgroundWatch=true,watchRunning=true,autoReapply=false)
        assertEquals("지난번엔 모두 숨겨졌어요",HomeOverview(home).headline)
        val displayed=home.copy(freshPackages=outcome.names,candidates=outcome.snapshots,hiddenAtOpen=outcome.hidden)
        assertEquals("모두 숨겨졌어요",HomeOverview(displayed).headline)
        assertEquals("등록 앱 216개 확인 완료",HomeOverview(displayed).summary)
        assertFalse(displayed.autoReapply)
    }
    @Test fun watch133NeverCertifiesMixedOldOrReturnedResults(){
        val s=snapshot(1).copy(fineFlags=0x200)
        val saved=listOf(entry(s))
        fun result(next:Snapshot)=confirmWatchRows(saved,"fw","count:1"){next}
        assertNotNull(result(s))
        assertNull(result(s.copy(fineFlags=0x300)))
        assertNull(result(s.copy(identity=s.identity.copy(uid=22222))))
        assertNull(result(s.copy(identity=s.identity.copy(versionCode=2))))
        assertNull(result(s.copy(identity=s.identity.copy(packageName="other"))))
        assertNull(result(s.copy(fineGranted=false)))
        assertNull(confirmWatchRows(saved,"different","count:1"){s})
        assertNull(confirmWatchRows(saved,"fw","count:2"){s})
        assertNull(confirmWatchRows(listOf(saved.first().copy(restoreRequested=true)),"fw","count:1"){error("restore read")})
        assertNull(confirmWatchRows(emptyList(),"fw","count:1"){error("empty read")})
    }
    @Test fun watch133HonorsBusyPendingAndFailedStatesEvenWithAutomaticOff(){
        val e=entry(snapshot(1))
        val m=UiModel(gate=Gate.READY,entries=listOf(e),scopeResolved=true,autoReapply=false,
            backgroundWatch=true,watchRunning=true,connected=true)
        assertTrue(m.canConfirmWatch())
        for(v in listOf(m.copy(scopeResolved=false),m.copy(firmwareNotice=true),m.copy(busy=true),
            m.copy(scopePending=true),m.copy(watchRunning=false),m.copy(autoReapplying=true),
            m.copy(readRetrying=true),m.copy(readRetryInterrupted=true),m.copy(journalProblem=true),
            m.copy(backgroundWatch=false),m.copy(pendingReadPackages=setOf(e.identity.packageName)),
            m.copy(freshPackages=setOf(e.identity.packageName)),m.copy(entries=listOf(e.copy(restoreRequested=true))),
            m.copy(entries=listOf(e.copy(state=TargetState.NEEDS_REAPPLY_POLICY)))))
            assertFalse(v.canConfirmWatch())
    }
    @Test fun returningWithoutAnAndroidEventFindsTheLastRegisteredAppToo() {
        val saved=(1..216).map { entry(snapshot(it)) }
        val m=UiModel(gate=Gate.READY,entries=saved,automaticReady=true,autoReapply=true,scopeResolved=true)
        val pkg=saved.last().identity.packageName
        for (signals in listOf(emptySet(),setOf("unrelated"),setOf(saved.first().identity.packageName))) {
            val filter=checkNotNull(m.returnRead(signals,true,reopened=true))
            val targets=registeredReads(saved,filter)
            assertTrue("A registered app can change silently during a short absence",pkg in targets)
            assertEquals(216,targets.size)
            val observation=HomeCheck()
            val live=targets.associateWith { name ->
                val n=name.substringAfterLast('.').toInt()
                snapshot(n).copy(fineFlags=if(name==pkg)0x300 else 0x200)
            }
            val checked=saved.map { e -> observation.read(e,live,"fw","count:1"){live[e.identity.packageName]} }
            assertEquals(listOf(pkg),m.copy(entries=checked).reapplyTargetPackages.toList())
        }
    }

    @Test fun focusOnlyAndOptOutNeverExpandAnEarlyReturn() {
        val saved=entry(snapshot(1))
        val m=UiModel(gate=Gate.READY,entries=listOf(saved),automaticReady=true,autoReapply=true,scopeResolved=true)
        assertNull(m.returnRead(emptySet(),true,reopened=false))
        assertNull(m.returnRead(emptySet(),false,reopened=true))
        val changed=setOf(saved.identity.packageName)
        assertEquals(changed,m.returnRead(changed,true,reopened=false))
        for (blocked in listOf(m.copy(automaticReady=false),m.copy(autoReapply=false),m.copy(scopeResolved=false),
            m.copy(scopePending=true),m.copy(scopePreview=true),m.copy(pairingExpired=true),
            m.copy(journalProblem=true),m.copy(readRetrying=true),m.copy(readRetryInterrupted=true),m.copy(busy=true),m.copy(gate=Gate.WELCOME),
            m.copy(entries=emptyList()),m.copy(entries=listOf(saved.copy(enabled=false))),
            m.copy(entries=listOf(saved.copy(managementExcluded=true,managementRevision=2L))))) {
            assertNull(blocked.returnRead(emptySet(),true,reopened=true))
        }
    }

    private fun snapshot(i:Int) : Snapshot {
        val pkg="demo.$i"
        return Snapshot(Identity(pkg,0,10001+i,listOf("cert"),1,1,1),pkg,listOf(pkg),
            true,true,true,false,0x300,0x300,0,4,4,false,singletonVerified=true)
    }
    private fun entry(s:Snapshot) = Entry(s.identity,s.label,256,true,TargetState.APPLIED,1,
        "fw","count:1",true,invariantDigest=s.invariantDigest(),settlingVerified=true)

    @Test fun earlierBootReviewIsNeverLiveWithoutIndependentEvidence(){
        val s=snapshot(12).copy(fineFlags=0x200)
        val e=entry(s).copy(state=TargetState.NEEDS_REAPPLY_BOOT)
        val m=UiModel(gate=Gate.READY,autoReapply=false,entries=listOf(e),previousBootReview=setOf(e))
        assertTrue(HomeOverview(m).previous)
        assertFalse(HomeOverview(m).current)
        assertEquals(0,HomeOverview(m).manual)
        assertEquals(1,HomeOverview(m.copy(autoReapply=true)).manual)
        val reconnected=m.copy(connected=true,freshPackages=setOf(s.identity.packageName))
        val same=reconnected.recheckedBoot(emptySet(),listOf(s))
        assertEquals(mapOf(e to s),same.second)
        assertEquals(setOf(e),same.first)
        assertTrue(reconnected.recheckedBoot(emptySet(),emptyList()).first.isEmpty())
        assertTrue(reconnected.recheckedBoot(emptySet(),listOf(s.copy(fineFlags=0x300))).first.isEmpty())
        assertTrue(reconnected.recheckedBoot(emptySet(),listOf(s.copy(coarseGranted=false))).first.isEmpty())
        assertTrue(reconnected.recheckedBoot(emptySet(),listOf(s.copy(peersAuthoritative=false))).first.isEmpty())
        assertTrue(reconnected.recheckedBoot(emptySet(),listOf(s.copy(identity=s.identity.copy(versionCode=3)))).first.isEmpty())
    }
    @Test fun deferredHistoryRequiresFreshMatchingReturnedTarget(){
        val scan=HomeCheck()
        val app=snapshot(1)
        val e=entry(app).copy(state=TargetState.NEEDS_REAPPLY_POLICY)
        val pkg=app.identity.packageName
        fun eligible(record:Entry=e,s:Snapshot?=app)=scan.canDeferHistory(listOf(record),mapOf(pkg to s))
        assertTrue(eligible())
        assertFalse(eligible(entry(app)))
        assertFalse(eligible(e.copy(restoreRequested=true)))
        assertFalse(eligible(e.copy(managementExcluded=true)))
        assertFalse(eligible(s=null))
        assertFalse(eligible(s=app.copy(fineFlags=0x200)))
        assertFalse(eligible(s=app.copy(identity=app.identity.copy(versionCode=2))))
    }

    @Test fun partialReadsKeepTheOtherRegisteredResultsWithoutClaimingAnUnchangedTarget() {
        val saved=(1..216).map { entry(snapshot(it)) }
        val names=saved.map { it.identity.packageName }.toSet()
        val model=UiModel(entries=saved,connected=true,freshPackages=names)
        for (n in listOf(6,1)) {
            val targets=saved.take(n)
            val results=targets.map { BatchResult(it.identity.packageName,it) }
            val reads=(1..n).map { snapshot(it).copy(fineFlags=0) }
            val outcome=BatchOutcome(true,results,saved,reads)
            val batch=HomeBatch(7,2,model)
            assertEquals(216,batch.fresh(7,2,outcome,emptySet(),true,true).size)
            val unobserved=outcome.copy(snapshots=reads.dropLast(1))
            assertFalse(targets.last().identity.packageName in batch.fresh(7,2,unobserved,emptySet(),true,true))
        }
    }

    @Test fun staleDisconnectedRejectedAndFailedBatchesCannotPromoteFreshness() {
        val s=snapshot(1); val e=entry(s)
        val model=UiModel(entries=listOf(e),connected=true,freshPackages=setOf(s.identity.packageName))
        val batch=HomeBatch(7,2,model)
        val result=BatchOutcome(true,listOf(BatchResult(s.identity.packageName,e)),listOf(e),listOf(s))
        assertTrue(batch.fresh(8,2,result,emptySet(),true,true).isEmpty())
        assertTrue(batch.fresh(7,3,result,emptySet(),true,true).isEmpty())
        assertTrue(batch.fresh(7,2,result,emptySet(),false,true).isEmpty())
        assertTrue(batch.fresh(7,2,result,emptySet(),true,false).isEmpty())
        for (bad in listOf(result.copy(error="failed"),result.copy(cleanupWarning="failed"),
            result.copy(interruptedByException=true),result.copy(results=emptyList()),
            result.copy(results=listOf(BatchResult(s.identity.packageName,error="failed"))))) {
            assertTrue(batch.fresh(7,2,bad,emptySet(),true,true).isEmpty())
        }
    }

    @Test fun changedSharedMemberInvalidatesPriorGroupAndNewEventsSurviveConsumption() {
        val a=snapshot(1); val b=snapshot(2); val c=snapshot(3)
        val group=listOf(a.identity,b.identity)
        val entries=listOf(entry(a).copy(groupIdentities=group),entry(b).copy(groupIdentities=group),entry(c))
        val model=UiModel(entries=entries,connected=true,freshPackages=entries.map{it.identity.packageName}.toSet())
        val batch=HomeBatch(7,2,model)
        val result=BatchOutcome(true,listOf(BatchResult(c.identity.packageName,entries.last())),entries,listOf(c))
        assertEquals(setOf(c.identity.packageName),model.freshPackages.withoutChanges(entries,setOf(a.identity.packageName)))
        assertEquals(setOf(c.identity.packageName),batch.fresh(7,2,result,setOf(b.identity.packageName),true,true))
        val changes=HomeChanges()
        changes.changed("a");changes.changed("b")
        val mark=changes.mark()
        changes.changed("a");changes.changed("c")
        changes.consumed(mark,setOf("a","b"))
        assertEquals(setOf("a","c"),changes.remaining())
        changes.consumed(changes.mark(),emptySet())
        assertEquals(setOf("a","c"),changes.remaining())
        changes.consumed(changes.mark(),null)
        assertTrue(changes.remaining().isEmpty())
    }

    @Test fun fullAndPartialChecksReadPeersEvenWithoutSeparateRows() {
        val first=snapshot(1).identity
        val second=snapshot(2).identity
        val group=entry(snapshot(1)).copy(groupIdentities=listOf(first,second))
        val other=entry(snapshot(3))
        val rows=listOf(group,other)
        val names=listOf(first.packageName,second.packageName)
        assertEquals(names+other.identity.packageName,registeredReads(rows,emptySet()))
        assertEquals(names,registeredReads(rows,setOf(second.packageName)))
        assertEquals(names,registeredReads(rows+group.copy(identity=second),setOf(first.packageName)))
        assertTrue(registeredReads(rows,setOf("other")).isEmpty())
    }

    @Test fun missingReadConsumesOnlyItsOwnOldStampAndDoesNotCountAsFresh() {
        val events=HomeChanges()
        events.changed("missing");events.changed("another")
        val mark=events.mark()
        val read=HomeCheck()
        val rows=mapOf("missing" to null, "another" to null)
        read.recordRead(rows)
        events.changed("another")
        events.consumed(mark,read.observed)
        assertEquals(setOf("another"),events.remaining())
        assertTrue(read.hidden.isEmpty() && read.returned.isEmpty())
        assertTrue(rows.values.filterNotNull().isEmpty())
    }

    @Test fun partialReadEvictsMissingObservationFromBothCaches() {
        val missing=snapshot(1)
        val updated=snapshot(2)
        val unrelated=snapshot(3)
        val old=listOf(missing,updated,unrelated)
        val cached=UiModel(candidates=old,freshPackages=old.map { it.identity.packageName }.toSet())
        val actual=updated.copy(fineFlags=0)
        val check=HomeCheck()
        check.recordRead(mapOf(missing.identity.packageName to null, updated.identity.packageName to actual))
        val (rows,fresh)=check.merge(cached,listOf(actual),true)
        assertEquals(listOf(unrelated,actual),rows)
        assertEquals(setOf(unrelated.identity.packageName,actual.identity.packageName),fresh)
        val (all,names)=check.merge(cached,listOf(actual),false)
        assertEquals(listOf(actual),all)
        assertEquals(setOf(actual.identity.packageName),names)
        val removed=HomeCheck()
        removed.recordRead(mapOf(missing.identity.packageName to null))
        val noResults=removed.merge(cached,emptyList(),true)
        assertEquals(old.drop(1),noResults.first)
        assertEquals(cached.freshPackages-missing.identity.packageName,noResults.second)
    }

    @Test fun returnPlanningIncludesPeerEventsAndUsesNewJournalRows() {
        val old=entry(snapshot(1))
        val peer=snapshot(2).identity
        val group=old.copy(groupIdentities=listOf(old.identity,peer))
        val saved=UiModel(entries=listOf(group))
        assertEquals(setOf(peer.packageName),saved.returnTargets(setOf(peer.packageName,"unrelated"),false))
        assertTrue(saved.returnTargets(emptySet(),true).isEmpty())
        val newer=saved.copy(entries=listOf(old.copy(state=TargetState.UNSUPPORTED_STATE)))
        assertEquals(setOf(old.identity.packageName),newer.returnTargets(emptySet(),true))
        assertTrue(newer.returnTargets(emptySet(),false).isEmpty())
    }

    @Test fun priorityRespectsAutomaticPendingDisabledAndReview() {
        val a=entry(snapshot(1)).copy(state=TargetState.NEEDS_REAPPLY_POLICY)
        val b=entry(snapshot(2)).copy(state=TargetState.UNSUPPORTED_STATE)
        val disabled=entry(snapshot(3)).copy(state=TargetState.UNSUPPORTED_STATE,enabled=false)
        val pending=entry(snapshot(4)).copy(state=TargetState.UNSUPPORTED_STATE)
        val m=UiModel(entries=listOf(a,b,disabled,pending),pendingReadPackages=setOf(pending.identity.packageName))
        assertEquals(setOf(a.identity.packageName,b.identity.packageName),m.priorityOnReturn(true))
        assertTrue(m.priorityOnReturn(false).isEmpty())
        assertTrue(m.copy(journalProblem=true).priorityOnReturn(true).isEmpty())
        assertTrue(m.copy(readRetrying=true).priorityOnReturn(true).isEmpty())
    }

    @Test fun foregroundProofSeparatesHiddenVisibleAndUnconfirmedWithoutChangingOtherRecords() {
        val check=HomeCheck()
        val base=snapshot(1)
        val e=entry(base)
        val hidden=base.copy(fineFlags=0)
        val visible=base.copy(fineFlags=0x100)
        // The saved digest differs only by the denied-use flag; the sensitivity bit is omitted.
        val saved=e
        val seen=check.read(saved,mapOf(base.identity.packageName to hidden),"fw","count:1"){hidden}
        assertEquals(TargetState.UNSUPPORTED_STATE,seen.state)
        assertEquals(setOf(seen),check.hidden.values.toSet())
        val display=UiModel(entries=listOf(seen),connected=true,hiddenAtOpen=setOf(seen),
            freshPackages=setOf(seen.identity.packageName),candidates=listOf(hidden))
        assertEquals(1,HomeOverview(display).confirmed)
        assertEquals(0,HomeOverview(display.copy(connected=false)).confirmed)
        assertEquals(0,HomeOverview(display.copy(candidates=listOf(visible))).confirmed)
        val newer=HomeOverview(display.copy(entries=listOf(saved),candidates=listOf(visible)))
        assertEquals(0,newer.confirmed)
        assertEquals("확인 필요",newer.status(saved))
        val held=check.read(saved,mapOf(base.identity.packageName to visible),"fw","count:1"){visible}
        assertEquals(TargetState.UNSUPPORTED_STATE,held.state)
        assertTrue(base.identity.packageName in check.returned)
        val failure=check.read(saved,mapOf(base.identity.packageName to hidden),"fw","count:1"){throw IllegalStateException()}
        assertEquals(TargetState.UNSUPPORTED_STATE,failure.state)
        assertTrue(check.returned.isEmpty())
        assertEquals(TargetState.NEEDS_RECHECK_FIRMWARE,
            check.read(saved,mapOf(base.identity.packageName to hidden),"other","count:1"){hidden}.state)
    }

    @Test fun baselineReconcileAndHomeProofFor216WithSixOrOneFlagChanges() {
        val original=(1..216).map { snapshot(it) }
        val saved=original.map(::entry)
        for (n in listOf(6,1)) {
            val observations=original.mapIndexed { index,s ->
                if(index<n)s.copy(fineFlags=if(index==0)0 else 0x100) else s.copy(fineFlags=0x200)
            }
            val all=observations.associateBy { it.identity.packageName }
            val old=saved.map { e -> Reconcile.read(e,all[e.identity.packageName],"fw","count:1",all) }
            assertEquals(n,old.count { it.state==TargetState.UNSUPPORTED_STATE })
            val home=HomeCheck()
            val checked=saved.map { e -> home.read(e,all,"fw","count:1"){all[e.identity.packageName]} }
            assertEquals(old,checked)
            assertEquals(217-n,HomeOverview(UiModel(connected=true,entries=checked,hiddenAtOpen=home.hidden.values.toSet(),
                freshPackages=all.keys,candidates=observations)).confirmed)
            assertEquals(n-1,home.returned.size)
            assertTrue(saved.all { it.state==TargetState.APPLIED })
        }
    }

    @Test fun disablingAutoStopsQueuedWorkButNeverCancelsAManualRestore() {
        val choice=OpenAutoChoice()
        var enabled=true
        val queued=choice.permit(true){enabled}
        val restore=choice.permit(false){error("manual action must not consult auto")}
        assertTrue(queued())
        choice.cancel()
        enabled=false
        assertFalse(queued())
        assertFalse(choice.permit(true){enabled}())
        assertTrue(restore())
        enabled=true
        assertFalse(queued())
        assertTrue(choice.permit(true){enabled}())
    }

    @Test fun fullCheckWinsAtTenMinutesEvenWithChanges() {
        val clock=RecheckClock(600_000L)
        clock.fullChecked(1_000L)
        assertNull(clock.plan(600_999L,emptySet()))
        assertEquals(setOf("a"),clock.plan(600_999L,setOf("a")))
        assertEquals(emptySet<String>(),clock.plan(601_000L,setOf("a")))
        assertEquals(emptySet<String>(),clock.plan(601_001L,emptySet()))
    }

    @Test fun twoOf216SuccessfulTargetsStillNeedEvidenceForTheOther214(){
        val all=(1..216).map { snapshot(it).copy(fineFlags=0x200) }
        val saved=all.map(::entry)
        val outcome=BatchOutcome(true,saved.take(2).map { BatchResult(it.identity.packageName,it) },
            saved,all.take(2),auto=true)
        val offline=UiModel(gate=Gate.READY,entries=saved,scopeResolved=true,autoReapply=true)
        val coverage=HomeBatch(1,1,offline)
        val partial=offline.copy(connected=true,automaticReady=true,candidates=outcome.snapshots,
            freshPackages=coverage.fresh(1,1,outcome,emptySet(),true,true))
        assertEquals(2,partial.freshPackages.size)
        assertTrue(outcome.cleanAutomaticHide())
        assertTrue(partial.needsBatchDisplayRead())
        assertFalse(HomeOverview(partial).current)
        val reread=HomeCheck().merge(partial,all,false)
        val complete=partial.copy(candidates=reread.first,freshPackages=reread.second)
        assertFalse(complete.needsBatchDisplayRead())
        assertTrue(HomeOverview(complete).current)
        assertEquals("모두 숨겨졌어요",HomeOverview(complete).headline)
        for(blocked in listOf(partial.copy(journalProblem=true),partial.copy(busy=true),
            partial.copy(scopeResolved=false),partial.copy(autoReapply=false),partial.copy(pairingExpired=true),
            partial.copy(pendingReadPackages=setOf("demo.4")),partial.copy(lastCheckFailed=true),
            partial.copy(entries=listOf(saved[0].copy(restoreRequested=true))))){
            assertFalse(blocked.needsBatchDisplayRead())
        }
        for(bad in listOf(outcome.copy(auto=false),outcome.copy(show=true),outcome.copy(hide=false),
            outcome.copy(results=emptyList()),outcome.copy(cleanupWarning="error"),outcome.copy(error="error"),
            outcome.copy(interruptedByException=true),outcome.copy(unsupportedFirmware=true),
            outcome.copy(results=listOf(BatchResult("demo.1",error="failed")))))assertFalse(bad.cleanAutomaticHide())
    }
}
