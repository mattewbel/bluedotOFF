package app.bluedotoff.core

import org.junit.Assert.*
import org.junit.Test

class OpenRecheckTest {
    private val fw=Firmware("samsung",37,"90000","fp","id","Galaxy","abi")
    private val boot="count:7"
    private val pkg="test.app"
    private val id=Identity(pkg,0,10152,listOf("signed"),123,321,789)
    private val base=Snapshot(id,pkg,listOf(pkg),true,true,true,false,1,257,0,4,4,false,singletonVerified=true)
    private fun entry(s:Snapshot=base,original:Int=256)=Entry(id,pkg,original,true,TargetState.APPLIED,
        40,fw.key,boot,original!=0,invariantDigest=s.invariantDigest(),settlingVerified=true)
    private val returned=base.copy(fineFlags=769,coarseFlags=769)
    private fun check(e:Entry=entry(),s:Snapshot=returned,second:Snapshot?=s):OpenRecheck? {
        val held=Reconcile.read(e,s,fw.key,boot)
        return OpenRecheck.confirm(e,held,s,fw.key,boot){second}
    }
    @Test fun deniedIndicatorsOnlyInEitherDirectionWithBothOriginals() {
        for(f in listOf(0,512))for(c in listOf(0,512))for(df in listOf(0,512))for(dc in listOf(0,512)){
            val prior=base.copy(fineFlags=1+f,coarseFlags=257+c)
            for(old in listOf(0,256))for(bit in listOf(0,256)){
                val live=prior.copy(fineFlags=(prior.fineFlags xor df)+bit,coarseFlags=prior.coarseFlags xor dc)
                val e=entry(prior,old)
                val proof=check(e,live)
                if(df+dc==0){assertNull(proof);continue}
                assertNotNull(proof)
                assertEquals(bit==0,proof!!.hidden)
                assertEquals(e.invariantDigest,proof.held.invariantDigest)
                assertEquals("otherPermissionState",WatchPolicy.skipReason(listOf(e),listOf(live),fw,boot))
                assertFalse(proof.held.needsReapply)
                assertFalse(WatchPolicy.eligible(proof.held))
            }
        }
    }
    @Test fun otherStateChangesStayManualEvenWhenMetadataAlsoChanged(){
        val s=returned
        for(bad in listOf(s.copy(fineFlags=s.fineFlags xor 2),s.copy(coarseFlags=s.coarseFlags xor 256),
            s.copy(backgroundFlags=512),s.copy(backgroundGranted=true),s.copy(coarseMode=0),s.copy(fineMode=0),
            s.copy(coarseGranted=false),s.copy(fineGranted=false),s.copy(fineDeclared=false),s.copy(coarseDeclared=false),
            s.copy(systemCritical=true),s.copy(persistent=true),s.copy(criticalPackage=true),
            s.copy(identity=id.copy(uid=id.uid+1)),s.copy(identity=id.copy(versionCode=322)),
            s.copy(identity=id.copy(lastUpdateTime=790)),s.copy(identity=id.copy(firstInstallTime=122)),
            s.copy(identity=id.copy(signers=listOf("signed","other"))),s.copy(identity=id.copy(userId=1)),
            s.copy(sharedUserId="group"),s.copy(peers=listOf(pkg,"other")),s.copy(peersAuthoritative=false),
            s.copy(singletonVerified=false))){
            assertNull(check(s=bad))
            assertNull(check(second=bad))
        }
        assertNull(check(second=null))
        assertNull(check(second=base))
    }
    @Test fun cannotOverrideRegistrationOrInterruptedOperations(){
        val e=entry()
        for(bad in listOf(e.copy(enabled=false),e.copy(restoreRequested=true),e.copy(managementExcluded=true),
            e.copy(settlingVerified=false),e.copy(locationRetired=true),e.copy(firmware="unknown"),
            e.copy(bootSession="count:6"),e.copy(bootSession="estimate:7"),e.copy(invariantDigest=""),
            e.copy(groupIdentities=listOf(id)),e.copy(sharedUserId="group"),e.copy(retryHide=true),
            e.copy(holdUpdateKnown=false)))assertNull(check(bad))
        for(state in TargetState.entries)if(state !in setOf(TargetState.UNSUPPORTED_STATE,TargetState.APPLIED,TargetState.NEEDS_REAPPLY_POLICY))
            assertNull(state.name,check(e.copy(state=state)))
        assertEquals(TargetState.FAILED_ROLLBACK,Reconcile.read(e.copy(state=TargetState.PENDING_HIDE),returned,fw.key,boot).state)
    }
    @Test fun actualLivePreflightPinsSnapshotRecordFirmwareAndBoot(){
        val proof=check()!!
        val auto=AutomaticReapply(mapOf(pkg to id),onOpen=mapOf(pkg to proof))
        val held=proof.held
        auto.requireRegistered(pkg,held)
        auto.requireRegistered(pkg,held,returned,fw.key,boot)
        fun refused(block:()->Unit){try{block();fail("should have refused")}catch(_:SafetyException){}}
        refused{auto.requireRegistered(pkg,held.copy(restoreRequested=true))}
        refused{auto.requireRegistered(pkg,held.copy(managementRevision=1))}
        refused{auto.requireRegistered(pkg,held,returned,"changed",boot)}
        refused{auto.requireRegistered(pkg,held,returned,fw.key,"count:8")}
        refused{auto.requireRegistered(pkg,held,returned.copy(coarseFlags=257),fw.key,boot)}
        refused{auto.requireRegistered(pkg,held,returned.copy(fineFlags=513),fw.key,boot)}
        refused{AutomaticReapply(mapOf(pkg to id)).requireRegistered(pkg,held)}
        assertTrue(runCatching {AutomaticReapply(mapOf(pkg to id),backgroundRestart=true,onOpen=mapOf(pkg to proof))}.isFailure)
    }
    @Test fun interruptAfterPendingCannotAuthorizeFurtherHides() = interruption(0)
    @Test fun interruptionAfterSetterLeavesOriginalAvailable() = interruption(1)
    @Test fun checkFailureAtHalfSecondDoesNotStartAnotherHide() = interruption(2)
    @Test fun failedRollbackAfterHalfSecondStaysLocked() = interruption(3)
    @Test fun choiceRevokedBeforeWriteStopsHide() = interruption(4)
    private fun interruption(step:Int) {
        for(original in listOf(0,256)) {
            val proof=check(entry(original=original))!!
            var record=proof.held
            var live=returned
            var failRead=false
            val writes=mutableListOf<Int>()
            val journal=object:Journal{
                override fun entries()=listOf(record)
                override fun commit(entry:Entry):Boolean {
                    record=entry
                    return true
                }
            }
            class SimulatedExit:Error()
            val port=object:TargetPort{
                override fun compatibleFirmware()=fw
                override fun read(packageName:String):Snapshot {
                    if(step==0 && record.state==TargetState.PENDING_HIDE)throw SimulatedExit()
                    if(failRead){
                        if(step==2)failRead=false
                        throw IllegalStateException("read unavailable")
                    }
                    return live
                }
                override fun writeFineBit(packageName:String,originalBit:Int){
                    writes+=originalBit
                    live=live.copy(fineFlags=live.fineFlags and 256.inv() or originalBit)
                    if(step==1) throw SimulatedExit()
                }
            }
            val batch=AutomaticReapply(mapOf(pkg to id),onOpen=mapOf(pkg to proof))
            val engine=SafetyEngine(port,journal,{450},{boot},wait={delay->
                if(delay==500L && step in 2..3)failRead=true
            },automaticReapply=batch)
            try {
                engine.userOne(pkg,true){step!=4 || record.state!=TargetState.PENDING_HIDE}
                assertTrue(step>=2)
            } catch(_:SimulatedExit) {
                assertTrue(step in 0..1)
                assertEquals(TargetState.PENDING_HIDE,record.state)
                assertTrue(WatchPolicy.interrupted(record))
            }
            if(step==0 || step==4)assertTrue(writes.isEmpty()) else assertEquals(0,writes.first())
            if(step==2)assertEquals(original,live.bit)
            val after=Reconcile.read(record,live,fw.key,boot,freshRead={live})
            assertEquals(original,after.originalBit)
            assertTrue(after.enabled)
            assertFalse(after.needsReapply)
            assertFalse(WatchPolicy.eligible(after))
            assertFalse(OpenRecheck.candidate(after))
            assertFalse(after.retryHide)
            if(step==3) {
                assertEquals(TargetState.FAILED_ROLLBACK,record.state)
                assertEquals(record,Reconcile.read(record,null,fw.key,boot))
            }
            // A later independent read can verify a return to the original, but must still hold manually.
            if(step==3 && live.bit!=original)assertEquals(TargetState.FAILED_ROLLBACK,after.state)
            else assertTrue(after.manualHold)
        }
    }
    @Test fun normalWriterPreservesAllOtherFlagsAndOriginalRestoration(){
        for(original in listOf(0,256))for(race in listOf(false,true)){
            val proof=check(entry(original=original))!!
            val selection=AutomaticReapply(mapOf(pkg to id),onOpen=mapOf(pkg to proof))
            var record=proof.held
            var live=returned
            val writes=mutableListOf<Int>()
            val journal=object:Journal{
                override fun entries()=listOf(record)
                override fun commit(entry:Entry):Boolean {
                    record=entry
                    if(entry.state==TargetState.PENDING_HIDE){
                        assertFalse(entry.retryHide || entry.changedByUs)
                        assertFalse(Reconcile.read(entry,live,fw.key,boot).needsReapply)
                        if(race)live=live.copy(fineMode=0)
                    }
                    return true
                }
            }
            val port=object:TargetPort {
                override fun compatibleFirmware()=fw
                override fun read(packageName:String)=live
                override fun writeFineBit(packageName:String,originalBit:Int){
                    writes+=originalBit
                    live=live.copy(fineFlags=live.fineFlags and 256.inv() or originalBit)
                }
            }
            val auto=SafetyEngine(port,journal,{300},{boot},wait={},automaticReapply=selection)
            val result=auto.userOne(pkg,true){true}
            if(race){assertFalse(result.needsReapply);assertTrue(writes.isEmpty());assertNotEquals(TargetState.APPLIED,result.state);continue}
            assertEquals(listOf(0),writes)
            assertTrue(returned.invariantEquals(live,0))
            assertEquals(original,result.originalBit)
            assertTrue(result.settlingVerified)
            assertEquals(live.invariantDigest(),result.invariantDigest)
            SafetyEngine(port,journal,{400},{boot},wait={}).userOne(pkg,false){true}
            assertTrue(returned.invariantEquals(live,original))
            assertFalse(record.enabled)
        }
    }
}
