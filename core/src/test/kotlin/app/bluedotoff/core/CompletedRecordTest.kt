package app.bluedotoff.core

import org.junit.Assert.*
import org.junit.Test

class CompletedRecordTest {
    @Test fun newRegistrationUsesCurrentBitInBothDirectionsAfterPatch() {
        for (off in listOf(false,true)) {
            val r=HidePipelineTest.Rig(1,off=off)
            val pkg=r.names.single()
            r.engine().userHide(pkg)
            val restored=r.engine().userRestore(pkg)
            val before=if(off)256 else 0
            val fresh=r.snapshots.getValue(pkg).copy(fineFlags=0x80201 or before)
            r.snapshots[pkg]=fresh
            val fw=r.firmware.copy(fingerprint="patch")
            val read=Reconcile.read(restored,fresh,fw.key,"next")
            assertEquals(restored,read)
            r.records[pkg]=read
            val port=object:TargetPort by r.port {override fun compatibleFirmware()=fw}
            val next=SafetyEngine(port,r.journal,{r.clock},{"next"},{r.clock+=it})
            assertEquals(before,next.userHide(pkg).originalBit)
            next.userRestore(pkg)
            assertEquals(before,r.snapshots.getValue(pkg).bit)
        }
    }
    @Test fun restoredHistorySurvivesMissingAndUnsafeReadsWhileNewInstallIsRetired(){
        val r=HidePipelineTest.Rig(1)
        val pkg=r.names.single()
        r.engine().userHide(pkg)
        val history=r.engine().userRestore(pkg)
        val s=r.snapshots.getValue(pkg)
        for(found in listOf(null,s.copy(fineGranted=false),s.copy(peers=listOf(pkg,"test.peer"))))
            assertEquals(history,Reconcile.read(history,found,r.firmware.key,"boot"))
        assertEquals(TargetState.INACTIVE_INSTALL,Reconcile.read(history,s.copy(identity=s.identity.copy(firstInstallTime=99)),r.firmware.key,"boot").state)
    }
    @Test fun oldReclassifiedHistoryNeedsEvidenceAndCannotWaiveAnActiveOrLockedRecord(){
        val r=HidePipelineTest.Rig(1)
        val pkg=r.names.single()
        r.engine().userHide(pkg)
        val done=r.engine().userRestore(pkg)
        val old=done.copy(state=TargetState.NEEDS_RECHECK_FIRMWARE)
        assertTrue(old.completedRegistration)
        assertFalse(old.copy(settlingVerified=false).completedRegistration)
        assertFalse(old.copy(changedByUs=true).completedRegistration)
        assertFalse(old.copy(managementExcluded=true).completedRegistration)
        for(state in listOf(TargetState.FAILED_ROLLBACK,TargetState.NEEDS_REVIEW,TargetState.PENDING_RESTORE,TargetState.SHARED_UID_CHANGED))
            assertFalse(old.copy(state=state).completedRegistration)
        for(restore in listOf(true,false)){
            val active=old.copy(enabled=true,restoreRequested=restore)
            assertFalse(active.completedRegistration)
            assertEquals(active,Reconcile.read(active,r.snapshots[pkg],"new","boot"))
        }
        r.records[pkg]=old
        r.snapshots[pkg]=r.snapshots.getValue(pkg).copy(fineFlags=0x80201)
        assertEquals(0,r.engine().userHide(pkg).originalBit)
        r.engine().userRestore(pkg)
        assertEquals(0,r.snapshots.getValue(pkg).bit)
    }
}
