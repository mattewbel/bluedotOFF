package app.bluedotoff
import android.app.Application

import androidx.test.core.app.ApplicationProvider
import android.content.Context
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

    @Test fun ringKeepsOnlyTenWhitelistedEventsAndEnglishTimestamps() {
        repeat(12) { WatchDiagnostics.record(context, WatchDiagnostics.Event.USB_OFF) }

        val text = WatchDiagnostics.report(context)
        assertTrue(text.contains("latest 10 events"))
        assertTrue(text.contains("USB debugging reported off"))
        assertTrue(text.contains("T"))
        assertFalse(text.contains("latest 12 events"))
        assertFalse(text.contains("package"))
    }

    @Test fun latestWorkTotalsAreSeparateAndDoNotCreateEvents() {
        WatchDiagnostics.record(context, WatchDiagnostics.Event.ATTACH_NEW)
        WatchDiagnostics.watchWork(context, checked = 37, rewritten = 4)

        val text = WatchDiagnostics.report(context)
        assertTrue(text.contains("37 apps read; 4 successful writes"))
        assertTrue(text.contains("New helper connection confirmed"))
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
