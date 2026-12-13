package app.bluedotoff.core

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

/** Restore-only phase faults. The fake records system writes and journal checkpoints separately. */
class RestoreFailurePhaseTest {
    private val identity = Identity("test.restore", 0, 10502, listOf("signer"), 10, 1, 20)
    private val firmware = Firmware("samsung", 37, "90000", "fp", "build", "test", "verified")
    private val initial = Snapshot(identity, "Test", listOf(identity.packageName), true, true, true, false,
        0x200, 0x300, 0, 4, 4, false)

    private class Rig(private val initial: Snapshot, private val identity: Identity, private val firmware: Firmware) {
        var current = initial
        var readCount = 0
        var failReadAt: Int? = null
        var onWrite: (Int) -> Unit = { bit ->
            current = current.copy(fineFlags = (current.fineFlags and SENSITIVITY_BIT.inv()) or bit)
        }
        val writes = mutableListOf<Int>()
        val writeReadCounts = mutableListOf<Int>()
        val observedPhases = mutableListOf<String>()
        val saved = mutableListOf<Entry>()
        val journal = object : Journal {
            override fun entries() = saved.toList()
            override fun commit(entry: Entry): Boolean {
                saved.removeAll { it.identity.packageName == entry.identity.packageName }
                saved.add(entry)
                return true
            }
        }
        val port = object : TargetPort {
            override fun compatibleFirmware() = firmware
            override fun read(packageName: String): Snapshot {
                readCount++
                if (readCount == failReadAt) throw IOException("injected read failure")
                return current
            }
            override fun writeFineBit(packageName: String, originalBit: Int) {
                writes += originalBit
                writeReadCounts += readCount
                onWrite(originalBit)
            }
        }
        val engine = SafetyEngine(port, journal, { 1000 }, { "boot" }, wait = {}, observe = { phase, _, _ -> observedPhases += phase })

        init {
            saved += Entry(identity, "Test", SENSITIVITY_BIT, true, TargetState.APPLIED, 500,
                firmware.key, "boot", true, invariantDigest = initial.copy(fineFlags=0x300).invariantDigest(), settlingVerified=true)
        }
        val entry get() = saved.single()
    }

    @Test fun initialReadFailurePersistsRestoreIntentWithoutPendingOrSetter() {
        val r = Rig(initial, identity, firmware).apply { failReadAt = 1 }
        try { r.engine.userRestore(identity.packageName); fail("expected read failure") }
        catch (_: IOException) { }
        assertTrue(r.writes.isEmpty())
        assertEquals(TargetState.APPLIED, r.entry.state)
        assertTrue(r.entry.restoreRequested)
        assertEquals(SENSITIVITY_BIT, r.entry.originalBit)
    }

    @Test fun prewriteReadFailureLeavesDurablePendingRestoreAndNoSetter() {
        val r = Rig(initial, identity, firmware).apply { failReadAt = 2 } // initial read succeeds; read after PENDING_RESTORE commit fails
        try { r.engine.userRestore(identity.packageName); fail("expected prewrite read failure") }
        catch (_: IOException) { }
        assertTrue(r.writes.isEmpty())
        assertEquals(TargetState.PENDING_RESTORE, r.entry.state)
        assertFalse(r.entry.settlingVerified) // a new restore has not been verified, even after a settled hide
        assertTrue(r.entry.restoreRequested)
        assertEquals(SENSITIVITY_BIT, r.entry.originalBit)
        val stillHidden = Reconcile.read(r.entry, r.current, firmware.key, "boot")
        assertEquals(TargetState.FAILED_SAFE, stillHidden.state)
        assertTrue(stillHidden.restoreRequested)
        assertEquals(SENSITIVITY_BIT, stillHidden.originalBit)
        assertFalse(WatchPolicy.eligible(stillHidden))
        assertEquals(TargetState.NOT_APPLIED,
            Reconcile.read(r.entry, initial.copy(fineFlags=0x300), firmware.key, "boot").state)
    }

    @Test fun setterAppliesThenLosesAcknowledgmentRollbackIsOnlyOriginalBit() {
        val r = Rig(initial, identity, firmware)
        r.onWrite = { bit ->
            r.current = r.current.copy(fineFlags=(r.current.fineFlags and SENSITIVITY_BIT.inv()) or bit)
            if (r.writes.size == 1) throw IOException("injected lost acknowledgment after mutation")
        }
        val result = r.engine.userRestore(identity.packageName)
        assertEquals(TargetState.FAILED_SAFE, result.state)
        assertEquals(listOf(SENSITIVITY_BIT), r.writes) // restore target is already the original bit
        assertEquals(SENSITIVITY_BIT, r.current.bit)
        assertEquals(SENSITIVITY_BIT, r.entry.originalBit)
        assertTrue(r.entry.restoreRequested)
    }

    @Test fun verificationReadFailureAfterSetterRetainsRestoreJournalAndDoesNotRehide() {
        val r = Rig(initial, identity, firmware).apply { failReadAt = 4 } // read #4 is the immediate settled verification
        val result = r.engine.userRestore(identity.packageName)
        assertEquals(TargetState.FAILED_SAFE, result.state)
        assertEquals(listOf(SENSITIVITY_BIT), r.writes)
        assertEquals(listOf(3), r.writeReadCounts) // original setter, before immediate verification read #4
        assertEquals(listOf("before", "preflight"), r.observedPhases)
        assertEquals(SENSITIVITY_BIT, r.current.bit)
        assertTrue(r.entry.restoreRequested)
        assertEquals(SENSITIVITY_BIT, r.entry.originalBit)
    }

    @Test fun rollbackWriteFailuresBeforeAndAfterEffectKeepTheLockUntilReadonlyReconcile() {
        fun run(afterEffect: Boolean) {
            val r = Rig(initial, identity, firmware)
            r.onWrite = { bit ->
                if (r.writes.size == 1) {
                    r.current = r.current.copy(fineFlags=(r.current.fineFlags and SENSITIVITY_BIT.inv()) or bit)
                    throw IOException("first acknowledgment lost")
                }
                if (afterEffect) r.current = r.current.copy(fineFlags=(r.current.fineFlags and SENSITIVITY_BIT.inv()) or bit)
                throw IOException("rollback setter reply lost")
            }
            val underlying = r.port
            val port = object : TargetPort {
                override fun compatibleFirmware() = firmware
                override fun read(packageName: String): Snapshot {
                    underlying.read(packageName)
                    // The restore was applied, then an external change makes rollback necessary.
                    if (r.readCount == 4) r.current = r.current.copy(fineFlags=r.current.fineFlags and SENSITIVITY_BIT.inv())
                    return r.current
                }
                override fun writeFineBit(packageName: String, originalBit: Int) = underlying.writeFineBit(packageName, originalBit)
            }
            val result = SafetyEngine(port, r.journal, { 1000 }, { "boot" }, wait = {}).userRestore(identity.packageName)
            assertEquals(TargetState.FAILED_ROLLBACK, result.state)
            assertEquals(listOf(SENSITIVITY_BIT, SENSITIVITY_BIT), r.writes)
            assertEquals(if (afterEffect) SENSITIVITY_BIT else 0, r.current.bit)
            assertTrue(r.entry.restoreRequested)
            assertEquals(SENSITIVITY_BIT, r.entry.originalBit)
            val reconciled = Reconcile.read(r.entry, r.current, firmware.key, "boot")
            assertEquals(if (afterEffect) TargetState.FAILED_SAFE else TargetState.FAILED_ROLLBACK, reconciled.state)
            // Reconcile has no setter access; its result preserves the restore request.
            assertTrue(reconciled.restoreRequested)
        }
        run(false)
        run(true)
    }

    @Test fun identityOrInvariantDriftDuringRestoreNeverIssuesAHideWrite() {
        run {
            val r = Rig(initial, identity, firmware)
            r.onWrite = { bit ->
                r.current = r.current.copy(fineFlags=(r.current.fineFlags and SENSITIVITY_BIT.inv()) or bit,
                    identity=r.current.identity.copy(versionCode=2, lastUpdateTime=30))
            }
            val result = r.engine.userRestore(identity.packageName)
            assertEquals(TargetState.FAILED_ROLLBACK, result.state)
            assertEquals(listOf(SENSITIVITY_BIT), r.writes)
            assertEquals(SENSITIVITY_BIT, r.entry.originalBit)
            assertTrue(r.entry.restoreRequested)
        }
        run {
            val r = Rig(initial, identity, firmware)
            val engine = SafetyEngine(r.port, r.journal, { 1000 }, { "boot" }, wait={
                r.current = r.current.copy(coarseGranted=false)
            })
            val result = engine.userRestore(identity.packageName)
            assertEquals(TargetState.FAILED_ROLLBACK, result.state)
            assertEquals(listOf(SENSITIVITY_BIT), r.writes)
            assertFalse(r.current.coarseGranted)
            assertEquals(SENSITIVITY_BIT, r.entry.originalBit)
            assertTrue(r.entry.restoreRequested)
        }
    }

    @Test fun failedRestoreWithMissingInvariantDigestCannotUnlockOnReadonlyReconcile() {
        val r = Rig(initial, identity, firmware)
        r.onWrite = { bit ->
            r.current = r.current.copy(
                fineFlags=(r.current.fineFlags and SENSITIVITY_BIT.inv()) or bit,
                coarseGranted=false
            )
            throw IOException("injected reply loss with invariant drift")
        }
        val failed = r.engine.userRestore(identity.packageName)
        assertEquals(TargetState.FAILED_ROLLBACK, failed.state)
        assertTrue(failed.restoreRequested)
        assertEquals(failed, r.entry)

        // Make the live app, original bit, and firmware fully match again; only the digest is missing.
        r.current = initial.copy(fineFlags=0x300)
        val incomplete = failed.copy(invariantDigest="")
        assertEquals(TargetState.FAILED_SAFE, Reconcile.read(failed, r.current, firmware.key, "boot").state)
        val reconciled = Reconcile.read(incomplete, r.current, firmware.key, "boot")

        assertEquals(TargetState.FAILED_ROLLBACK, reconciled.state)
        assertTrue(reconciled.restoreRequested)
        assertEquals(SENSITIVITY_BIT, reconciled.originalBit)
    }

    @Test fun checkedSetterReadFailureIsDistinctFromPostwriteVerificationFailure() {
        val r = Rig(initial, identity, firmware).apply { failReadAt = 3 }
        val result = r.engine.userRestore(identity.packageName)
        assertEquals(TargetState.FAILED_SAFE, result.state)
        assertEquals(listOf(SENSITIVITY_BIT), r.writes)
        assertEquals(listOf(5), r.writeReadCounts) // only the rollback setter, after its own fresh guard
        assertEquals(SENSITIVITY_BIT, r.current.bit)
        assertEquals(SENSITIVITY_BIT, r.entry.originalBit)
        assertTrue(r.entry.restoreRequested)
    }

    @Test fun failedRestoreCannotBecomeAutomaticHideAfterBootOrUpdateMarkers() {
        val r = Rig(initial, identity, firmware).apply { failReadAt = 4 }
        val failed = r.engine.userRestore(identity.packageName)
        assertFalse(failed.changedByUs)
        for (marked in listOf(failed, Reconcile.boot(failed), Reconcile.update(failed))) {
            assertTrue(marked.restoreRequested)
            assertFalse(marked.needsReapply)
            assertFalse(WatchPolicy.eligible(marked))
            try {
                AutomaticReapply(mapOf(identity.packageName to identity)).requireRegistered(identity.packageName, marked)
                fail("restore request must block every automatic hide")
            } catch (_: SafetyException) { }
        }
        val otherwiseEligible = Reconcile.update(failed).copy(settlingVerified=true, restoreRequested=false)
        assertTrue(WatchPolicy.eligible(otherwiseEligible))
        assertFalse(WatchPolicy.eligible(otherwiseEligible.copy(restoreRequested=true)))
        assertTrue(otherwiseEligible.needsReapply)
        AutomaticReapply(mapOf(identity.packageName to identity)).requireRegistered(identity.packageName, otherwiseEligible)
    }
}
