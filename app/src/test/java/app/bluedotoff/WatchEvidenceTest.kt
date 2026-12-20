package app.bluedotoff

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WatchEvidenceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val first = "11111111-1111-4111-8111-111111111111"
    private val second = "22222222-2222-4222-8222-222222222222"
    private val oldHelper = "33333333-3333-4333-8333-333333333333"
    private val liveHelper = "44444444-4444-4444-8444-444444444444"

    @Before fun clearEvidenceAndLegacyHistory() {
        context.getSharedPreferences("watch-evidence", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("watch-diagnostics", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun callbacksMayArriveBeforeTheirHostFailureAndStillCorrelateById() {
        WatchEvidence.helperFailure(context, first, "PACKAGE_CALLBACK", "SECURITY")
        WatchEvidence.exit(context, first, "INSTALL_LOOKUP_UNAVAILABLE")
        WatchEvidence.hostFailure(context, first, "HANDSHAKE_TIMEOUT")

        val report = WatchEvidence.report(context)
        assertEquals(1, report.lines().count { it.startsWith("Start attempt:") })
        assertTrue(report.contains("HANDSHAKE_TIMEOUT"))
        assertTrue(report.contains("PACKAGE_CALLBACK"))
        assertTrue(report.contains("SECURITY"))
        assertTrue(report.contains("INSTALL_LOOKUP_UNAVAILABLE"))
        assertFalse(report.contains(first))
    }

    @Test fun rapidIndependentAttemptsKeepTheirFailureEvidenceSeparate() {
        WatchEvidence.hostFailure(context, first, "HANDSHAKE_TIMEOUT")
        WatchEvidence.hostFailure(context, second, "ADB_AUTHENTICATION_FAILED")

        val report = WatchEvidence.report(context)
        val attempts = report.lines().filter { it.startsWith("Start attempt:") }
        assertEquals(2, attempts.size)
        assertTrue(attempts.any { it.contains("HANDSHAKE_TIMEOUT") })
        assertTrue(attempts.any { it.contains("ADB_AUTHENTICATION_FAILED") })
        assertFalse(report.contains(first))
        assertFalse(report.contains(second))
    }

    @Test fun lateCallbackFromPreviousHelperCannotExplainDifferentHelpersDeath() {
        WatchEvidence.helperFailure(context, oldHelper, "PACKAGE_CALLBACK", "SECURITY")
        WatchEvidence.died(context, liveHelper)

        val report = WatchEvidence.report(context)
        assertTrue(report.contains("Helper exit:"))
        assertTrue(report.contains("no helper exit reason received"))
        assertFalse(report.contains("INSTALL_LOOKUP_UNAVAILABLE"))
        assertFalse(report.contains(oldHelper))
        assertFalse(report.contains(liveHelper))
    }

    @Test fun hostFailureForRestartGetsItsOwnEntryAcrossSeparateReportReads() {
        WatchEvidence.helperFailure(context, oldHelper, "PACKAGE_CALLBACK", "SECURITY")
        val beforeRestart = WatchEvidence.report(context)
        assertTrue(beforeRestart.contains("PACKAGE_CALLBACK"))

        WatchEvidence.hostFailure(context, second, "ADB_AUTHENTICATION_FAILED")
        val afterRestart = WatchEvidence.report(context)
        assertEquals(2, afterRestart.lines().count { it.startsWith("Start attempt:") })
        assertTrue(afterRestart.contains("ADB_AUTHENTICATION_FAILED"))
        assertFalse(afterRestart.contains(second))
    }

    @Test fun malformedIdsAndUntrustedTokensAreIgnoredWithoutLeakingInput() {
        val hostile = "bad-id-PRIVATE-PACKAGE-123"
        WatchEvidence.hostFailure(context, hostile, "HANDSHAKE_TIMEOUT")
        WatchEvidence.helperFailure(context, first, "PACKAGE_CALLBACK\n$hostile", "SECURITY\n$hostile")
        WatchEvidence.exit(context, first, "INSTALL_LOOKUP_UNAVAILABLE\n$hostile")
        WatchEvidence.died(context, hostile)

        val report = WatchEvidence.report(context)
        assertFalse(report.contains(hostile))
        assertFalse(report.contains("PRIVATE-PACKAGE"))
        assertFalse(report.contains("SECURITY\n"))
    }

    @Test fun build69RingAndReadStatisticsRemainInTheCombinedReport() {
        repeat(12) { WatchDiagnostics.record(context, WatchDiagnostics.Event.USB_OFF) }
        WatchDiagnostics.watchWork(context, checked = 37, rewritten = 4)
        WatchEvidence.hostFailure(context, first, "HANDSHAKE_TIMEOUT")

        val report = WatchDiagnostics.report(context)
        assertTrue(report.contains("latest 10 events"))
        assertTrue(report.contains("USB debugging reported off"))
        assertTrue(report.contains("37 apps read; 4 successful writes"))
        assertEquals(1, report.lines().count { it.startsWith("Start attempt:") })
    }

    @Test fun manyRestartsCannotEvictTheLastUnexplainedDeathAndCorruptLegacyDataCannotHideIt() {
        WatchEvidence.died(context, oldHelper)
        repeat(16) { WatchEvidence.hostFailure(context, java.util.UUID.randomUUID().toString(), "HANDSHAKE_TIMEOUT") }
        context.getSharedPreferences("watch-diagnostics", 0).edit().putInt("events", 42).commit()
        val report=WatchDiagnostics.report(context)
        assertEquals(12, report.lines().count { it.startsWith("Start attempt:") })
        assertTrue(report.contains("no helper exit reason received"))
    }

    @Test fun interruptedAttemptRetainsLastEnteredStageAndStorageFailureIsBestEffort() {
        WatchEvidence.entered(context, first, "RESIDENT_LAUNCH")
        assertTrue(WatchDiagnostics.report(context).contains("entered RESIDENT_LAUNCH | outcome not recorded"))
        val prefs=context.getSharedPreferences("watch-evidence",0)
        prefs.edit().putInt("starts", 1).commit()
        WatchEvidence.hostFailure(context, first, "RESIDENT_LAUNCH")
        WatchDiagnostics.watchWork(context, 8, 1)
        assertTrue(WatchDiagnostics.report(context).contains("8 apps read; 1 successful writes"))
    }

    @Test fun deviceManagedAndExternalStartsKeepTheirStageAndBoundedStopHistory() {
        WatchEvidence.entered(context,first,"WIRELESS_PREPARATION")
        WatchEvidence.hostFailure(context,first,"ADB_AUTHENTICATION_FAILED")
        WatchEvidence.helperFailure(context,second,"PROCESS_CALLBACK","sensitive info",true)
        WatchEvidence.died(context,oldHelper,first)
        repeat(17) { WatchEvidence.stopRequested(context,java.util.UUID.randomUUID().toString(),WatchNotification.Reason.STOPPED,"") }
        val lines=WatchEvidence.report(context).lines()
        assertEquals(12,lines.count { it.startsWith("Helper exit:") })
        assertTrue(lines.single { it.contains("active Binder died") }.contains("start #1"))
        assertTrue(lines.single { it.contains("ADB_AUTHENTICATION_FAILED") }.contains("entered WIRELESS_PREPARATION"))
        val external=lines.single { it.contains("PROCESS_CALLBACK") }
        assertTrue(external.contains("external launch")&&external.contains("OTHER"))
        assertFalse(external.contains("sensitive info"))
    }

    @Test fun admissionAndPreviousPauseSurviveLaterConnectionAndUnrelatedBlock() {
        WatchEvidence.blocked(context,"AUTO_RECOVERY_PAUSED",WatchRecoveryJob.Block(WatchRecoveryJob.Reason.HOUR,android.os.SystemClock.elapsedRealtime()+1000))
        WatchEvidence.admitted(context,first,WatchEvidence.Origin.VISIT,false,false)
        WatchEvidence.attached(context,first)
        WatchEvidence.blocked(context,"WIFI_DISCONNECTED")
        WatchEvidence.admitted(context,second,WatchEvidence.Origin.RECHECK,true,true)
        val report=WatchEvidence.report(context)
        assertTrue(report.contains("Recent automatic hold:") && report.contains("HOUR"))
        assertTrue(report.contains("VISIT direct | auto slot charged=false"))
        assertTrue(report.contains("RECHECK Shizuku | auto slot charged=true"))
        assertFalse(report.contains(first) || report.contains(second))
    }
    @Test fun automaticBlockKeepsLegacyTextAndNeverPrintsUnknownPersistedDetail() {
        WatchEvidence.blocked(context, "AUTO_RECOVERY_PAUSED")
        assertTrue(WatchEvidence.report(context).contains("AUTO_RECOVERY_PAUSED"))
        assertFalse(WatchEvidence.report(context).contains("minimum wait"))
        WatchEvidence.blocked(context, "AUTO_RECOVERY_PAUSED", WatchRecoveryJob.Block(WatchRecoveryJob.Reason.STORAGE))
        assertTrue(WatchEvidence.report(context).contains("Automatic start pause: STORAGE"))
        val prefs = context.getSharedPreferences("watch-evidence", 0)
        prefs.edit().putString("gateReason", "private data").putString("gateDelay", "unreadable").commit()
        val report = WatchEvidence.report(context)
        assertTrue(report.contains("AUTO_RECOVERY_PAUSED"))
        assertFalse(report.contains("private data"))
        assertFalse(report.contains("unreadable"))
        WatchEvidence.blocked(context, "USB_OFF")
        assertTrue(WatchEvidence.report(context).contains("USB_OFF"))
        assertFalse(WatchEvidence.report(context).contains("Automatic start pause"))
    }

    @Test fun obsoleteEligibilityCannotDisplaceAGenuinePauseOrReturnThroughOldHistory() {
        val prefs=context.getSharedPreferences("watch-evidence",0)
        val expired=WatchRecoveryJob.Block(WatchRecoveryJob.Reason.INELIGIBLE)
        WatchEvidence.blocked(context,"AUTO_RECOVERY_PAUSED",WatchRecoveryJob.Block(WatchRecoveryJob.Reason.DAY))
        val before=prefs.all
        WatchEvidence.blocked(context,"AUTO_RECOVERY_PAUSED",expired)
        assertEquals(before,prefs.all)
        val old=org.json.JSONArray(prefs.getString("pauses","[]"))
        old.put(org.json.JSONObject().put("when",1234).put("reason","INELIGIBLE"))
        prefs.edit().putString("gateReason","INELIGIBLE").putString("pauses",old.toString()).commit()
        val report=WatchEvidence.report(context)
        assertFalse(report,report.contains("INELIGIBLE") || report.contains("AUTO_RECOVERY_PAUSED"))
        assertTrue(report,report.contains("Recent automatic hold:") && report.contains("DAY"))
    }

    @Test fun oldSamplesAndExactClockTimesAreNotSharedEvenWhenOtherReportsHaveMatchingEvents() {
        val prefs=context.getSharedPreferences("watch-evidence",0)
        val at=1_700_000_000_000L
        val row=org.json.JSONObject().put("id",first).put("at",at).put("sampleAt",at)
            .put("interactive",true).put("wifi",true).put("attached",true).put("linkedAt",at)
        val saved=org.json.JSONArray().put(row).toString()
        prefs.edit().putString("starts",saved).putString("exits",saved).commit()
        WatchEvidence.blocked(context,"AUTO_RECOVERY_PAUSED",WatchRecoveryJob.Block(WatchRecoveryJob.Reason.HOUR))
        WatchDiagnostics.record(context, WatchDiagnostics.Event.ATTACH_NEW)
        WatchDiagnostics.watchWork(context,checked=3,rewritten=1)
        val text=WatchDiagnostics.report(context)
        assertTrue(text,text.contains("Binder linked") && text.contains("Helper exit:") && text.contains("HOUR"))
        for (item in listOf("interactive=", "Wi-Fi=", "sampleAt", "times UTC", at.toString(),first))
            assertFalse(text,text.contains(item))
        assertFalse(text,Regex("""\d{4}-\d{2}-\d{2}T\d{2}:""").containsMatchIn(text))
    }

    @Test fun pauseHistoryIsBoundedAndRepeatedDecisionsCoalesce() {
        val prefs=context.getSharedPreferences("watch-evidence",0)
        for(reason in listOf("SPACING","DAY","HOUR","EPISODE","STORAGE")) repeat(2) {
            WatchEvidence.blocked(context,"AUTO_RECOVERY_PAUSED",WatchRecoveryJob.Block(WatchRecoveryJob.Reason.valueOf(reason)))
        }
        val entries=org.json.JSONArray(prefs.getString("pauses","[]"))
        assertEquals(4,entries.length())
        assertEquals("DAY",entries.getJSONObject(0).getString("reason"))
        assertEquals(prefs.getString("gateReason",null),entries.getJSONObject(3).getString("reason"))
        assertEquals(prefs.getLong("gateAt",-1),entries.getJSONObject(3).getLong("when"))
    }

    @Test fun diagnosticAgesAreCoarseAndInvalidClocksRevealNoDates() {
        val now=1_800_000_000_000L
        assertEquals("unknown time",WatchDiagnostics.age(Long.MIN_VALUE,now))
        assertEquals("unknown time",WatchDiagnostics.age(now+1,now))
        assertEquals("under 1 min ago",WatchDiagnostics.age(now-59_999L,now))
        assertEquals("1-4 min ago",WatchDiagnostics.age(now-60_000L,now))
        assertEquals("at least 1 day ago",WatchDiagnostics.age(now-86_400_000L,now))
    }

    @Test fun delaysStillDistinguishEventsInTheSameAgeBucketWithoutGivingClockTimes() {
        val at=1_700_000_000_000L
        val start=org.json.JSONObject().put("id",first).put("at",at).put("attached",true)
            .put("linkedAt",at+12_800).put("INITIAL_REPLY",at+13_500)
            .put("FIRST_HEARTBEAT",at+61_050).put("TARGET_REPLY",at-1)
        val exit=org.json.JSONObject().put("id",second).put("at",at+7_200_000)
            .put("launch",first).put("died",true)
        context.getSharedPreferences("watch-evidence",0).edit()
            .putString("starts",org.json.JSONArray().put(start).toString())
            .putString("exits",org.json.JSONArray().put(exit).toString()).commit()
        val text=WatchEvidence.report(context)
        assertTrue(text,text.contains("Binder linked +12 s") && text.contains("INITIAL_REPLY +13 s"))
        assertTrue(text,text.contains("FIRST_HEARTBEAT +1 min") && text.contains("start #1 +120 min"))
        assertFalse(text,text.contains("TARGET_REPLY +") || text.contains("2023-") || text.contains(at.toString()))
        assertFalse(text,text.contains(first) || text.contains(second))
    }

    @Test fun obsoletePausesCannotEvictTheLastGenuineHoldDuringAnUpgrade() {
        val prefs=context.getSharedPreferences("watch-evidence",0)
        val entries=org.json.JSONArray()
        for (reason in listOf("DAY","INELIGIBLE","INELIGIBLE","INELIGIBLE")) {
            entries.put(org.json.JSONObject().put("when",1000L).put("reason",reason))
        }
        prefs.edit().putString("pauses",entries.toString()).commit()
        WatchEvidence.blocked(context,"AUTO_RECOVERY_PAUSED",WatchRecoveryJob.Block(WatchRecoveryJob.Reason.HOUR))
        val after=org.json.JSONArray(prefs.getString("pauses","[]"))
        assertEquals(2,after.length())
        assertEquals("DAY",after.getJSONObject(0).getString("reason"))
        assertEquals("HOUR",after.getJSONObject(1).getString("reason"))
        val report=WatchEvidence.report(context)
        assertTrue(report,report.contains("DAY") && report.contains("HOUR"))
        assertFalse(report,report.contains("INELIGIBLE"))
    }
}
