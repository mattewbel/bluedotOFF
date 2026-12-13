package app.bluedotoff.core

import org.junit.Assert.*
import org.junit.Test

/** Exercises reviewed single-app selections through the bounded SafetyEngine window. */
class ReviewedReapplyWindowTest {
    private class Rig(val count: Int, private val readCost: Long = 0, private val commitCost: Long = 0) {
        var clock = 0L
        val snapshots = linkedMapOf<String, Snapshot>()
        val records = linkedMapOf<String, Entry>()
        val writes = mutableListOf<Pair<String, Int>>()
        val phases = mutableListOf<Pair<String, String>>()
        val names get() = snapshots.keys.toList()
        val firmware = Firmware("samsung", 37, "90000", "window-fp", "window-build", "test", "verified")

        init {
            repeat(count) { n ->
                val pkg = "test.review.window$n"
                val id = Identity(pkg, 0, 12000 + n, listOf("window-signer"), 100L + n, 1, 200L + n)
                val off = n % 4 == 0
                val snapshot = Snapshot(id, pkg, listOf(pkg), true, true, true, false,
                    if (off) 0x200 else 0x300, 0x300, 0, 4, 4, false)
                snapshots[pkg] = snapshot
                val original = if (n % 3 == 0) 0 else SENSITIVITY_BIT
                val locked = n % 2 == 1
                records[pkg] = Entry(id, pkg, original, true,
                    if (locked) TargetState.FAILED_ROLLBACK else TargetState.NEEDS_REAPPLY_POLICY,
                    500, firmware.key, "boot", true,
                    invariantDigest = snapshot.invariantDigest(),
                    sharedUserId = snapshot.sharedUserId,
                    restoreRequested = locked && n % 5 == 1,
                    error = if (locked) "old failure" else "")
            }
        }

        val journal = object : Journal {
            override fun entries() = records.values.toList()
            override fun commit(entry: Entry): Boolean {
                clock += commitCost
                records[entry.identity.packageName] = entry
                return true
            }
        }
        val port = object : TargetPort {
            override fun compatibleFirmware() = firmware
            override fun read(packageName: String): Snapshot {
                clock += readCost
                return snapshots.getValue(packageName)
            }
            override fun writeFineBit(packageName: String, originalBit: Int) {
                writes += packageName to originalBit
                val before = snapshots.getValue(packageName)
                snapshots[packageName] = before.copy(fineFlags = before.fineFlags and SENSITIVITY_BIT.inv())
            }
        }
        fun request(pkg: String): ReviewedReapply.Request {
            val entry = records.getValue(pkg)
            return ReviewedReapply.Request(entry, snapshots.getValue(pkg), firmware.key)
        }
        fun engine() = SafetyEngine(port, journal, { 700 }, { "boot" }, wait = { clock += it }, observe = { phase, snapshot, _ ->
            phases += snapshot.identity.packageName to phase
        })
    }

    @Test fun twoHundredReviewedTargetsKeepExactPerTargetEvidenceAndOnlyWriteVisibleBits() {
        val rig = Rig(200)
        var cursor = 0
        val outcomes = mutableListOf<BatchResult>()
        while (cursor < rig.names.size) {
            val requests = rig.names.drop(cursor).take(BatchWindow.MAX_TARGETS).map(rig::request)
            val outcome = rig.engine().userReviewedReapplyWindow(requests, elapsed = { rig.clock }) { outcomes += it }
            assertFalse(outcome.stopped)
            assertEquals(requests.size, outcome.started)
            assertTrue(outcome.results.all { it.success })
            cursor += outcome.started
        }

        assertEquals(200, outcomes.size)
        assertEquals(200, rig.records.size)
        rig.names.forEachIndexed { index, pkg ->
            val entry = rig.records.getValue(pkg)
            assertTrue("$pkg must finish applied", entry.state == TargetState.APPLIED)
            assertTrue("$pkg keeps its original bit", entry.originalBit == 0 || entry.originalBit == SENSITIVITY_BIT)
            assertTrue(entry.settlingVerified)
            assertEquals("$pkg keeps its install identity", "test.review.window$index", entry.identity.packageName)
            assertEquals("$pkg keeps the exact user-approved original", if (index % 3 == 0) 0 else SENSITIVITY_BIT, entry.originalBit)
            assertFalse("manual hide intent clears restore request", entry.restoreRequested)
            assertEquals("only ON targets receive the OFF setter", if (index % 4 == 0) 0 else 1,
                rig.writes.count { it.first == pkg })
            assertEquals(listOf("before", "preflight", "immediate", "settled_500ms", "settled_1500ms"),
                rig.phases.filter { it.first == pkg }.map { it.second })
        }
        assertTrue(rig.writes.all { it.second == 0 })
    }

    @Test fun boundedWindowOverlapsSettlingWithinThirtySecondsWhereSerialWorkExceedsFiveMinutes() {
        val windowed = Rig(200, readCost = 1, commitCost = 1)
        var cursor = 0
        while (cursor < windowed.names.size) {
            val requests = windowed.names.drop(cursor).take(BatchWindow.MAX_TARGETS).map(windowed::request)
            val result = windowed.engine().userReviewedReapplyWindow(requests, elapsed = { windowed.clock })
            assertEquals(requests.size, result.started)
            assertTrue(result.results.all { it.success })
            cursor += result.started
        }

        val serial = Rig(200, readCost = 1, commitCost = 1)
        serial.names.forEach { pkg -> serial.engine().userReviewedReapply(serial.request(pkg)) }

        assertTrue("windowed fake clock should stay under 30 seconds: ${windowed.clock}ms", windowed.clock <= 30_000)
        assertTrue("serial settling is at least five minutes: ${serial.clock}ms", serial.clock >= 300_000)
        assertTrue("windowing should materially overlap waits: ${windowed.clock} vs ${serial.clock}", windowed.clock * 4 < serial.clock)
        assertEquals(serial.snapshots, windowed.snapshots)
        assertTrue(windowed.records.values.all { it.settlingVerified })
    }

    @Test fun staleRequestStopsLaterAdmissionsAndDrainsAlreadyStartedTargets() {
        val rig = Rig(20)
        val requests = rig.names.map(rig::request)
        var changed = false
        val originalRead = rig.port
        val port = object : TargetPort {
            override fun compatibleFirmware() = originalRead.compatibleFirmware()
            override fun read(packageName: String): Snapshot {
                if (!changed && packageName == rig.names[0]) {
                    changed = true
                    val old = rig.snapshots.getValue(rig.names[1])
                    rig.snapshots[rig.names[1]] = old.copy(coarseGranted = false)
                }
                return originalRead.read(packageName)
            }
            override fun writeFineBit(packageName: String, originalBit: Int) = originalRead.writeFineBit(packageName, originalBit)
        }
        val engine = SafetyEngine(port, rig.journal, { 700 }, { "boot" }, wait = { rig.clock += it })
        val result = engine.userReviewedReapplyWindow(requests, elapsed = { rig.clock })

        assertTrue(result.stopped)
        assertEquals(2, result.started)
        assertEquals(listOf(rig.names[0], rig.names[1]), result.results.map { it.packageName })
        assertTrue(result.results.first().success)
        assertFalse(result.results.last().success)
        assertEquals("stale item must remain unchanged", requests[1].entry, rig.records[rig.names[1]])
        assertTrue("no requests after the stale item are admitted", rig.names.drop(2).none { it in rig.records && rig.records[it] != requests[rig.names.indexOf(it)].entry })
    }

    @Test fun exactJournalEntryMismatchIsRejectedBeforeAnySetter() {
        val rig = Rig(3)
        val requests = rig.names.map(rig::request)
        val staleName = rig.names.first()
        val changedRow = rig.records.getValue(staleName).copy(lastVerifiedTime = 501)
        rig.records[staleName] = changedRow

        val result = rig.engine().userReviewedReapplyWindow(requests, elapsed = { rig.clock })

        assertTrue(result.stopped)
        assertEquals(1, result.started)
        assertTrue(rig.writes.isEmpty())
        assertEquals(changedRow, rig.records[staleName])
        assertTrue(rig.names.drop(1).all { rig.records[it] == requests[rig.names.indexOf(it)].entry })
    }

    @Test fun sameUidAsAnInFlightReviewedTargetIsRefusedBeforeTheSecondWrite() {
        val rig = Rig(3)
        val first = rig.names[1] // visible, so it remains in the settling window after its setter
        val second = rig.names[2]
        val revisedSnapshot = rig.snapshots.getValue(second).copy(
            identity = rig.snapshots.getValue(second).identity.copy(uid = rig.snapshots.getValue(first).identity.uid))
        rig.snapshots[second] = revisedSnapshot
        rig.records[second] = rig.records.getValue(second).copy(
            identity = revisedSnapshot.identity, invariantDigest = revisedSnapshot.invariantDigest())
        val requests = listOf(rig.request(first), rig.request(second))
        val originalSecond = requests.last().entry

        val result = rig.engine().userReviewedReapplyWindow(requests, elapsed = { rig.clock })

        assertTrue(result.stopped)
        assertEquals(2, result.started)
        assertTrue(result.results.first().success)
        assertFalse(result.results.last().success)
        assertEquals(listOf(first), rig.writes.map { it.first })
        assertEquals(originalSecond, rig.records[second])
    }

    @Test fun cancellationBeforeAdmissionLeavesEveryRequestedRecordAndSetterUntouched() {
        val rig = Rig(8)
        val originals = rig.records.toMap()
        val result = rig.engine().userReviewedReapplyWindow(rig.names.map(rig::request), canStart = { false }, elapsed = { rig.clock })

        assertTrue(result.stopped)
        assertEquals(0, result.started)
        assertTrue(result.results.isEmpty())
        assertTrue(rig.writes.isEmpty())
        assertEquals(originals, rig.records)
    }

    @Test fun lockedSettlingFailureKeepsRollbackLockAndExplicitHideIntent() {
        val rig = Rig(2)
        val first = rig.names[1]
        val original = rig.records.getValue(first).copy(state = TargetState.FAILED_ROLLBACK, originalBit = SENSITIVITY_BIT,
            restoreRequested = true, error = "old failure")
        rig.records[first] = original
        val requests = listOf(rig.request(first))
        val port = object : TargetPort {
            override fun compatibleFirmware() = rig.port.compatibleFirmware()
            override fun read(packageName: String) = rig.port.read(packageName)
            override fun writeFineBit(packageName: String, originalBit: Int) = rig.port.writeFineBit(packageName, originalBit)
        }
        val engine = SafetyEngine(port, rig.journal, { 700 }, { "boot" }, wait = { delay ->
            rig.clock += delay
            if (delay == 500L) rig.snapshots[first] = rig.snapshots.getValue(first).copy(coarseFlags = 0x200)
        })

        val result = engine.userReviewedReapplyWindow(requests, elapsed = { rig.clock })

        assertTrue(result.stopped)
        assertEquals(1, result.started)
        val failed = rig.records.getValue(first)
        assertEquals(TargetState.FAILED_ROLLBACK, failed.state)
        assertFalse(failed.restoreRequested)
        assertEquals(original.originalBit, failed.originalBit)
        assertEquals(original.invariantDigest, failed.invariantDigest)
        assertFalse(failed.settlingVerified)
        assertEquals("the reviewed target alone was written", listOf(first), rig.writes.map { it.first })
    }

    @Test fun persistenceFailureDuringAdmissionStopsFurtherWritesAndPreservesRestoreIntent() {
        val rig = Rig(10)
        val first = rig.names.first()
        val second = rig.names[1]
        val originalJournal = rig.journal
        val failingJournal = object : Journal {
            var commits = 0
            override fun entries() = originalJournal.entries()
            override fun commit(entry: Entry): Boolean {
                commits++
                if (entry.identity.packageName == second && commits == 2) return false
                return originalJournal.commit(entry)
            }
        }
        val engine = SafetyEngine(rig.port, failingJournal, { 700 }, { "boot" }, wait = { rig.clock += it })
        val result = engine.userReviewedReapplyWindow(rig.names.map(rig::request), elapsed = { rig.clock })

        assertTrue(result.stopped)
        assertEquals(2, result.started)
        assertTrue(result.results.none { it.success })
        assertTrue("only the first admitted visible target may have been written", rig.writes.all { it.first == first })
        assertTrue("the untouched restore-intent row is preserved", rig.records.getValue(second).restoreRequested)
        assertFalse("no later target may be admitted", rig.names.drop(2).any { pkg -> rig.records[pkg] != rig.request(pkg).entry })
    }
}
