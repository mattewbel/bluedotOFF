package app.bluedotoff.core

import org.junit.Assert.*
import org.junit.Test

class ReviewedReapplyTest {
    private val identity = Identity("test.reviewed", 0, 10503, listOf("signer"), 10, 1, 20)
    private val firmware = Firmware("samsung", 37, "90000", "fp", "build", "test", "verified")
    private val current = Snapshot(identity, "Test", listOf(identity.packageName), true, true, true, false,
        0x300, 0x300, 0, 4, 4, false)

    private fun normal(snapshot: Snapshot = current, state: TargetState = TargetState.NEEDS_REAPPLY_POLICY) = Entry(
        identity, "Test", SENSITIVITY_BIT, true, state, 500, firmware.key, "boot", true,
        invariantDigest = snapshot.invariantDigest(), sharedUserId = snapshot.sharedUserId
    )

    private fun locked(snapshot: Snapshot = current.copy(fineFlags = 0x200), originalBit: Int = SENSITIVITY_BIT,
        restoreRequested: Boolean = true) = Entry(identity, "Test", originalBit, true,
        TargetState.FAILED_ROLLBACK, 500, firmware.key, "boot", true,
        invariantDigest = snapshot.invariantDigest(), sharedUserId = snapshot.sharedUserId,
        restoreRequested = restoreRequested, error = "old failure")

    private inner class Fixture(val saved: Entry, private val start: Snapshot, firmwareStart: Firmware = firmware) {
        var current = start
        var row = saved
        var fw = firmwareStart
        var reads = 0
        var commits = 0
        val writes = mutableListOf<Int>()
        var readHook: () -> Unit = {}
        var writeHook: () -> Unit = {}
        var commitHook: (Entry) -> Boolean = { true }
        var waitHook: (Long) -> Unit = {}

        val journal = object : Journal {
            override fun entries() = listOf(row)
            override fun commit(entry: Entry): Boolean {
                commits++
                if (!commitHook(entry)) return false
                row = entry
                return true
            }
        }
        val port = object : TargetPort {
            override fun compatibleFirmware() = fw
            override fun read(packageName: String): Snapshot { reads++; readHook(); return current }
            override fun writeFineBit(packageName: String, originalBit: Int) {
                writes += originalBit
                current = current.copy(fineFlags = (current.fineFlags and SENSITIVITY_BIT.inv()) or originalBit)
                writeHook()
            }
        }

        fun request(entry: Entry = saved, snapshot: Snapshot = start, requestFirmware: String = fw.key) =
            ReviewedReapply.Request(entry, snapshot, requestFirmware)
        fun engine(automatic: AutomaticReapply? = null) =
            SafetyEngine(port, journal, { 700 }, { "boot" }, wait = { waitHook(it) }, automaticReapply = automatic)
        fun run(entry: Entry = saved, snapshot: Snapshot = start, requestFirmware: String = fw.key,
            canStart: () -> Boolean = { true }) = engine().userReviewedReapply(request(entry, snapshot, requestFirmware), canStart)
    }

    @Test fun normalExplicitReapplyUsesTheRecordedOriginalAndOnlyChangesTheBit() {
        val saved = normal()
        val f = Fixture(saved, current)
        val result = f.run()

        assertEquals(listOf(0), f.writes)
        assertEquals(0x200, f.current.fineFlags)
        assertEquals(saved.identity, result.identity)
        assertEquals(saved.originalBit, result.originalBit)
        assertEquals(saved.invariantDigest, result.invariantDigest)
        assertEquals(TargetState.APPLIED, result.state)
        assertTrue(result.enabled)
        assertFalse(result.restoreRequested)
        assertTrue(result.settlingVerified)
    }

    @Test fun lockedExplicitReapplyClearsRestoreIntentButKeepsLockUntilVerifiedCompletion() {
        val visible = current
        val saved = locked(visible)
        val f = Fixture(saved, visible)
        var setterSawLockedIntent = false
        f.writeHook = {
            setterSawLockedIntent = f.row.state == TargetState.FAILED_ROLLBACK &&
                !f.row.restoreRequested && f.row.originalBit == SENSITIVITY_BIT
        }

        val result = f.run()

        assertTrue(setterSawLockedIntent)
        assertEquals(listOf(0), f.writes)
        assertEquals(saved.identity, result.identity)
        assertEquals(saved.originalBit, result.originalBit)
        assertEquals(saved.invariantDigest, result.invariantDigest)
        assertEquals(TargetState.APPLIED, result.state)
        assertTrue(result.enabled)
        assertFalse(result.restoreRequested)
        assertTrue(result.settlingVerified)
        assertEquals("", result.error)
    }

    @Test fun reviewedLockedUpdateRefreshesInstallRevisionAfterVerifiedHide() {
        val saved=locked(current)
        val updated=current.copy(identity=identity.copy(versionCode=2,lastUpdateTime=21))
        val f=Fixture(saved,updated)

        val result=f.run(snapshot=updated)

        assertEquals(listOf(0),f.writes)
        assertEquals(TargetState.APPLIED,result.state)
        assertTrue(result.settlingVerified)
        assertEquals(updated.identity,result.identity)
        assertEquals(saved.originalBit,result.originalBit)
        assertEquals(saved.invariantDigest,result.invariantDigest)
        assertFalse(result.restoreRequested)
    }

    @Test fun pendingStatesAreNotEligibleForReviewedReapply() {
        for(state in listOf(TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE,TargetState.PENDING_SHOW)) {
            val pending=normal(state=state)
            val reason=ReviewedReapply.blocked(pending,current,firmware.key)
            assertTrue("$state must be blocked",reason.orEmpty().isNotBlank())
            val f=Fixture(pending,current)
            try { f.run(); fail("$state was accepted for reviewed reapply") }
            catch (_:SafetyException) {}
            assertTrue(f.writes.isEmpty())
            assertEquals(pending,f.row)
        }
    }

    @Test fun originalZeroAnd256ArePreservedIncludingAlreadyOffVerification() {
        for (originalBit in listOf(0, SENSITIVITY_BIT)) {
            val start = if (originalBit == 0) current else current.copy(fineFlags = 0x200)
            val saved = locked(start, originalBit)
            val f = Fixture(saved, start)
            val result = f.run()
            assertEquals(originalBit, result.originalBit)
            assertEquals(TargetState.APPLIED, result.state)
            assertEquals(if (start.bit == SENSITIVITY_BIT) listOf(0) else emptyList<Int>(), f.writes)
        }

        val alreadyOff = current.copy(fineFlags = 0x200)
        val saved = normal(alreadyOff)
        val f = Fixture(saved, alreadyOff)
        val result = f.run()
        assertTrue(f.writes.isEmpty())
        assertTrue(result.settlingVerified)
        assertEquals(TargetState.APPLIED, result.state)
        assertEquals(SENSITIVITY_BIT, result.originalBit)
    }

    @Test fun aStaleDisplayedSnapshotOrEntryIsRejectedBeforeAnyWrite() {
        val hidden = current.copy(fineFlags = 0x200)
        val saved = locked(hidden)
        val changedDisplay = hidden.copy(coarseGranted = false)
        val changedJournal = saved.copy(lastVerifiedTime = saved.lastVerifiedTime + 1)

        listOf(
            Fixture(saved, hidden).apply { runCatching { run(snapshot = changedDisplay) }.onSuccess { fail("stale snapshot accepted") } },
            Fixture(saved, hidden).apply { runCatching { run(entry = changedJournal) }.onSuccess { fail("stale entry accepted") } }
        ).forEach { f ->
            assertTrue(f.writes.isEmpty())
            assertEquals(saved, f.row)
        }
    }

    @Test fun lockedReapplyRequiresSameInstallAuthoritativeOwnerFirmwareAndInvariantState() {
        val hidden = current.copy(fineFlags = 0x200)

        fun refused(saved: Entry = locked(hidden), snapshot: Snapshot = hidden, actualFirmware: Firmware = firmware,
            requestFirmware: String = actualFirmware.key) {
            val f = Fixture(saved, snapshot, actualFirmware)
            try { f.run(requestFirmware = requestFirmware); fail("unsafe locked reapply accepted") }
            catch (_: SafetyException) {}
            assertTrue(f.writes.isEmpty())
        }

        refused(snapshot = hidden.copy(identity = identity.copy(firstInstallTime = 99)))
        refused(snapshot = hidden.copy(peersAuthoritative = false))
        refused(snapshot = hidden.copy(sharedUserId = "shared.test", singletonVerified = false),
            saved = locked(hidden.copy(sharedUserId = "shared.test", singletonVerified = false)))
        refused(saved = locked(hidden).copy(firmware = "different-firmware"))
        refused(snapshot = hidden.copy(coarseGranted = false))
        refused(actualFirmware = firmware.copy(buildId = "changed"))
        refused(requestFirmware = "stale-request-firmware")
    }

    @Test fun alreadyOffLockStillRunsSettlingReadsWithoutSetterAndKeepsOriginalRecord() {
        val hidden = current.copy(fineFlags = 0x200)
        val saved = locked(hidden)
        val f = Fixture(saved, hidden)
        val result = f.run()

        assertTrue(f.writes.isEmpty())
        assertEquals(5, f.reads) // current + final preflight, then immediate, 500 ms and 1500 ms verification
        assertEquals(saved.identity, result.identity)
        assertEquals(saved.originalBit, result.originalBit)
        assertEquals(saved.invariantDigest, result.invariantDigest)
        assertEquals(TargetState.APPLIED, result.state)
        assertTrue(result.settlingVerified)
    }

    @Test fun alreadyOffReviewedLockRestoresExactIntentWhenStartCancelsAfterDurablePending() {
        val hidden=current.copy(fineFlags=0x200)
        val saved=locked(hidden)
        val f=Fixture(saved,hidden)
        var checks=0

        try { f.run(canStart={++checks<3});fail("cancelled already-off start was accepted") }
        catch (_:SafetyException) {}

        assertEquals(3,checks)
        assertEquals(saved,f.row)
        assertTrue(f.writes.isEmpty())
        assertTrue(f.row.restoreRequested)
    }

    @Test fun alreadyOffReviewedLockSettlingFailureKeepsNewHideIntentAndRollbackProtection() {
        val hidden=current.copy(fineFlags=0x200)
        val saved=locked(hidden)
        val f=Fixture(saved,hidden)
        f.waitHook={delay->if(delay==500L)f.current=f.current.copy(coarseFlags=0x200)}

        val result=f.run()

        assertTrue(f.writes.isEmpty())
        assertEquals(TargetState.FAILED_ROLLBACK,result.state)
        assertEquals(TargetState.FAILED_ROLLBACK,f.row.state)
        assertFalse("the explicit reapply records the new hide intent",f.row.restoreRequested)
        assertEquals(saved.identity,f.row.identity)
        assertEquals(saved.originalBit,f.row.originalBit)
        assertEquals(saved.invariantDigest,f.row.invariantDigest)
        assertFalse(f.row.settlingVerified)
        assertFalse(f.row.needsReapply)
    }

    @Test fun pendingCommitFailurePreventsSetterAndKeepsTheOriginalLock() {
        val hidden = current.copy(fineFlags = 0x200)
        val saved = locked(hidden)
        val f = Fixture(saved, hidden)
        f.commitHook = { f.commits != 1 }

        try { f.run(); fail("pending journal failure accepted") } catch (_: SafetyException) {}
        assertTrue(f.writes.isEmpty())
        assertEquals(saved, f.row)
    }

    @Test fun finalCommitFailureAfterSetterLeavesDurableLockAndNeverMarksApplied() {
        val visible = current
        val saved = locked(visible)
        val f = Fixture(saved, visible)
        f.commitHook = { it.state != TargetState.APPLIED }

        try { f.run(); fail("final journal failure accepted") } catch (_: SafetyException) {}
        assertEquals(listOf(0), f.writes)
        assertEquals(0x200, f.current.fineFlags)
        assertEquals(TargetState.FAILED_ROLLBACK, f.row.state)
        assertFalse(f.row.restoreRequested)
        assertEquals(saved.originalBit, f.row.originalBit)
        assertEquals(saved.invariantDigest, f.row.invariantDigest)
        assertFalse(f.row.settlingVerified)
        assertFalse(f.row.needsReapply)
    }

    @Test fun cancellationBeforeSetterPreservesOriginalLockIntent() {
        val visible = current
        val saved = locked(visible)
        val f = Fixture(saved, visible)
        var checks = 0

        try { f.run(canStart = { ++checks < 2 }); fail("cancelled start was accepted") }
        catch (_:SafetyException) {}
        assertEquals(2, checks)
        assertTrue(f.writes.isEmpty())
        assertEquals(saved,f.row)
        assertTrue(f.row.restoreRequested)
    }

    @Test fun immediatePreflightReadExceptionRestoresTheExactOriginalReviewedRecord() {
        val saved=locked(current)
        val f=Fixture(saved,current)
        f.readHook={if(f.reads==2)throw CurrentStateUnavailableException("temporary immediate read failure")}

        try { f.run();fail("immediate preflight read exception should escape") }
        catch (_:CurrentStateUnavailableException) {}

        assertEquals(saved,f.row)
        assertTrue(f.writes.isEmpty())
    }

    @Test fun immediateOwnerChangeRestoresOriginalLockedEvidenceAsNeedsReview() {
        val saved=locked(current)
        val f=Fixture(saved,current)
        f.readHook={
            if(f.reads==2)f.current=f.current.copy(peers=listOf(identity.packageName,"test.new.peer"))
        }

        try { f.run(); fail("changed owner must reject the confirmed request") }
        catch (_:OwnershipChangedException) {}
        assertEquals(TargetState.NEEDS_REVIEW,f.row.state)
        assertTrue(f.row.error.isNotBlank())
        assertTrue(f.row.restoreRequested)
        assertEquals(saved.identity,f.row.identity)
        assertEquals(saved.originalBit,f.row.originalBit)
        assertEquals(saved.invariantDigest,f.row.invariantDigest)
        assertTrue(f.writes.isEmpty())
    }

    @Test fun processCrashDuringSettlingLeavesPendingLockAndOrdinaryOrAutomaticHideCannotBypassIt() {
        val visible = current
        val saved = locked(visible)
        val f = Fixture(saved, visible)
        f.waitHook = { throw AssertionError("simulated process loss during settling") }

        var escaped = false
        try { f.run() } catch (error: AssertionError) {
            if (error.message != "simulated process loss during settling") throw error
            escaped = true
        }
        assertTrue("simulated Error must escape the ordinary Exception handler", escaped)
        assertEquals(listOf(0), f.writes)
        assertEquals(TargetState.FAILED_ROLLBACK, f.row.state)
        assertFalse(f.row.restoreRequested)
        assertEquals(saved.originalBit, f.row.originalBit)
        assertEquals(saved.invariantDigest, f.row.invariantDigest)
        assertFalse(f.row.needsReapply)

        try { f.engine().userHide(identity.packageName); fail("ordinary hide bypassed the lock") }
        catch (_: SafetyException) {}
        try {
            f.engine(AutomaticReapply(mapOf(identity.packageName to identity))).userOne(identity.packageName, true) { true }
            fail("automatic hide bypassed the lock")
        } catch (_: SafetyException) {}
        assertEquals(listOf(0), f.writes)
        assertEquals(TargetState.FAILED_ROLLBACK, f.row.state)
    }

    @Test fun automaticEngineCannotCallTheReviewedExplicitRoute() {
        val hidden = current.copy(fineFlags = 0x200)
        val saved = locked(hidden)
        val f = Fixture(saved, hidden)

        try {
            f.engine(AutomaticReapply(mapOf(identity.packageName to identity))).userReviewedReapply(f.request())
            fail("automatic engine accepted an explicit reviewed token")
        } catch (_: SafetyException) {}
        assertTrue(f.writes.isEmpty())
        assertEquals(saved, f.row)
    }

    @Test fun ordinaryHideStillRefusesAnUnreviewedRollbackLock() {
        val hidden = current.copy(fineFlags = 0x200)
        val saved = locked(hidden)
        val f = Fixture(saved, hidden)

        try { f.engine().userHide(identity.packageName); fail("ordinary hide bypassed the lock") }
        catch (_: SafetyException) {}
        assertTrue(f.writes.isEmpty())
        assertEquals(saved, f.row)
    }

    @Test fun changedGroupMemberAtSecondPreflightStopsBeforeSetterAndRestoresOriginalJournal() {
        val names=listOf("test.review.group.a","test.review.group.b").sorted()
        val ids=names.mapIndexed{i,p->Identity(p,0,10600,listOf("group-signer"),20L+i,1,40L+i)}
        val snapshots=ids.associate{id->id.packageName to Snapshot(id,id.packageName,names,true,true,true,false,
            0x300,0x300,0,4,4,false,sharedUserId="review.group",peersAuthoritative=true,
            singletonVerified=true)}.toMutableMap()
        val original=ids.map{id->
            val s=snapshots.getValue(id.packageName)
            Entry(id,id.packageName,SENSITIVITY_BIT,true,TargetState.NEEDS_REAPPLY_UPDATE,500,firmware.key,"boot",true,
                invariantDigest=s.invariantDigest(),settlingVerified=true,sharedUserId=s.sharedUserId,groupIdentities=ids)
        }
        var rows=original
        val journal=object:Journal {
            override fun entries()=rows.toList()
            override fun commit(entry:Entry):Boolean { rows=rows.filterNot{it.identity.packageName==entry.identity.packageName}+entry;return true }
            override fun commitGroup(entries:List<Entry>):Boolean {
                val keys=entries.map{it.identity.packageName}.toSet()
                rows=rows.filterNot{it.identity.packageName in keys}+entries
                return true
            }
        }
        var reads=0
        val writes=mutableListOf<Pair<String,Int>>()
        val port=object:TargetPort {
            override fun compatibleFirmware()=firmware
            override fun read(packageName:String):Snapshot {
                reads++
                if(reads==4) {
                    val changed=snapshots.getValue(packageName)
                    snapshots[packageName]=changed.copy(coarseFlags=changed.coarseFlags xor 0x200)
                }
                return checkNotNull(snapshots[packageName])
            }
            override fun writeFineBit(packageName:String,originalBit:Int) { writes+=packageName to originalBit }
        }
        val requests=original.map{e->ReviewedReapply.Request(e,snapshots.getValue(e.identity.packageName),firmware.key)}

        try {
            ReviewedReapply.execute(requests,port,journal,{700},{"boot"},{true},{_,_,_->})
            fail("group whose member changed before execution was accepted")
        } catch (_:SafetyException) {}

        assertTrue(writes.isEmpty())
        assertEquals(original,rows)
    }

    @Test fun alreadyOffReviewedGroupSettlingFailureDoesNotRestoreOldAppliedRecords() {
        val names=listOf("test.review.off.a","test.review.off.b").sorted()
        val ids=names.mapIndexed{i,p->Identity(p,0,10700,listOf("group-signer"),30L+i,1,50L+i)}
        val snapshots=ids.associate{id->id.packageName to Snapshot(id,id.packageName,names,true,true,true,false,
            0x200,0x300,0,4,4,false,sharedUserId="review.off",peersAuthoritative=true,
            singletonVerified=true)}.toMutableMap()
        val original=ids.map{id->
            val s=snapshots.getValue(id.packageName)
            Entry(id,id.packageName,SENSITIVITY_BIT,true,TargetState.NEEDS_REAPPLY_UPDATE,500,firmware.key,"boot",true,
                invariantDigest=s.invariantDigest(),settlingVerified=true,sharedUserId=s.sharedUserId,groupIdentities=ids)
        }
        var rows=original
        val journal=object:Journal {
            override fun entries()=rows.toList()
            override fun commit(entry:Entry):Boolean { rows=rows.filterNot{it.identity.packageName==entry.identity.packageName}+entry;return true }
            override fun commitGroup(entries:List<Entry>):Boolean {
                val keys=entries.map{it.identity.packageName}.toSet()
                rows=rows.filterNot{it.identity.packageName in keys}+entries
                return true
            }
        }
        val writes=mutableListOf<Pair<String,Int>>()
        val port=object:TargetPort {
            override fun compatibleFirmware()=firmware
            override fun read(packageName:String)=checkNotNull(snapshots[packageName])
            override fun writeFineBit(packageName:String,originalBit:Int) { writes+=packageName to originalBit }
        }
        val requests=original.map{e->ReviewedReapply.Request(e,snapshots.getValue(e.identity.packageName),firmware.key)}
        var startChecks=0

        val result=ReviewedReapply.execute(requests,port,journal,{700},{"boot"},{
            startChecks++
            if(startChecks==2) {
                val name=names.first()
                snapshots[name]=snapshots.getValue(name).copy(coarseFlags=0x200)
            }
            true
        },{_,_,_->})

        assertEquals(2,startChecks)
        assertTrue("the registered group was already off, so no setter is needed",writes.isEmpty())
        assertEquals(2,result.size)
        assertTrue(result.all{it.state==TargetState.FAILED_SAFE})
        assertTrue(rows.all{it.state==TargetState.FAILED_SAFE})
        assertNotEquals("settling failure after completed preflight is not reset to the old APPLIED record",original,rows)
        assertTrue(rows.all{it.originalBit==SENSITIVITY_BIT&&it.invariantDigest==original.first().invariantDigest})
    }

    @Test fun reviewedReapplyCancellationAtFinalPrewriteCheckRestoresExactOriginalRecords() {
        val hidden=current.copy(fineFlags=0x200)
        val cases=listOf(normal(hidden).copy(restoreRequested=true),locked(hidden))

        for(saved in cases) {
            val f=Fixture(saved,hidden)
            var checks=0

            try {
                f.run(canStart={++checks!=4})
                fail("cancellation at the final prewrite check must be rejected")
            } catch (_:SafetyException) {}

            assertEquals(4,checks)
            assertTrue(f.writes.isEmpty())
            assertEquals("preflight cancellation must restore the exact row",saved,f.row)
        }
    }
}
