package app.bluedotoff.core

import org.junit.Assert.*
import org.junit.Test

class NewRegistrationTest {
    private fun manual(rig: HidePipelineTest.Rig) = SafetyEngine(
        rig.port, rig.journal, { rig.clock }, { "boot" }, { rig.clock += it }, skipNewAlreadyOff = true
    )

    @Test fun freshOffDoesNotRegisterOrConsumeALaterTarget() {
        val rig = HidePipelineTest.Rig(2)
        val (off, on) = rig.names
        rig.snapshots[off] = rig.snapshots.getValue(off).copy(fineFlags = 0x201)
        val result = manual(rig).userHideWindow(rig.names, elapsed = { rig.clock })
        assertFalse(result.stopped)
        val skipped = result.results.single { it.packageName == off }
        assertEquals(rig.snapshots[off], skipped.skippedAlreadyOff)
        assertFalse(skipped.success)
        assertNull(skipped.entry)
        assertFalse(rig.records.containsKey(off))
        assertTrue(result.results.single { it.packageName == on }.success)
        assertEquals(listOf(on), rig.writes.map { it.first })
    }

    @Test fun singleRegistrationUsesCurrentValueAndKeepsRestoredHistoryUnchanged() {
        val rig = HidePipelineTest.Rig(1, off = true)
        val pkg = rig.names.single()
        rig.engine().userHide(pkg)  // A registration made by an older build.
        val engine = manual(rig)
        assertEquals(0, engine.userHide(pkg).originalBit)
        val restored = engine.userRestore(pkg)
        assertFalse(restored.enabled)
        rig.onCommit = { fail("a skipped registration must not change the journal") }
        val result = TargetBatch.Runner().run(pkg) { engine.userOne(it, true) { true } }
        assertEquals(0, result.skippedAlreadyOff?.bit)
        assertEquals(restored, rig.records[pkg])
        assertTrue(rig.writes.isEmpty())
    }

    @Test fun failedReadOrUnknownOwnerIsNeverPresentedAsAlreadyOff() {
        val rig = HidePipelineTest.Rig(1, off = true)
        val pkg = rig.names.single()
        val engine = manual(rig)
        rig.onRead = { _, snapshot -> snapshot.copy(peersAuthoritative = false) }
        val rejected = TargetBatch.Runner().run(pkg) { engine.userOne(it, true) { true } }
        assertFalse(rejected.handled)
        assertTrue(rejected.error.isNotBlank())
        rig.disconnected = true
        val unreadable = TargetBatch.Runner().run(pkg) { engine.userOne(it, true) { true } }
        assertFalse(unreadable.handled)
        assertTrue(rig.records.isEmpty())
        assertTrue(rig.writes.isEmpty())
    }
    private fun assuming(rig: HidePipelineTest.Rig, packages: Set<String>) = SafetyEngine(
        rig.port, rig.journal, { rig.clock }, { "boot" }, { rig.clock += it },
        assumeOn = packages.associateWith { rig.snapshots.getValue(it).identity.uid }
    )

    /** 1.3.6 build 85: a leftover hide the user picks again records ON (what it was before the old install hid it),
     *  writes nothing now, and Restore turns the indicator on. */
    @Test fun aPickedLeftoverHideRecordsOnWithoutWritingAndRestoreTurnsItOn() {
        val rig = HidePipelineTest.Rig(2, off = true)
        val (picked, other) = rig.names
        val engine = assuming(rig, setOf(picked))
        // Until verified the record keeps the read OFF: an interrupted registration never restores to an assumed ON.
        rig.onCommit = { if (it.state == TargetState.PENDING_HIDE) assertEquals(0, it.originalBit) }
        val hidden = engine.userHideWindow(rig.names, elapsed = { rig.clock }).results.associateBy { it.packageName }
        val entry = hidden.getValue(picked).entry!!
        assertEquals(SENSITIVITY_BIT, entry.originalBit)
        assertEquals(TargetState.APPLIED, entry.state)
        assertTrue(entry.enabled && entry.settlingVerified)
        assertFalse(entry.changedByUs)
        assertEquals(0, hidden.getValue(other).entry!!.originalBit)
        assertTrue(rig.writes.isEmpty())
        assertFalse(engine.userRestore(picked).enabled)
        assertEquals(listOf(picked to SENSITIVITY_BIT), rig.writes.map { it.first to it.second })
    }

    /** Any earlier record (here: registered OFF and restored) keeps the value it read: OFF stays its original. */
    @Test fun anEarlierRecordKeepsTheReadOriginal() {
        val rig = HidePipelineTest.Rig(1, off = true)
        val pkg = rig.names.single()
        rig.engine().userHide(pkg)
        assertFalse(rig.engine().userRestore(pkg).enabled)
        assertEquals(0, assuming(rig, setOf(pkg)).userHide(pkg).originalBit)
        assertTrue(rig.writes.isEmpty())
    }

    /** The app was replaced while waiting (another UID): the guess was about the app the user saw, so OFF is kept. */
    @Test fun anotherInstallUnderTheSameNameKeepsTheReadOriginal() {
        val rig = HidePipelineTest.Rig(1, off = true)
        val pkg = rig.names.single()
        val engine = SafetyEngine(rig.port, rig.journal, { rig.clock }, { "boot" }, { rig.clock += it }, assumeOn = mapOf(pkg to 99999))
        assertEquals(0, engine.userHide(pkg).originalBit)
    }
}
