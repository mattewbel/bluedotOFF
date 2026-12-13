package app.bluedotoff

import android.app.Application
import app.bluedotoff.core.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.json.JSONObject
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=Application::class)
class ManagementExclusionTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val file get() = File(context.noBackupFilesDir, "original-bit-journal.json")
    private val firmware = Firmware("samsung", 37, "90000", "management-fp", "management-build", "test", "verified")
    private val id = Identity("test.management.excluded", 0, 12001, listOf("management-signer"), 100, 3, 300)
    private val snapshot = Snapshot(id, "Test", listOf(id.packageName), true, true, true, false,
        0x300, 0x300, 0, 4, 4, false)

    @Before fun clean() {
        JournalTestFiles.clear(context)
    }

    private fun locked(originalBit: Int = SENSITIVITY_BIT, restoreRequested: Boolean = false, pkg: String = id.packageName) =
        Entry(id.copy(packageName = pkg), "Test", originalBit, true, TargetState.FAILED_ROLLBACK,
            700, firmware.key, "boot", true, error = "verified prior failure", invariantDigest = "a".repeat(64),
            settlingVerified = false, restoreRequested = restoreRequested, retryHide = false)

    private fun root() = JSONObject(file.readText())
    private fun writeRoot(value: JSONObject) { file.writeText(value.toString()) }
    private fun reload() { JournalTestFiles.forceReplicaRead(context) } // make the stored bytes differ so a new store must parse and verify them

    @Test fun exclusionAndReenablePreserveOriginalBitsLockFailureAndRestoreIntent() {
        for (originalBit in listOf(0, SENSITIVITY_BIT)) for (restoreIntent in listOf(false, true)) {
            JournalTestFiles.clear(context)
            File(file.path + ".bak").delete()
            File(file.path + ".new").delete()
            val original = locked(originalBit, restoreIntent)
            val store = JournalStore(context)
            assertTrue(store.commit(original))

            val excluded = ManagementExclusion.change(store, listOf(original), true).single()
            assertTrue(excluded.managementExcluded)
            assertEquals(1, excluded.managementRevision)
            assertEquals(original, excluded.copy(managementExcluded = false, managementRevision = 0))

            reload()
            val afterRestart = JournalStore(context).entries().single()
            assertEquals(excluded, afterRestart)
            val reenabled = ManagementExclusion.change(JournalStore(context), listOf(afterRestart), false).single()
            assertFalse(reenabled.managementExcluded)
            assertEquals(2, reenabled.managementRevision)
            assertEquals(original, reenabled.copy(managementExcluded = false, managementRevision = 0))
        }
    }

    @Test fun exclusionIsJournalOnlyAndBlocksWatchReconcileAndManualReadd() {
        val original = locked(originalBit = 0, restoreRequested = true)
        val store = JournalStore(context)
        assertTrue(store.commit(original))
        val excluded = ManagementExclusion.change(store, listOf(original), true).single()
        val reloaded = JournalStore(context).entries().single()
        assertEquals(excluded, reloaded)
        assertFalse(WatchPolicy.eligible(reloaded))
        assertTrue(WatchPolicy.units(listOf(reloaded), setOf(id.packageName)).isEmpty())
        assertEquals(reloaded, Reconcile.read(reloaded, snapshot, firmware.key, "new-boot"))

        val journal = object : Journal {
            override fun entries() = listOf(reloaded)
            override fun commit(entry: Entry) = false
        }
        var reads = 0
        var writes = 0
        val port = object : TargetPort {
            override fun compatibleFirmware() = firmware
            override fun read(packageName: String): Snapshot { reads++; return snapshot }
            override fun writeFineBit(packageName: String, originalBit: Int) { writes++ }
        }
        try {
            SafetyEngine(port, journal, { 800 }, { "boot" }, wait = {}).userHide(id.packageName)
            fail("manual add path must require management to be re-enabled first")
        } catch (_: SafetyException) {}
        assertEquals("the safety check may read current state, but it must not change the permission", 1, reads)
        assertEquals(0, writes)
        assertEquals(0, original.originalBit)
    }

    @Test fun staleExpectedEntryCannotExcludeNewerJournalEvidence() {
        val stale = locked()
        val store = JournalStore(context)
        assertTrue(store.commit(stale))
        val newer = stale.copy(error = "newer failure evidence")
        assertTrue(store.commit(newer))
        val before = file.readBytes()

        try { ManagementExclusion.change(store, listOf(stale), true); fail("stale reviewed row was accepted") }
        catch (_: SafetyException) {}

        assertArrayEquals(before, file.readBytes())
        assertEquals(newer, JournalStore(context).entries().single())
    }

    @Test fun ordinaryAppliedRecordCannotBeExcluded() {
        val applied = locked().copy(state = TargetState.APPLIED, settlingVerified = true, restoreRequested = false)
        val store = JournalStore(context)
        assertTrue(store.commit(applied))
        try { ManagementExclusion.change(store, listOf(applied), true); fail("ordinary applied entry was excludable") }
        catch (_: IllegalArgumentException) {}
        assertEquals(applied, JournalStore(context).entries().single())
    }

    @Test fun sharedGroupExclusionIsAtomicAndRejectsPartialSelectionsWithoutWriting() {
        val names = listOf("test.management.group.a", "test.management.group.b").sorted()
        val ids = names.mapIndexed { n, name -> id.copy(packageName = name, uid = 12100 + n, firstInstallTime = 200L + n) }
        val original = ids.mapIndexed { n, member ->
            Entry(member, member.packageName, if (n == 0) 0 else SENSITIVITY_BIT, true, TargetState.NEEDS_REVIEW,
                710, firmware.key, "boot", true, error = "group owner changed", invariantDigest = "b".repeat(64),
                sharedUserId = "management.shared", groupIdentities = ids, restoreRequested = n == 0)
        }
        val store = JournalStore(context)
        original.forEach { assertTrue(store.commit(it)) }

        val beforePartial = file.readBytes()
        try { ManagementExclusion.change(store, listOf(original.first()), true); fail("partial shared group was accepted") }
        catch (_: SafetyException) {}
        assertArrayEquals(beforePartial, file.readBytes())

        val excluded = ManagementExclusion.change(store, original, true)
        assertEquals(2, excluded.size)
        assertTrue(excluded.all { it.managementExcluded && it.managementRevision == 1L })
        assertEquals(original.map { it.copy(managementExcluded = true, managementRevision = 1) }, JournalStore(context).entries())

        val beforePartialResume = file.readBytes()
        try { ManagementExclusion.change(JournalStore(context), listOf(excluded.first()), false); fail("partial re-enable was accepted") }
        catch (_: SafetyException) {}
        assertArrayEquals(beforePartialResume, file.readBytes())

        val reenabled = ManagementExclusion.change(JournalStore(context), excluded, false)
        assertEquals(original.map { it.copy(managementRevision = 2) }, reenabled)
    }

    @Test fun schemaMovesFromOneToTwoForExclusionAndRemainsTwoAfterReenableAndRestart() {
        val original = locked()
        val store = JournalStore(context)
        assertTrue(store.commit(original))
        assertEquals(3, root().getInt("schema"))

        val excluded = ManagementExclusion.change(store, listOf(original), true).single()
        assertEquals(3, root().getInt("schema"))
        reload()
        val fromRestart = JournalStore(context).entries().single()
        assertEquals(excluded, fromRestart)
        val reenabled = ManagementExclusion.change(JournalStore(context), listOf(fromRestart), false).single()
        assertEquals(3, root().getInt("schema"))
        reload()
        assertEquals(reenabled, JournalStore(context).entries().single())
        assertEquals(3, root().getInt("schema"))
    }

    @Test fun schemaOneGuardRejectsAnExclusionEvenAfterItWasReenabled() {
        val original = locked()
        val store = JournalStore(context)
        assertTrue(store.commit(original))
        val excluded = ManagementExclusion.change(store, listOf(original), true).single()
        val reenabled = ManagementExclusion.change(store, listOf(excluded), false).single()
        assertFalse(reenabled.managementExcluded)
        assertEquals(2, reenabled.managementRevision)

        val changed = root().put("schema", 1)
        JournalTestFiles.clear(context) // A real invalid legacy input, without a valid modern replica hiding the parser error.
        writeRoot(changed)
        val downgradedBytes = file.readBytes()
        try { JournalStore(context).entries(); fail("schema 1 must reject nonzero management revision") }
        catch (_: IllegalStateException) {}
        assertFalse("writes must also stop behind the old-schema guard", JournalStore(context).commit(reenabled))
        assertArrayEquals(downgradedBytes, file.readBytes())
    }

    @Test fun olderCommitTransformAndSameRevisionReconciliationCannotEraseExclusion() {
        val original = locked()
        val store = JournalStore(context)
        assertTrue(store.commit(original))
        val excluded = ManagementExclusion.change(store, listOf(original), true).single()

        assertFalse("an old Entry without the management fields cannot overwrite current exclusion", store.commit(original))
        assertFalse("a transform cannot toggle exclusion or reset its revision", store.transform {
            it.copy(managementExcluded = false, managementRevision = 0)
        })
        assertFalse("even a current revision cannot reconcile an excluded record", store.transform {
            it.copy(state = TargetState.NEEDS_REAPPLY_UPDATE)
        })
        assertEquals(excluded, JournalStore(context).entries().single())
    }

    @Test fun corruptJournalMakesExclusionFailWithoutChangingDamagedBytes() {
        val original = locked()
        val store = JournalStore(context)
        assertTrue(store.commit(original))
        val corrupted = root().put("checksum", "not-the-payload-digest")
        writeRoot(corrupted)
        File(file.path + ".mirror").delete() // No usable latest copy: still fail closed.
        val before = file.readBytes()

        try { ManagementExclusion.change(JournalStore(context), listOf(original), true); fail("corrupt journal was changed") }
        catch (_: IllegalStateException) {}

        assertArrayEquals(before, file.readBytes())
    }

    @Test fun actualBuild99ReaderRejectsProtectedSchemaBeforeOldReconcileOrWrites() {
        val original=locked()
        val store=JournalStore(context)
        assertTrue(store.commit(original))
        val old=Legacy99JournalStore(context)
        assertThrows(IllegalStateException::class.java){old.entries()}
        val excluded=ManagementExclusion.change(store,listOf(original),true).single()
        fun rejectsWithoutWriting() {
            val before=file.readBytes()
            assertThrows(IllegalStateException::class.java){old.entries()}
            assertFalse(old.commit(original))
            assertFalse(old.transform{it.copy(state=TargetState.NEEDS_REAPPLY_BOOT)})
            assertArrayEquals(before,file.readBytes())
        }
        rejectsWithoutWriting()
        ManagementExclusion.change(store,listOf(excluded),false)
        rejectsWithoutWriting()
    }
}
