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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=Application::class)
class ManagementResumeInstallTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val file get() = File(context.noBackupFilesDir, "original-bit-journal.json")
    private val firmware = Firmware("samsung", 37, "90000", "resume-fp", "resume-build", "test", "verified")
    private val oldId = Identity("test.management.resume", 0, 13001, listOf("resume-signer"), 100, 1, 200)
    private val oldSnapshot = Snapshot(oldId, "Test", listOf(oldId.packageName), true, true, true, false,
        0x80301, 0x301, 0, 4, 4, false)
    private val oldFailure = FailureEvidence(FailureEvidence.Operation.HIDE, FailureEvidence.Phase.VERIFY_500MS,
        FailureEvidence.Category.STATE_CHANGED, 700, FailureEvidence.Setter.RETURNED,
        FailureEvidence.RollbackPhase.VERIFY, FailureEvidence.Category.STATE_CHANGED,
        FailureEvidence.RollbackResult.CONDITIONS_DIFFER)

    @Before fun clean() {
        file.delete()
        File(file.path + ".bak").delete()
        File(file.path + ".new").delete()
    }

    private fun locked(pkg: String = oldId.packageName, id: Identity = oldId, group: List<Identity> = emptyList()) =
        Entry(id.copy(packageName = pkg), "Test", 0, true, TargetState.FAILED_ROLLBACK, 700,
            firmware.key, "boot:7", true, error = "old rollback still needs review",
            invariantDigest = oldSnapshot.invariantDigest(), settlingVerified = false,
            sharedUserId = if (group.isEmpty()) null else "resume.shared", groupIdentities = group,
            restoreRequested = true, lastFailure = oldFailure)

    private fun store() = JournalStore(context)

    private fun reenable(original: Entry, journal: JournalStore = store()): Entry {
        assertTrue(journal.commit(original))
        val excluded = ManagementExclusion.change(journal, listOf(original), true).single()
        return ManagementExclusion.change(journal, listOf(excluded), false).single()
    }

    @Test fun resumingTheSameInstallationKeepsTheOriginalLockedRecordAndEvidence() {
        val original = locked()
        val journal = store()
        assertTrue(journal.commit(original))
        val excluded = ManagementExclusion.change(journal, listOf(original), true).single()
        val resumed = ManagementExclusion.change(journal, listOf(excluded), false).single()
        assertEquals(2, resumed.managementRevision)

        val local = LocalEntryEvents.read(resumed, "resume-fp", "boot:8") { oldId }
        val full = Reconcile.read(resumed, oldSnapshot, firmware.key, "boot:8")

        assertEquals(resumed, local)
        assertEquals(resumed, full)
        assertEquals(TargetState.FAILED_ROLLBACK, full.state)
        assertTrue(full.enabled)
        assertTrue(full.restoreRequested)
        assertEquals(0, full.originalBit)
        assertEquals(resumed.error, full.error)
        assertEquals(oldFailure, full.lastFailure)
        assertEquals(resumed.invariantDigest, full.invariantDigest)
        assertEquals(resumed, journal.entries().single())
    }

    @Test fun aDifferentInstallStaysUntouchedWhileItsOldRecordIsExcluded() {
        val original = locked()
        val journal = store()
        assertTrue(journal.commit(original))
        val excluded = ManagementExclusion.change(journal, listOf(original), true).single()
        val replacementId = oldId.copy(uid = 13009, firstInstallTime = 900, versionCode = 4, lastUpdateTime = 901)
        val replacement = oldSnapshot.copy(identity = replacementId)
        var localIdentityReads = 0

        val local = LocalEntryEvents.read(excluded, "resume-fp", "boot:8") { localIdentityReads++; replacementId }
        val full = Reconcile.read(excluded, replacement, firmware.key, "boot:8")

        assertEquals(excluded, local)
        assertEquals(excluded, full)
        assertEquals("excluded local events do not even classify an install replacement", 0, localIdentityReads)
        assertEquals(excluded, journal.entries().single())
    }

    @Test fun afterReenableLocalAndFullReadsRetireOnlyTheOldInstallThenManualHideUsesFreshOriginal() {
        val original = locked()
        val journal = store()
        assertTrue(journal.commit(original))
        val excluded = ManagementExclusion.change(journal, listOf(original), true).single()
        val resumed = ManagementExclusion.change(journal, listOf(excluded), false).single()
        val replacementId = oldId.copy(uid = 13009, firstInstallTime = 900, versionCode = 4, lastUpdateTime = 901)
        val replacement = oldSnapshot.copy(identity = replacementId)

        val local = LocalEntryEvents.read(resumed, "resume-fp", "boot:7") { replacementId }
        val full = Reconcile.read(resumed, replacement, firmware.key, "boot:7")
        assertOldInstallInactive(resumed, local)
        assertOldInstallInactive(resumed, full)

        assertTrue("the locally observed old-install state can be durably recorded", journal.transform { local })
        assertEquals(local, journal.entries().single())
        val readAgain = Reconcile.read(journal.entries().single(), replacement, firmware.key, "boot:7")
        assertEquals(TargetState.INACTIVE_INSTALL, readAgain.state)
        assertTrue(journal.transform { readAgain })

        var current = replacement.copy(fineFlags = 0x80301)
        val writes = mutableListOf<Pair<String, Int>>()
        val port = object : TargetPort {
            override fun compatibleFirmware() = firmware
            override fun read(packageName: String) = current
            override fun writeFineBit(packageName: String, originalBit: Int) {
                writes += packageName to originalBit
                current = current.copy(fineFlags = (current.fineFlags and SENSITIVITY_BIT.inv()) or originalBit)
            }
        }
        val engine = SafetyEngine(port, journal, { 1_000 }, { "boot:7" }, wait = {})

        val newlyManaged = engine.userHide(replacementId.packageName)

        assertEquals("newly installed app's currently ON bit becomes its fresh original", SENSITIVITY_BIT, newlyManaged.originalBit)
        assertEquals(replacementId, newlyManaged.identity)
        assertEquals(2, newlyManaged.managementRevision)
        assertFalse(newlyManaged.managementExcluded)
        assertEquals(TargetState.APPLIED, newlyManaged.state)
        assertTrue(newlyManaged.settlingVerified)
        assertEquals(0, current.bit)
        assertEquals(listOf(replacementId.packageName to 0), writes)
        assertEquals(newlyManaged, journal.entries().single())

        val restored = engine.userRestore(replacementId.packageName)
        assertEquals(TargetState.NOT_APPLIED, restored.state)
        assertFalse(restored.enabled)
        assertEquals(SENSITIVITY_BIT, restored.originalBit)
        assertEquals(2, restored.managementRevision)
        assertEquals(SENSITIVITY_BIT, current.bit)
        assertEquals(listOf(replacementId.packageName to 0, replacementId.packageName to SENSITIVITY_BIT), writes)
        assertEquals(restored, journal.entries().single())
    }

    @Test fun resumingAGroupWithOneNewInstallDoesNotReleaseEitherOldGroupLock() {
        val names = listOf("test.management.group.resume.a", "test.management.group.resume.b").sorted()
        val identities = names.mapIndexed { index, pkg ->
            oldId.copy(packageName = pkg, uid = 13100 + index, firstInstallTime = 200L + index)
        }
        val originals = identities.map { id ->
            locked(id.packageName, id, identities).copy(originalBit = SENSITIVITY_BIT,
                invariantDigest = oldSnapshot.invariantDigest(), sharedUserId = "resume.shared")
        }
        val journal = store()
        originals.forEach { assertTrue(journal.commit(it)) }
        val excluded = ManagementExclusion.change(journal, originals, true)
        val resumed = ManagementExclusion.change(journal, excluded, false)
        assertTrue(resumed.all { !it.managementExcluded && it.managementRevision == 2L })

        val replacementId = identities.first().copy(uid = 13200, firstInstallTime = 950, versionCode = 5, lastUpdateTime = 951)
        val snapshots = identities.associate { id ->
            val currentId = if (id.packageName == identities.first().packageName) replacementId else id
            id.packageName to Snapshot(currentId, id.packageName, names, true, true, true, false,
                0x80301, 0x301, 0, 4, 4, false, sharedUserId = "resume.shared",
                peersAuthoritative = true, singletonVerified = true)
        }

        val readRows = resumed.map { row -> Reconcile.read(row, snapshots.getValue(row.identity.packageName), firmware.key, "boot:7", snapshots) }

        assertEquals(resumed, readRows)
        assertTrue(readRows.all { it.enabled && it.state == TargetState.FAILED_ROLLBACK })
        assertTrue(readRows.all { it.managementRevision == 2L && !it.managementExcluded })
        assertTrue(readRows.all { it.originalBit == SENSITIVITY_BIT && it.error == "old rollback still needs review" && it.lastFailure == oldFailure })
        assertTrue(journal.transform { changed -> readRows.single { it.identity.packageName == changed.identity.packageName } })
        assertEquals(resumed, journal.entries())
    }

    @Test fun revisionTwoPendingOperationsKeepTheirOriginalsAcrossInstallAndFirmwareChanges() {
        val replacementId=oldId.copy(uid=13999,firstInstallTime=999,versionCode=8,lastUpdateTime=1000)
        val replacement=oldSnapshot.copy(identity=replacementId)
        val states=listOf(TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE,TargetState.PENDING_SHOW)
        states.forEach { state ->
            val pending=locked().copy(state=state,managementRevision=2,
                changedByUs=state!=TargetState.PENDING_HIDE,restoreRequested=state==TargetState.PENDING_RESTORE,
                retryHide=false)

            val local=LocalEntryEvents.read(pending,"resume-fp","boot:8"){replacementId}
            assertEquals("local package event must not retire $state",pending,local)

            val beforeReenable=pending.copy(managementRevision=0)
            val oldRevision=Reconcile.read(beforeReenable,replacement,"different-firmware","boot:8")
            val resumedRevision=Reconcile.read(pending,replacement,"different-firmware","boot:8")
            assertEquals("revision change cannot skip pending firmware protection for $state",
                oldRevision.copy(managementRevision=2),resumedRevision)
            assertEquals(state,resumedRevision.state)
            assertTrue(resumedRevision.enabled)
            assertEquals(pending.identity,resumedRevision.identity)
            assertEquals(pending.originalBit,resumedRevision.originalBit)
            assertEquals(pending.restoreRequested,resumedRevision.restoreRequested)
            assertEquals(pending.lastFailure,resumedRevision.lastFailure)
            assertEquals(pending.invariantDigest,resumedRevision.invariantDigest)
        }
    }

    private fun assertOldInstallInactive(original: Entry, observed: Entry) {
        assertEquals(TargetState.INACTIVE_INSTALL, observed.state)
        assertFalse(observed.enabled)
        assertEquals(original.identity, observed.identity)
        assertEquals(original.originalBit, observed.originalBit)
        assertEquals(original.error, observed.error)
        assertEquals(original.lastFailure, observed.lastFailure)
        assertEquals(original.invariantDigest, observed.invariantDigest)
        assertEquals(original.restoreRequested, observed.restoreRequested)
        assertEquals(original.managementRevision, observed.managementRevision)
        assertFalse(observed.managementExcluded)
    }
}
