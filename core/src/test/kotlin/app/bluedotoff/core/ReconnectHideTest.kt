package app.bluedotoff.core

import org.junit.Assert.*
import org.junit.Test

class ReconnectHideTest {
    private class Trial(count:Int=1) {
        val rig=HidePipelineTest.Rig(count)
        val pkg=rig.names.last()
        val original=rig.snapshots.getValue(pkg)
        val seen=mutableListOf<BatchResult>()
        var eligible=true
        var pauses=0
        var returns=1
        var point="immediate"
        var duringPause:()->Unit={}
        var callback:(BatchResult)->Unit={}
        var boot="count:4"
        var service:TargetPort=rig.port
        init {
            for((name,s) in rig.snapshots){
                rig.records[name]=Entry(s.identity,name,SENSITIVITY_BIT,true,TargetState.NEEDS_REAPPLY_POLICY,1,
                    rig.firmware.key,boot,true,invariantDigest=s.invariantDigest(),settlingVerified=true)
            }
            rig.onPhase={phase,s,wrote->
                if(phase==point && wrote && s.identity.packageName==pkg && returns>0){
                    returns--
                    rig.snapshots[pkg]=original
                }
            }
        }
        fun record(edit:(Entry)->Entry) {rig.records[pkg]=edit(rig.records.getValue(pkg))}
        fun run():HideWindowOutcome {
            val selection=AutomaticReapply(rig.snapshots.mapValues{it.value.identity})
            val engine=SafetyEngine(service,rig.journal,{rig.clock},{boot},wait={ms->
                rig.clock+=ms
                if(ms==750L){pauses++;duringPause()}
            },observe=rig.onPhase,automaticReapply=selection)
            return engine.reconnectHideWindow(rig.names,{rig.active},{eligible},{rig.clock}){seen+=it;callback(it)}
        }
        fun stopped(infrastructure:Boolean=false){
            val recordsOriginal=rig.records.getValue(pkg).originalBit
            val result=run()
            assertTrue(result.stopped)
            assertEquals(infrastructure,result.infrastructureFailure)
            assertFalse(result.results.all{it.success})
            val rolledBackOff=recordsOriginal==0
            assertEquals(if(rolledBackOff)2 else 1,rig.writes.count{it.first==pkg && it.second==0})
            if(rolledBackOff){
                assertEquals(0,rig.snapshots.getValue(pkg).bit)
                assertEquals(0,rig.records.getValue(pkg).originalBit)
                assertEquals(0,pauses)
            }
            assertEquals(result.results.size,seen.size)
        }
    }

    @Test fun confirmationAndRetryInTwoHundredSixteenRowsOnlyTouchReturnedTarget(){
        val t=Trial()
        repeat(215){i->
            val id=t.original.identity.copy(packageName="test.keep$i",uid=20000+i)
            t.rig.records[id.packageName]=t.rig.records.getValue(t.pkg).copy(identity=id,state=TargetState.APPLIED)
        }
        val kept=t.rig.records-t.pkg
        val result=t.run()
        assertTrue(result.results.single().success)
        assertEquals(216,t.rig.records.values.count{it.state==TargetState.APPLIED})
        assertEquals(kept,t.rig.records-t.pkg)
        assertEquals(listOf(t.pkg,t.pkg),t.rig.writes.map{it.first})
        assertEquals(1,t.pauses)
        assertEquals(result.results,t.seen)
        assertEquals(2750L,t.rig.clock)
        assertEquals(SENSITIVITY_BIT,t.rig.records.getValue(t.pkg).originalBit)
    }
    @Test fun drainsPeerBeforeOneRetryAndReportsOnce(){
        val t=Trial(2)
        t.duringPause={assertEquals(TargetState.APPLIED,t.rig.records.getValue(t.rig.names.first()).state)}
        val res=t.run()
        assertFalse(res.stopped)
        assertEquals(2,res.started)
        assertEquals(t.rig.names+t.pkg,t.rig.writes.map{it.first})
        assertTrue(t.seen.all{it.success})
        assertEquals(2,t.seen.size)
    }
    @Test fun ordinarySuccessNeverWaitsExtra(){
        val t=Trial().apply{returns=0}
        assertTrue(t.run().results.single().success)
        assertEquals(0,t.pauses)
        assertEquals(1500L,t.rig.clock)
    }
    @Test fun oneMoreReturnIsLeftForTheNextVisit(){
        val t=Trial().apply{returns=5}
        val res=t.run()
        assertTrue(res.stopped)
        assertTrue(res.results.single().entry!!.retryHide)
        assertEquals(1,t.pauses)
        assertEquals(2,t.rig.writes.size)
    }
    @Test fun unconfirmedSetterCannotEarnAnotherAttempt(){
        val t=Trial()
        t.rig.afterWrite={t.rig.snapshots[t.pkg]=t.original}
        t.stopped()
        assertEquals(0,t.pauses)
    }
    @Test fun noSecondAttemptOnTransportOrSetterFailure(){
        for(setter in listOf(true,false)){
            val t=Trial()
            var fail=true
            if(setter)t.rig.afterWrite={if(fail){fail=false;throw java.io.IOException()}}
            else t.rig.onRead={_,s->if(fail && t.rig.clock>=500){fail=false;throw java.io.IOException()};s}
            t.stopped()
            assertEquals(0,t.pauses)
        }
    }
    @Test fun changedBitRequiresVerifiedReturnWithoutRollbackSetter(){
        val t=Trial()
        t.rig.onRead={_,s->if(t.rig.clock==500L && s.bit==SENSITIVITY_BIT){
            t.rig.snapshots[t.pkg]=s.copy(fineFlags=s.fineFlags and SENSITIVITY_BIT.inv())
        };s}
        t.stopped()
        assertEquals(0,t.pauses)
        assertEquals(listOf(0,SENSITIVITY_BIT),t.rig.writes.map{it.second})
    }
    @Test fun noRetryForTwoFailures(){
        val t=Trial(2)
        val prior=t.rig.snapshots.toMap()
        t.rig.onPhase={phase,s,_->if(phase=="immediate")t.rig.snapshots[s.identity.packageName]=prior.getValue(s.identity.packageName)}
        t.stopped()
        assertEquals(0,t.pauses)
        assertTrue(t.seen.none{it.success})
    }
    @Test fun noRetryWhenTheOtherCallbackFailed(){
        val t=Trial(2)
        t.callback={if(it.success)error("callback")}
        assertTrue(t.run().infrastructureFailure)
        assertEquals(0,t.pauses)
    }
    @Test fun foregroundAndConsentMustSurviveThePause(){
        for(disable in listOf(true,false)){
            val t=Trial()
            t.duringPause={if(disable)t.eligible=false else t.rig.active=false}
            t.stopped()
            assertEquals(1,t.pauses)
        }
    }
    @Test fun vetoBetweenPendingAndCheckedWrite(){
        val t=Trial()
        t.duringPause={t.rig.onCommit={if(it.state==TargetState.PENDING_HIDE)t.eligible=false}}
        t.stopped()
        assertEquals(1,t.pauses)
    }
    @Test fun changesToLivePermissionsOrInstallationCannotBeInherited(){
        val changes=listOf<(Snapshot)->Snapshot>(
            {it.copy(fineGranted=false)}, {it.copy(backgroundGranted=true)}, {it.copy(coarseFlags=0)},
            {it.copy(fineFlags=it.fineFlags xor 0x200)}, {it.copy(peers=it.peers+"test.other")},
            {it.copy(identity=it.identity.copy(versionCode=2))},{it.copy(identity=it.identity.copy(uid=19001))},
            {it.copy(identity=it.identity.copy(firstInstallTime=20))},{it.copy(identity=it.identity.copy(signers=listOf("other")))},
            {it.copy(applicationScope=ApplicationScope.ALL)},{it.copy(fineFlags=it.fineFlags and 256.inv())})
        for(change in changes){
            val t=Trial()
            t.duringPause={t.rig.snapshots[t.pkg]=change(t.original)}
            t.stopped()
            assertEquals(1,t.pauses)
        }
    }
    @Test fun durableOptOutAndRestoreTakePriority(){
        for(change in listOf<(Entry)->Entry>({it.copy(restoreRequested=true)},{it.copy(managementExcluded=true)},
                {it.copy(managementRevision=1)},{it.copy(enabled=false)},{it.copy(retryHide=false)})){
            val t=Trial()
            t.duringPause={t.record(change)}
            t.stopped()
            assertEquals(1,t.pauses)
            assertEquals(change(t.rig.records.getValue(t.pkg)),t.rig.records.getValue(t.pkg))
        }
    }
    @Test fun staleSessionOrUnreadableJournalDuringWaitCannotRetry(){
        for(kind in 0..3){
            val t=Trial()
            var firmware=t.rig.firmware
            t.service=object:TargetPort by t.rig.port { override fun compatibleFirmware()=firmware }
            t.duringPause={when(kind){
                0->t.boot="count:5"
                1->firmware=firmware.copy(fingerprint="new")
                2->t.rig.corruptRead=true
                else->t.rig.disconnected=true
            }}
            t.stopped(infrastructure=kind>=2)
            assertEquals(1,t.pauses)
        }
    }
    @Test fun noRetryForExistingFailureBootUpdateOrLostOriginal(){
        for(change in listOf<(Entry)->Entry>({it.copy(state=TargetState.FAILED_SAFE,retryHide=true)},
                {it.copy(state=TargetState.NEEDS_REAPPLY_UPDATE)},{it.copy(state=TargetState.NEEDS_REAPPLY_BOOT)},
                {it.copy(originalBit=0)},{it.copy(changedByUs=false)},{it.copy(settlingVerified=false)})){
            val t=Trial()
            t.record(change)
            t.stopped()
            assertEquals(0,t.pauses)
        }
    }
}
