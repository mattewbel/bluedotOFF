package app.bluedotoff.core

import org.junit.Assert.*
import org.junit.Test

class LockedRestoreTest {
    private val identity = Identity("test.locked", 0, 10503, listOf("signer"), 10, 1, 20)
    private val firmware = Firmware("samsung", 37, "90000", "fp", "build", "test", "verified")
    private val original = Snapshot(identity, "Test", listOf(identity.packageName), true, true, true, false,
        0x300, 0x300, 0, 4, 4, false)
    private fun locked(snapshot: Snapshot = original) = Entry(identity, "Test", SENSITIVITY_BIT, true,
        TargetState.FAILED_ROLLBACK, 500, firmware.key, "boot", true,
        invariantDigest=snapshot.invariantDigest(), sharedUserId=snapshot.sharedUserId, restoreRequested=true,error="old failure")

    @Test fun unverifiedSoleOwnerDoesNotClearRollbackLock() {
        val before = locked()
        val uncertain = original.copy(peersAuthoritative=false)
        assertEquals(before, Reconcile.read(before, uncertain, firmware.key, "boot"))
    }

    @Test fun unverifiedSharedSingletonDoesNotClearRollbackLock() {
        val uncertain = original.copy(sharedUserId="shared.test", singletonVerified=false)
        val before = locked(uncertain)
        assertEquals(before, Reconcile.read(before, uncertain, firmware.key, "boot"))
    }

    private inner class Fixture(val saved:Entry=locked(),start:Snapshot=original.copy(fineFlags=0x200)) {
        var current=start
        var row=saved
        var fw=firmware
        var reads=0
        var commits=0
        val writes=mutableListOf<Int>()
        var readHook:()->Unit={}
        var writeHook:()->Unit={}
        var commitHook:(Entry)->Boolean={true}
        var waitHook:(Long)->Unit={}
        val journal=object:Journal {
            override fun entries()=listOf(row)
            override fun commit(entry:Entry):Boolean { commits++;if(!commitHook(entry))return false;row=entry;return true }
        }
        val port=object:TargetPort {
            override fun compatibleFirmware()=fw
            override fun read(packageName:String):Snapshot { reads++;readHook();return current }
            override fun writeFineBit(packageName:String,originalBit:Int) {
                assertEquals(TargetState.FAILED_ROLLBACK,row.state)
                assertEquals(700,row.lastVerifiedTime)
                assertTrue(row.restoreRequested)
                writes+=originalBit
                current=current.copy(fineFlags=(current.fineFlags and SENSITIVITY_BIT.inv()) or originalBit)
                writeHook()
            }
        }
        val request=LockedRestore.Request(saved,start)
        fun engine(auto:AutomaticReapply?=null)=SafetyEngine(port,journal,{700},{"boot"},wait={waitHook(it)},automaticReapply=auto)
        fun restore(canStart:()->Boolean={true})=engine().retryLockedRestore(request,canStart)
        fun refused() { try { restore();fail("must refuse") }catch(_:SafetyException){};assertTrue(writes.isEmpty());assertEquals(TargetState.FAILED_ROLLBACK,row.state) }
    }

    @Test fun explicitRetryRestoresOriginalAndRetainsInstallationAndComparisonEvidence() {
        val f=Fixture();val result=f.restore()
        assertEquals(listOf(256),f.writes)
        assertEquals(0x300,f.current.fineFlags)
        assertEquals(f.saved.identity,result.identity)
        assertEquals(f.saved.invariantDigest,result.invariantDigest)
        assertEquals(f.saved.originalBit,result.originalBit)
        assertEquals(TargetState.NOT_APPLIED,result.state)
        assertEquals("",result.error)
        assertFalse(result.enabled);assertTrue(result.restoreRequested)
        assertFalse(WatchPolicy.eligible(result));assertFalse(Reconcile.boot(result).needsReapply)
        assertFalse(Reconcile.update(result).needsReapply)
    }

    @Test fun originalOffIsRestoredAsOffWithoutLearningANewOriginal() {
        val f=Fixture(locked().copy(originalBit=0),original)
        val result=f.restore()
        assertEquals(listOf(0),f.writes);assertEquals(0,result.originalBit);assertFalse(result.enabled)
    }

    @Test fun alreadyOriginalCompletesVerificationWithoutASetter() {
        val f=Fixture(start=original);val result=f.restore()
        assertTrue(f.writes.isEmpty());assertTrue(result.settlingVerified);assertFalse(result.enabled)
    }

    @Test fun unknownOwnershipChangedPermissionsFirmwareAndMissingEvidenceRefuseBeforeWrite() {
        Fixture().apply{current=current.copy(peersAuthoritative=false)}.refused()
        Fixture().apply{current=current.copy(coarseGranted=false)}.refused()
        Fixture().apply{fw=firmware.copy(fingerprint="different")}.refused()
        Fixture(locked().copy(invariantDigest="")).refused()
        Fixture().apply{current=current.copy(identity=identity.copy(firstInstallTime=99))}.refused()
        Fixture().apply{current=current.copy(peers=listOf(identity.packageName,"test.peer"))}.refused()
    }

    @Test fun changedConsentSnapshotOrJournalCannotBeAppliedToAnotherState() {
        Fixture().apply{current=original}.refused()
        Fixture().apply{row=row.copy(originalBit=0)}.refused()
        Fixture().apply{row=row.copy(lastVerifiedTime=501)}.refused()
    }

    @Test fun automaticAndOrdinaryHideOrRestoreNeverUseTheRetryPath() {
        val f=Fixture()
        try{f.engine(AutomaticReapply(mapOf(identity.packageName to identity))).retryLockedRestore(f.request);fail()}catch(_:SafetyException){}
        try{f.engine().userHide(identity.packageName);fail()}catch(_:SafetyException){}
        try{f.engine().userRestore(identity.packageName);fail()}catch(_:SafetyException){}
        assertTrue(f.writes.isEmpty());assertEquals(TargetState.FAILED_ROLLBACK,f.row.state)
    }

    @Test fun pendingCommitFailurePreventsSetterAndKeepsOriginalLock() {
        val f=Fixture();f.commitHook={f.commits!=1}
        try{f.restore();fail()}catch(_:SafetyException){}
        assertTrue(f.writes.isEmpty());assertEquals(f.saved,f.row)
    }

    @Test fun cancellationAfterDurablePendingKeepsLockAndRestoreIntentWithoutWriting() {
        val f=Fixture();val result=f.restore{f.commits==0}
        assertTrue(f.writes.isEmpty());assertEquals(TargetState.FAILED_ROLLBACK,result.state)
        assertTrue(result.restoreRequested);assertEquals(256,result.originalBit);assertFalse(result.needsReapply)
        assertEquals(f.saved.error,result.error)
    }

    @Test fun stateChangeDuringJournalCommitKeepsTheLockAndNeverWrites() {
        val f=Fixture();f.commitHook={if(f.commits==1)f.current=f.current.copy(coarseGranted=false);true}
        val result=f.restore()
        assertTrue(f.writes.isEmpty());assertEquals(TargetState.FAILED_ROLLBACK,result.state)
        assertTrue(result.restoreRequested);assertEquals(f.saved.invariantDigest,result.invariantDigest)
        assertEquals(f.saved.error,result.error)
    }

    @Test fun connectionLossAfterSetterKeepsLockAndRecordsActualPhaseWithoutRetryingADeadConnection() {
        val f=Fixture();f.writeHook={f.readHook={throw java.io.IOException("private detail must not be saved")}}
        val result=f.restore()
        assertEquals(listOf(256),f.writes);assertEquals(TargetState.FAILED_ROLLBACK,result.state)
        val evidence=result.lastFailure!!
        assertEquals(FailureEvidence.Operation.RESTORE,evidence.operation)
        assertEquals(FailureEvidence.Phase.VERIFY_IMMEDIATE,evidence.phase)
        assertEquals(FailureEvidence.Setter.RETURNED,evidence.setter)
        assertEquals(FailureEvidence.Category.TRANSPORT,evidence.category)
        assertEquals(FailureEvidence.RollbackPhase.READ,evidence.rollbackPhase)
        assertEquals(FailureEvidence.RollbackResult.READ_OR_WRITE_FAILED,evidence.rollbackResult)
        assertEquals(700,evidence.recordedAt)
        assertFalse(result.toString().contains("private detail"));assertFalse(result.needsReapply)
    }

    @Test fun preSetterRejectionIsDistinguishedFromACompletedCheckedSetterCall() {
        val f=Fixture();f.readHook={if(f.reads>=3)throw java.io.IOException("connection lost")}
        val result=f.restore()
        assertTrue(f.writes.isEmpty())
        assertEquals(FailureEvidence.Setter.INVOKED_RESULT_UNKNOWN,result.lastFailure!!.setter)
        assertEquals(FailureEvidence.Phase.CHECKED_SETTER,result.lastFailure!!.phase)
        assertEquals(TargetState.FAILED_ROLLBACK,result.state)
    }

    @Test fun finalJournalFailureLeavesPendingWithoutAnotherSetterAndNeverRehides() {
        val f=Fixture();f.commitHook={it.state!=TargetState.NOT_APPLIED}
        try{f.restore();fail()}catch(_:SafetyException){}
        assertEquals(listOf(256),f.writes);assertEquals(TargetState.FAILED_ROLLBACK,f.row.state)
        assertFalse(f.row.needsReapply);assertFalse(Reconcile.boot(f.row).needsReapply)
        val resumed=Reconcile.read(f.row,f.current,firmware.key,"next-boot")
        assertEquals(TargetState.FAILED_SAFE,resumed.state);assertTrue(resumed.restoreRequested);assertEquals(256,resumed.originalBit)
        assertFalse(resumed.needsReapply)
        assertEquals(f.row,Reconcile.read(f.row,f.current.copy(peersAuthoritative=false),firmware.key,"next-boot"))
    }

    @Test fun interruptedReadAfterPendingRemainsDurableAndCanBeRecheckedWithoutAnAutomaticWrite() {
        val f=Fixture();f.readHook={if(f.reads==2)throw java.io.IOException("transport")}
        try{f.restore();fail()}catch(_:java.io.IOException){}
        assertTrue(f.writes.isEmpty());assertEquals(TargetState.FAILED_ROLLBACK,f.row.state)
        assertFalse(Reconcile.update(f.row).needsReapply);assertFalse(WatchPolicy.eligible(f.row))
        assertEquals(f.row,Reconcile.read(f.row,f.current,firmware.key,"next-boot"))
        f.readHook={}
        try{f.engine().userHide(identity.packageName);fail("must retain lock after process loss")}catch(_:SafetyException){}
        try{f.engine().userRestore(identity.packageName);fail("ordinary restore must not bypass lock")}catch(_:SafetyException){}
        assertTrue(f.writes.isEmpty());assertEquals(TargetState.FAILED_ROLLBACK,f.row.state)
        val retry=f.engine().retryLockedRestore(LockedRestore.Request(f.row,f.current))
        assertFalse(retry.enabled);assertEquals(listOf(256),f.writes)
    }

    @Test fun settlingFailureWithoutAnySetterIsNotReportedAsAWriteOrAnUnlockedRetry() {
        val f=Fixture(start=original);f.waitHook={throw InterruptedException()}
        val result=f.restore()
        assertTrue(f.writes.isEmpty());assertEquals(TargetState.FAILED_ROLLBACK,result.state)
        assertEquals(FailureEvidence.Setter.NOT_INVOKED,result.lastFailure!!.setter)
        assertEquals(FailureEvidence.Phase.WAIT,result.lastFailure!!.phase)
        assertEquals(FailureEvidence.RollbackResult.NOT_NEEDED,result.lastFailure!!.rollbackResult)
    }

    @Test fun cancellationAfterSetterDoesNotAbandonSettlingVerification() {
        val f=Fixture();var visible=true;var waits=0
        f.writeHook={visible=false};f.waitHook={waits++}
        val result=f.restore{visible}
        assertEquals(2,waits);assertFalse(result.enabled);assertTrue(result.settlingVerified)
    }
}
