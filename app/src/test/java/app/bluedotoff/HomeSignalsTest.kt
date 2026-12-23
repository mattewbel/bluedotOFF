package app.bluedotoff

import app.bluedotoff.core.*
import org.junit.Assert.*
import org.junit.Test

class HomeSignalsTest {
    private fun snapshot(i:Int=1):Snapshot {
        val name="sample.app$i"
        return Snapshot(Identity(name,0,11000+i,listOf("cert"),1,1,35),name,listOf(name),
            true,true,true,false,0x300,0x300,0,4,4,false,singletonVerified=true)
    }
    private fun entry(s:Snapshot)=Entry(s.identity,s.label,256,true,TargetState.APPLIED,42,
        "fw","count:1",true,invariantDigest=s.invariantDigest(),settlingVerified=true)
    private val s=snapshot()
    private val row=entry(s)
    private val pkg=s.identity.packageName
    private val model=UiModel(gate=Gate.READY,entries=listOf(row),connected=true,automaticReady=true,
        autoReapply=true,scopeResolved=true)
    private fun read(q:HomeSignals,allow:()->Boolean={true}):HomeSignals.Read {
        assertTrue(q.offer(model,pkg))
        return checkNotNull(q.take(model,allow))
    }
    private fun observed(x:Snapshot=s):Pair<UiModel,HomeCheck> {
        val check=HomeCheck()
        val data=mapOf(pkg to x)
        check.recordRead(data)
        val verified=check.read(row,data,"fw","count:1"){x}
        return model.copy(entries=listOf(verified),freshPackages=setOf(pkg),candidates=listOf(x)) to check
    }

    @Test fun fullReadTimeRequiresAllRegisteredMembersAndUnchangedGeneration(){
        val peer=snapshot(2)
        val grouped=row.copy(groupIdentities=listOf(peer.identity))
        assertFalse(fullReadCovered(listOf(grouped),listOf(s),true))
        assertFalse(fullReadCovered(listOf(grouped),listOf(s,peer),false))
        assertTrue(fullReadCovered(listOf(grouped),listOf(s,peer),true))
        assertFalse(fullReadCovered(listOf(row),emptyList(),true))
    }
    @Test fun absentTargetRequiresFreshEvidenceForThisInstallAndNeverCoversAGroup(){
        val missing=snapshot(2)
        val gone=entry(missing).copy(state=TargetState.MISSING_TARGET)
        val absent=setOf(missing.identity)
        val list=listOf(row,gone)
        assertFalse(fullReadCovered(list,listOf(s),true))
        assertTrue(fullReadCovered(list,listOf(s),true,absent))
        assertTrue(fullReadCovered(listOf(row,gone.copy(enabled=false,state=TargetState.NOT_APPLIED)),listOf(s),true,absent))
        assertFalse(fullReadCovered(list,listOf(s),false,absent))
        assertFalse(fullReadCovered(list,listOf(s),true,setOf(missing.identity.copy(firstInstallTime=2))))
        assertFalse(fullReadCovered(list,listOf(s,missing.copy(identity=missing.identity.copy(firstInstallTime=2))),true,absent))
        assertFalse(fullReadCovered(listOf(row.copy(groupIdentities=listOf(s.identity,missing.identity))),listOf(s),true,absent))
        assertFalse(fullReadCovered(listOf(gone.copy(groupIdentities=listOf(s.identity,missing.identity))),listOf(s),true,absent))
    }
    @Test fun manualReadCanSuspendAnExistingHintWithoutCreatingIntent(){
        val q=HomeSignals()
        val old=read(q)
        q.suspendReads()
        assertFalse(old.current())
        assertEquals(setOf(pkg),q.pending())
        val replacement=checkNotNull(q.take(model){true})
        q.finish(old)
        q.suspendReads()
        assertFalse(replacement.current())
        assertEquals(setOf(pkg),q.pending())
        val empty=HomeSignals()
        empty.suspendReads()
        assertNull(empty.take(model){true})
        q.cancel()
        assertNull(q.take(model){true})
    }
    @Test fun duplicateSignalsCoalesceAndNormalReadCanCoverBoth(){
        val q=HomeSignals()
        repeat(12){assertTrue(q.offer(model,pkg))}
        assertEquals(setOf(pkg),q.pending())
        assertNull(q.take(model.copy(freshPackages=setOf(pkg))){true})
        assertTrue(q.pending().isEmpty())
        assertNull(q.take(model){true})
    }
    @Test fun ordinaryBatchUsesItsOwnBudgetAndCannotBeReplayed(){
        val q=HomeSignals()
        q.offer(model,pkg)
        q.attempted(listOf(pkg))
        assertFalse(q.offer(model,pkg))
        assertNull(q.take(model){true})
        q.cancel()
        assertFalse(q.offer(model,pkg))
        q.nextLink()
        assertTrue(q.offer(model,pkg))
    }
    @Test fun displayedReturnAloneCannotGrantAutomaticIntent(){
        val q=HomeSignals()
        val (displayed,check)=observed()
        assertFalse(q.offer(displayed,pkg))
        assertTrue(q.offer(model,pkg))
        val pass=checkNotNull(q.take(displayed){true})
        assertEquals(displayed.entries.single(),pass.records[pkg])
        assertTrue(displayed.signalTargets(pass,HomeCheck()).isEmpty())
        assertEquals(listOf(pkg),displayed.signalTargets(pass,check))
    }
    @Test fun onlyALaterConfirmedOrdinaryHideCanAcceptANewEvent(){
        val q=HomeSignals()
        val confirmed=model.copy(freshPackages=setOf(pkg))
        q.attempted(listOf(pkg),ordinaryAuto=true)
        assertFalse(q.offer(model,pkg))
        q.confirmed(model)
        assertFalse(q.offer(model,pkg))
        q.confirmed(confirmed)
        assertTrue(q.offer(model,pkg))
        q.attempted(listOf(pkg))
        q.confirmed(confirmed)
        assertFalse(q.offer(model,pkg))
    }
    @Test fun mixedProofsNeverUnpinTheOrdinaryMember(){
        val (verified,checked)=observed(s.copy(fineFlags=0x100))
        val proof=checked.returned.getValue(pkg)
        val other=entry(snapshot(2)).copy(state=TargetState.NEEDS_REAPPLY_POLICY)
        val second=other.identity.packageName
        val selected=mapOf(pkg to row.identity,second to other.identity)
        val plan=AutomaticReapply(selected,mapOf(second to other),onOpen=mapOf(pkg to proof))
        plan.requireRegistered(pkg,verified.entries.single())
        plan.requireRegistered(second,other)
        assertThrows(SafetyException::class.java){ plan.requireRegistered(second,other.copy(restoreRequested=true)) }
        assertThrows(IllegalArgumentException::class.java){
            AutomaticReapply(selected,mapOf(pkg to row),onOpen=mapOf(pkg to proof))
        }
        assertThrows(IllegalArgumentException::class.java){
            AutomaticReapply(selected+("uncovered" to snapshot(3).identity),mapOf(second to other),onOpen=mapOf(pkg to proof))
        }
        assertThrows(IllegalArgumentException::class.java){
            AutomaticReapply(selected,mapOf(second to other),backgroundRestart=true,onOpen=mapOf(pkg to proof))
        }
    }
    @Test fun firstTargetDoesNotConsumeTheLaterOne(){
        val second=entry(snapshot(2))
        val other=second.identity.packageName
        val two=model.copy(entries=listOf(row,second))
        val q=HomeSignals()
        assertTrue(q.offer(two,pkg))
        assertTrue(q.offer(two,other))
        q.attempted(listOf(pkg))
        assertEquals(setOf(other),q.pending())
        assertEquals(setOf(other),q.take(two){true}?.records?.keys)
        assertTrue(q.offer(two,other))
        q.discardPending()
        assertTrue(q.pending().isEmpty())
    }
    @Test fun unrelatedReturnedAppsAreNeverInTheSignalPlan(){
        val q=HomeSignals()
        val pass=read(q)
        val (result,check)=observed()
        val third=entry(snapshot(3)).copy(state=TargetState.NEEDS_REAPPLY_POLICY)
        val all=result.copy(entries=result.entries+third,freshPackages=setOf(pkg,third.identity.packageName))
        assertEquals(2,all.reapplyTargetPackages.size)
        assertEquals(listOf(pkg),all.signalTargets(pass,check))
        assertTrue(all.signalTargets(pass,HomeCheck()).isEmpty())
        assertTrue(all.copy(freshPackages=emptySet()).signalTargets(pass,check).isEmpty())
        assertTrue(all.copy(pendingReadPackages=setOf(pkg)).signalTargets(pass,check).isEmpty())
        q.cancel()
        assertTrue(all.signalTargets(pass,check).isEmpty())
    }
    @Test fun hiddenOrChangedIdentityDoesNotWrite(){
        val pass=read(HomeSignals())
        for(x in listOf(s.copy(fineFlags=0x200),s.copy(identity=s.identity.copy(lastUpdateTime=55)),
            s.copy(singletonVerified=false),s.copy(fineGranted=false),s.copy(peers=listOf(pkg,"extra")))){
            val (result,check)=observed(x)
            assertTrue(result.signalTargets(pass,check).isEmpty())
        }
    }
    @Test fun deniedFlagDriftStillNeedsAFreshVerifiedProof(){
        val pass=read(HomeSignals())
        val (result,check)=observed(s.copy(fineFlags=0x100))
        assertEquals(TargetState.UNSUPPORTED_STATE,result.entries.single().state)
        assertEquals(listOf(pkg),result.signalTargets(pass,check))
        check.returned.clear()
        assertTrue(result.signalTargets(pass,check).isEmpty())
    }
    @Test fun noQueueForOptOutWatchSetupOrUserReview(){
        for(blocked in listOf(model.copy(autoReapply=false),model.copy(backgroundWatch=true),
            model.copy(watchRunning=true),model.copy(journalProblem=true),model.copy(scopePreview=true),
            model.copy(scopePending=true),model.copy(scopeResolved=false),model.copy(shizuku=true),
            model.copy(pcOnly=true),model.copy(page=Page.RESTORE),model.copy(page=Page.PICK),
            model.copy(page=Page.HISTORY),model.copy(page=Page.DETAIL),model.copy(page=Page.SETTINGS),
            model.copy(firmwareNotice=true),model.copy(readRetrying=true),model.copy(readRetryInterrupted=true),
            model.copy(pairingExpired=true),model.copy(uninstallCheck=1),model.copy(pendingReadPackages=setOf(pkg)))){
            assertFalse(HomeSignals().offer(blocked,pkg))
        }
    }
    @Test fun ineligibleEntriesAndNewlyInstalledAppsNeverEnter(){
        for(e in listOf(row.copy(enabled=false),row.copy(restoreRequested=true),
            row.copy(managementExcluded=true),row.copy(settlingVerified=false),
            row.copy(state=TargetState.NEEDS_REVIEW),row.copy(retryHide=true),
            row.copy(groupIdentities=listOf(s.identity,snapshot(2).identity)),
            row.copy(sharedUserId="other"),row.copy(invariantDigest=""))){
            assertFalse(HomeSignals().offer(model.copy(entries=listOf(e)),pkg))
        }
        assertFalse(HomeSignals().offer(model,"other"))
        assertFalse(HomeSignals().offer(model.copy(approvedGroups=listOf(listOf(pkg,"other"))),pkg))
    }
    @Test fun linkLossAndCancelledVisitsRevokeInflightWork(){
        val q=HomeSignals()
        var allowed=true
        val pass=read(q){allowed}
        assertTrue(pass.current())
        allowed=false
        assertFalse(pass.current())
        q.nextLink()
        allowed=true
        assertFalse(pass.current())
        val fresh=read(q)
        q.cancel()
        assertFalse(fresh.current())
    }
    @Test fun finiteVisitBudgetEvenWithManySignals(){
        val q=HomeSignals()
        repeat(HomeSignals.MAX_PASSES){read(q)}
        assertFalse(q.offer(model,pkg))
        q.cancel()
        assertFalse(q.offer(model,pkg))
        q.nextLink()
        assertTrue(q.offer(model,pkg))
    }
    @Test fun replacedRowCannotStartAndEmptyScopeNeverBecomesAFullRead(){
        val q=HomeSignals()
        assertTrue(q.offer(model,pkg))
        assertNull(q.take(model.copy(entries=listOf(row.copy(lastVerifiedTime=90)))){true})
        assertNull(q.take(model){true})
        assertThrows(IllegalArgumentException::class.java){HomeSignals.Read(HomeSignals.Lease(),emptyMap()){true}}
    }
}
