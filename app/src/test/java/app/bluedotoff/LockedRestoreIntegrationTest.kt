package app.bluedotoff

import android.app.Application
import app.bluedotoff.core.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class LockedRestoreIntegrationTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private val file get()=File(app.noBackupFilesDir,"original-bit-journal.json")
    private val pkg="test.restore"
    private val fw="fingerprint|build|oneui|37|model|verified"
    private val id=Identity(pkg,0,10456,listOf("cert"),10,2,30)
    private val current=Snapshot(id,"Test",listOf(pkg),true,true,true,false,512,512,0,4,4,false)
    private val entry=Entry(id,"Test",256,true,TargetState.FAILED_ROLLBACK,100,fw,"boot",true,
        invariantDigest=current.invariantDigest(),restoreRequested=true)
    private val evidence=FailureEvidence(FailureEvidence.Operation.RESTORE,FailureEvidence.Phase.VERIFY_500MS,
        FailureEvidence.Category.TRANSPORT,1234,FailureEvidence.Setter.RETURNED,FailureEvidence.RollbackPhase.READ,
        FailureEvidence.Category.TRANSPORT,FailureEvidence.RollbackResult.READ_OR_WRITE_FAILED)
    private fun model()=UiModel(gate=Gate.READY,page=Page.DETAIL,entries=listOf(entry),candidates=listOf(current),
        selected=pkg,connected=true,freshPackages=setOf(pkg))
    @Before fun clean() { JournalTestFiles.clear(app) }

    @Test fun evidenceSurvivesActualParseAndDoesNotChangeOriginalRecordFields() {
        val row=entry.copy(lastFailure=evidence)
        assertTrue(JournalStore(app).commit(row));JournalTestFiles.forceReplicaRead(app)
        assertEquals(row,JournalStore(app).entries().single())
        val payload=JSONArray(JSONObject(file.readText()).getString("payload")).getJSONObject(0)
        assertEquals(256,payload.getInt("originalBit"));assertEquals(3,JSONObject(file.readText()).getInt("schema"))
        assertFalse(payload.has("fineFlags"));assertFalse(payload.has("exception"))
    }

    @Test fun oldRecordKeepsUnknownFailureStageRatherThanInferringFromItsError() {
        assertTrue(Legacy103JournalStore(app).commit(entry))
        val row=JournalStore(app).entries().single()
        assertNull(row.lastFailure)
        assertTrue(singleRestoreComparison(row,current,fw).contains("not recorded; cause unknown"))
    }

    @Test fun futureDiagnosticEnumsRemainUnknownWithoutUnlockingOrDiscardingTheRecord() {
        assertTrue(Legacy103JournalStore(app).commit(entry.copy(lastFailure=evidence)))
        val root=JSONObject(file.readText());val rows=JSONArray(root.getString("payload"))
        val f=rows.getJSONObject(0).getJSONObject("lastFailure")
        listOf("operation","phase","category","setter","rollbackPhase","rollbackCategory","rollbackResult").forEach{f.put(it,"FUTURE_VALUE")}
        val payload=rows.toString();file.writeText(root.put("payload",payload).put("checksum",BinderBackend.digest(payload.toByteArray())).toString())
        val row=JournalStore(app).entries().single()
        assertEquals(entry,row.copy(lastFailure=null))
        assertEquals(FailureEvidence(recordedAt=1234),row.lastFailure)
        assertFalse(row.needsReapply)
    }

    @Test fun onlyFreshSelectedIdleDetailOffersRetryAndBindsTheDisplayedRecord() {
        assertEquals(LockedRestore.Request(entry,current),detailLockedRestore(model(),pkg,fw))
        listOf(model().copy(freshPackages=emptySet()),model().copy(loadingDetail=true),model().copy(busy=true),
            model().copy(page=Page.HOME),model().copy(gate=Gate.CHECKING),model().copy(selected="other"),model().copy(connected=false),
            model().copy(entries=listOf(entry.copy(state=TargetState.NEEDS_REVIEW)))).forEach{
            assertNull(detailLockedRestore(it,pkg,fw))
        }
        assertNull(detailLockedRestore(model(),pkg,null))
        assertNull(detailLockedRestore(model().copy(candidates=listOf(current.copy(peersAuthoritative=false))),pkg,fw))
    }

    @Test fun bulkAndAutomaticTargetsRemainExcludedAndCannotAcceptSingleRetryToken() {
        // MainActivity.perform uses the existing plan: a single explicit restore is intentionally retained.
        assertEquals(listOf(pkg) to 0,model().restorePlan(listOf(pkg)))
        assertTrue(model().reapplyTargetPackages.isEmpty())
        assertEquals(listOf("another"),model().restorePlan(listOf(pkg,"another")).first)
        for((hide,auto,targets) in listOf(Triple(true,false,listOf(pkg)),Triple(false,true,listOf(pkg)),Triple(false,false,listOf(pkg,"another")))) {
            try {
                BatchPipeline.run(app,targets,emptyMap(),hide,false,auto,false,emptySet(),ReapplySource.APP_OPEN,{true},false,{},
                    lockedRestore=LockedRestore.Request(entry,current))
                fail("invalid route must refuse before connecting")
            }catch(_:IllegalArgumentException){}
        }
        assertFalse(file.exists())
    }

    @Test fun diagnosticComparisonsArePassiveAnonymousAndDoNotCallNewEvidenceTheOldCause() {
        val output=singleRestoreComparison(entry.copy(lastFailure=evidence),current,fw)
        assertTrue(output.contains("not proof of the original lock cause"))
        assertTrue(output.contains("not proof a system setting changed"))
        assertTrue(output.contains("full firmware profile: matches"))
        assertFalse(output.contains(pkg));assertFalse(output.contains("cert"));assertFalse(file.exists())
        assertTrue(singleRestoreComparison(entry,null,null).contains("Current comparisons: unknown"))
    }
}
