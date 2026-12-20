package app.bluedotoff
import android.app.Application

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import app.bluedotoff.core.Entry
import app.bluedotoff.core.Identity
import app.bluedotoff.core.TargetState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=Application::class)
class WatchDiagnosticsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before fun clearLocalHistory() {
        context.getSharedPreferences("watch-diagnostics", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("ui-state", Context.MODE_PRIVATE).edit().remove("watchRunning").commit()
    }

    private fun entry(name:String,state:TargetState=TargetState.APPLIED)=Entry(
        Identity(name,0,10001,listOf("private.signer"),1,1,1),"private label",256,true,state,1,"private firmware","private boot",true,
        error="private error",settlingVerified=true)

    @Test fun holdsAreAnonymousAndNormalEntriesStayQuiet() {
        val normal=entry("private.package")
        WatchDiagnostics.openHolds(context,listOf(normal,normal.copy(enabled=false),normal.copy(managementExcluded=true)),emptySet())
        WatchDiagnostics.watchHolds(context,mapOf("stillHidden" to 7,"private.reason" to 9))
        assertFalse(WatchDiagnostics.report(context).contains("App-open holds"))
        assertFalse(WatchDiagnostics.report(context).contains("Watch skips"))
        WatchDiagnostics.openHolds(context,listOf(normal.copy(state=TargetState.UNSUPPORTED_STATE),
            normal.copy(state=TargetState.FAILED_ROLLBACK),normal.copy(restoreRequested=true),normal),emptySet())
        val prefs=context.getSharedPreferences("watch-diagnostics",0)
        val stored=prefs.getString("last_open_holds",null)!!
        assertFalse(stored.contains("private"))
        val report=WatchDiagnostics.report(context)
        assertTrue(report.contains("permissionState=1"))
        assertTrue(report.contains("locked=1"))
        assertTrue(report.contains("restore=1"))
        assertFalse(report.contains("private"))
        WatchDiagnostics.openHolds(context,listOf(normal),setOf(normal.identity.packageName))
        assertTrue(WatchDiagnostics.report(context).contains("pending=1"))
    }

    @Test fun latestNonemptyIsAgeLabeledAndCountsAreBounded() {
        WatchDiagnostics.watchHolds(context,mapOf("otherPermissionState" to Int.MAX_VALUE,"permission" to -2,"private.reason" to 3))
        WatchDiagnostics.watchHolds(context,emptyMap())
        val prefs=context.getSharedPreferences("watch-diagnostics",0)
        val row=org.json.JSONObject(prefs.getString("last_watch_holds",null)!!)
        assertTrue(row.keys().asSequence().toSet()==setOf("at","otherPermissionState"))
        assertTrue(row.getInt("otherPermissionState")==9999)
        row.put("at",1L)
        prefs.edit().putString("last_watch_holds",row.toString()).commit()
        val report=WatchDiagnostics.report(context)
        assertTrue(report.contains("last nonempty observation, at least 1 day ago"))
        assertFalse(report.contains("private.reason"))
    }

    @Test fun corruptHoldDataNeverLeaksText() {
        val prefs=context.getSharedPreferences("watch-diagnostics",0)
        prefs.edit().putString("last_watch_holds","""{"at":"private.time","otherPermissionState":"private.value","private.key":42}""")
            .putString("last_open_holds","private.invalid").commit()
        val report=WatchDiagnostics.report(context)
        assertFalse(report.contains("private."))
        WatchDiagnostics.watchHolds(context,mapOf("permission" to 1))
        assertTrue(WatchDiagnostics.report(context).contains("permission=1"))
    }

    @Test fun ringKeepsOnlyTenWhitelistedEventsWithApproximateAges() {
        repeat(12) { WatchDiagnostics.record(context, WatchDiagnostics.Event.USB_OFF) }

        val text = WatchDiagnostics.report(context)
        assertTrue(text.contains("latest 10 events"))
        assertTrue(text.contains("USB debugging reported off"))
        assertTrue(text.contains("approximate ages"))
        assertTrue(text.lines().count { it.contains("ago  USB debugging reported off") }==10)
        assertFalse(text.contains("latest 12 events"))
        assertFalse(text.contains("package"))
    }

    @Test fun latestWorkTotalsAreSeparateAndDoNotCreateEvents() {
        WatchDiagnostics.record(context, WatchDiagnostics.Event.ATTACH_NEW)
        WatchDiagnostics.watchWork(context, checked = 37, rewritten = 4)

        val text = WatchDiagnostics.report(context)
        assertTrue(text.contains("37 apps read; 4 successful writes"))
        assertTrue(text.contains("New helper Binder linked"))
        assertTrue(text.contains("latest 10 events"))
    }

    @Test fun noWritePassKeepsLastSuccessfulWriteAndOpenWorkHasItsOwnLine() {
        WatchDiagnostics.watchWork(context, checked = 9, rewritten = 3)
        WatchDiagnostics.watchWork(context, checked = 12, rewritten = 0)
        WatchDiagnostics.openWork(context, checked = 5, rewritten = 2)
        val text = WatchDiagnostics.report(context)

        assertTrue(text.contains("12 apps read; 0 successful writes"))
        assertTrue(text.contains("Latest app-open automatic reapply"))
        assertTrue(text.contains("5 apps verified complete; 2 successful writes"))
        assertTrue(text.contains("Last successful write"))
        assertTrue(text.contains("2 apps"))
    }

    @Test fun uncertainContactIsReportedAsAnEventWithoutGuessingCurrentStatus() {
        WatchDiagnostics.record(context, WatchDiagnostics.Event.CONTACT_UNCONFIRMED)
        val text = WatchDiagnostics.report(context)
        assertTrue(text.contains("Helper contact could not be confirmed"))
        assertFalse(text.contains("Current watch status:"))
        WatchDiagnostics.record(context, WatchDiagnostics.Event.CONTACT_DELAYED)
        assertTrue(WatchDiagnostics.report(context).contains("Expected helper contact was delayed"))
    }

    @Test fun aPassSavedByBuild57KeepsItsOriginalMeaning() {
        context.getSharedPreferences("watch-diagnostics",0).edit()
            .putString("last_work","""{"at":1000,"checked":3,"rewritten":0}""").commit()
        assertTrue(WatchDiagnostics.report(context).contains("3 apps with verification snapshots"))
    }

    @Test fun restartTimingCountsVerifiedResultsAndNeverLeaksUntrustedSavedText(){
        var now=100L
        val t=RestartTiming{now}
        WatchDiagnostics.restartWork(context,t,12,0)
        assertTrue(WatchDiagnostics.report(context).contains("from batch start (ms): none"))
        repeat(20){now+=10;t.confirmed()}
        t.historyMs=17;now+=32
        WatchDiagnostics.restartWork(context,t,22,21)
        val text=WatchDiagnostics.report(context)
        assertTrue(text.contains("verified 21/22 apps, 232 ms including display history 17 ms"))
        assertTrue(text.contains("first/p50/p95/last from batch start (ms): 10/100/190/200"))
        context.getSharedPreferences("watch-diagnostics",0).edit().putString("last_restart_batch","untrusted.private").commit()
        assertFalse(WatchDiagnostics.report(context).contains("untrusted.private"))
    }
    @Test fun lastVerificationRetryIsAnonymousSeparateFromOrdinaryWorkAndTyped(){
        val summary=app.bluedotoff.core.WatchEngine.RetrySummary(1,750L,1,true)
        WatchDiagnostics.verificationRetry(context,summary)
        WatchDiagnostics.watchWork(context,2,0)
        assertTrue(WatchDiagnostics.report(context).contains("waits=1, planned wait (ms)=750, attempts=1, verified=true"))
        WatchDiagnostics.verificationRetry(context,summary.copy(attempts=0,verified=false))
        val text=WatchDiagnostics.report(context)
        assertTrue(text.contains("attempts=0, verified=false"))
        assertFalse(text.contains("verified=true"))
        val prefs=context.getSharedPreferences("watch-diagnostics",0)
        val stored=org.json.JSONObject(prefs.getString("last_verification_retry",null)!!)
        assertTrue(stored.keys().asSequence().toSet()==setOf("at","waits","plannedMs","attempts","verified"))
        prefs.edit().putString("last_verification_retry",stored.put("attempts","private.example").toString()).commit()
        val corrupt=WatchDiagnostics.report(context)
        assertFalse(corrupt.contains("private.example"))
        assertTrue(corrupt.contains("2 apps read"))
    }
}
