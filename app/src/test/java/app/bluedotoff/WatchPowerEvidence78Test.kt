package app.bluedotoff

import android.app.Application
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder
import org.robolectric.shadows.ShadowSystemClock
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WatchPowerEvidence78Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = context.getSharedPreferences("watch-power-evidence", Context.MODE_PRIVATE)

    @Before fun clear() {
        prefs.edit().clear().commit()
        WatchPowerEvidence.beginSession(context)
    }

    private fun sample(at: Long, value: String) = WatchPowerEvidence.PowerSample(at, value, "no", "no", "yes")

    @Test fun frameworkReadingsAndOnlyOwnMainProcessExitsReachTheReport() {
        val power=shadowOf(context.getSystemService(PowerManager::class.java))
        power.setIsPowerSaveMode(true)
        power.setIsDeviceIdleMode(false)
        power.setIgnoringBatteryOptimizations(context.packageName,true)
        val manager=shadowOf(context.getSystemService(ActivityManager::class.java))
        manager.setBackgroundRestricted(true)
        val uid=android.os.Process.myUid()
        fun exit(process:String,realUid:Int,reason:Int,at:Long) {
            manager.addApplicationExitInfo(ApplicationExitInfoBuilder.newBuilder().setProcessName(process)
                .setRealUid(realUid).setPackageUid(uid).setReason(reason).setTimestamp(at)
                .setDescription("sensitive example").build())
        }
        exit(context.packageName,uid,ApplicationExitInfo.REASON_LOW_MEMORY,1_000)
        exit(context.packageName+":other",uid,ApplicationExitInfo.REASON_CRASH_NATIVE,2_000)
        exit(context.packageName,uid+1,ApplicationExitInfo.REASON_ANR,3_000)
        WatchPowerEvidence.sample(context,WatchPowerEvidence.reserveContact()!!)
        WatchPowerEvidence.died(context)
        val report=WatchPowerEvidence.report(context)
        assertTrue(report.contains("power save yes, device idle no, background restricted yes, battery-optimization exempt yes"))
        assertTrue(report.contains("1970-01-01T00:00:01Z: low memory"))
        for(secret in listOf(context.packageName,"sensitive example","native crash","ANR"))assertFalse(report.contains(secret))
    }

    @Test fun disconnectFreezesContactAndPowerSnapshotAcrossNextSession() {
        val ticket = WatchPowerEvidence.reserveContact()!!
        WatchPowerEvidence.accept(context, ticket, sample(100, "yes"))
        WatchPowerEvidence.died(context)
        val frozen = prefs.getString("disconnect", null)
        WatchPowerEvidence.beginSession(context)
        val next = WatchPowerEvidence.reserveContact()!!
        WatchPowerEvidence.accept(context, next, sample(200, "no"))

        assertEquals(frozen, prefs.getString("disconnect", null))
        val text = WatchPowerEvidence.report(context)
        assertTrue(text.contains("Latest confirmed authenticated contact at"))
        assertTrue(text.contains("Contact before latest observed disconnect at"))
        assertTrue(text.contains("sampled at"))
    }

    @Test fun busySamplerPreservesInFlightResultAndNextAvailableContactCanSample() {
        val first=WatchPowerEvidence.reserveContact()!!
        ShadowSystemClock.advanceBy(62, TimeUnit.SECONDS)
        assertNull(WatchPowerEvidence.reserveContact(sampleAvailable=false))
        WatchPowerEvidence.accept(context,first,sample(100,"yes"))
        assertTrue(WatchPowerEvidence.report(context).contains("power save yes"))
        assertNotNull(WatchPowerEvidence.reserveContact())
    }

    @Test fun storedCheckpointIsLabelledSeparatelyFromAnObservedDisconnect() {
        WatchPowerEvidence.died(context)
        prefs.edit().putString("current","{\"contactAt\":1000}").commit()
        val text=WatchPowerEvidence.report(context)
        assertTrue(text.contains("Last saved authenticated contact checkpoint (may lag) at 1970-01-01T00:00:01Z"))
        assertFalse(text.contains("Latest confirmed authenticated contact at 1970-01-01T00:00:01Z"))
        assertTrue(text.contains("Last authenticated helper disconnect observed at"))
    }

    @Test fun delayedOlderSampleCannotOverwriteNewerSameSessionSample() {
        val delayed = WatchPowerEvidence.reserveContact()!!
        ShadowSystemClock.advanceBy(61, TimeUnit.SECONDS)
        val newer = WatchPowerEvidence.reserveContact()!!
        WatchPowerEvidence.accept(context, newer, sample(300, "new"))
        WatchPowerEvidence.accept(context, delayed, sample(100, "old"))

        val text = WatchPowerEvidence.report(context)
        assertTrue(text.contains("sampled at 1970-01-01T00:00:00.300Z: power save new"))
        assertFalse(text.contains("sampled at 1970-01-01T00:00:00.100Z"))
    }

    @Test fun unchangedPowerStillAdvancesExactContactTimeWithoutAnotherSample() {
        val first = WatchPowerEvidence.reserveContact()!!
        WatchPowerEvidence.accept(context, first, sample(100, "same"))
        val before = WatchPowerEvidence.report(context).lines().first { it.startsWith("Latest confirmed authenticated contact") }
        ShadowSystemClock.advanceBy(2, TimeUnit.SECONDS)
        assertNull(WatchPowerEvidence.reserveContact())

        val text = WatchPowerEvidence.report(context)
        assertTrue(text.contains("Latest confirmed authenticated contact at"))
        val after = text.lines().first { it.startsWith("Latest confirmed authenticated contact") }
        assertNotEquals(before, after)
        assertTrue(text.contains("sampled at 1970-01-01T00:00:00.100Z: power save same"))
    }

    @Test fun newSessionWithoutContactDoesNotReusePreviousOwnersSnapshot() {
        val ticket = WatchPowerEvidence.reserveContact()!!
        WatchPowerEvidence.accept(context, ticket, sample(100, "old"))
        WatchPowerEvidence.died(context)
        WatchPowerEvidence.beginSession(context)

        val text = WatchPowerEvidence.report(context)
        assertTrue(text.contains("Latest confirmed authenticated contact: unknown"))
        assertFalse(text.contains("Latest confirmed authenticated contact at "))
    }

    @Test fun unknownAndPrivacySafeExitReporting() {
        val text = WatchPowerEvidence.report(context)
        assertTrue(text.contains("Latest confirmed authenticated contact: unknown"))
        assertTrue(text.contains("Contact before latest observed disconnect: unknown"))
        assertTrue(text.contains("not proof of Samsung sleep-list membership"))
        assertTrue(text.contains("unavailable or no records"))
        assertFalse(text.contains(context.packageName))
        assertFalse(text.contains("PID"))
        assertFalse(text.contains("trace"))
        assertTrue(WatchPowerEvidence.belongsToMainAppExit(1001, 1001, context.packageName, context.packageName))
        assertFalse(WatchPowerEvidence.belongsToMainAppExit(1002, 1001, context.packageName, context.packageName))
        assertFalse(WatchPowerEvidence.belongsToMainAppExit(1001, 1001, "${context.packageName}:remote", context.packageName))
        assertEquals("other", WatchPowerEvidence.safeExitReason(Int.MIN_VALUE))
        assertNotNull(WatchPowerEvidence.safeExitReason(ApplicationExitInfo.REASON_CRASH))
    }

    @Test fun deathInvalidatesOutstandingTicketAndFlushesNoUnknownPlaceholder() {
        val ticket = WatchPowerEvidence.reserveContact()!!
        WatchPowerEvidence.died(context)
        WatchPowerEvidence.accept(context, ticket, sample(100, "stale"))
        val text = WatchPowerEvidence.report(context)
        assertTrue(text.contains("Contact before latest observed disconnect at"))
        assertTrue(text.contains("power state: unknown (no sample in this session)"))
        assertFalse(text.contains("unknown at unknown"))
        assertFalse(text.contains("stale"))
    }

    @Test fun deathBeforeFirstSamplePreservesKnownContactAndUnknownPower() {
        WatchPowerEvidence.reserveContact()!!
        WatchPowerEvidence.died(context)
        val text = WatchPowerEvidence.report(context)
        assertTrue(text.contains("Contact before latest observed disconnect at"))
        assertTrue(text.contains("power state: unknown (no sample in this session)"))
        assertFalse(text.contains("Contact before latest observed disconnect: unknown"))
    }
}
