package app.bluedotoff

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.bluedotoff.adb.AndroidSetupRuntime
import app.bluedotoff.adb.PcStart
import app.bluedotoff.adb.ShizukuStart
import app.bluedotoff.adb.WatchClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 1.3.6 (issue #10): Shizuku mode is PC start with Shizuku as the starter; it never uses Wi-Fi or wireless debugging,
 *  only tells the user what Shizuku needs (owner 2026-11-29), and its restart runs are counted (Gemini review). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class ShizukuModeTest {
    private val c get()=ApplicationProvider.getApplicationContext<Application>()
    @After fun reset(){ForegroundState.stopped();BackgroundWatch.set(c,false);c.getSharedPreferences("ui-state",0).edit().clear().commit()}
    private fun installShizuku()=shadowOf(c.packageManager).installPackage(PackageInfo().apply{packageName=ShizukuStart.PACKAGE;applicationInfo=ApplicationInfo().apply{packageName=ShizukuStart.PACKAGE}})

    /** 1.3.7 review: a silent helper in Shizuku mode is not fixed with Wi-Fi or a PC, so the guidance names Shizuku. */
    @Test fun theUnresponsiveGuidanceFollowsTheMode(){
        assertEquals(WatchClient.UNRESPONSIVE,WatchClient.unresponsive(null))
        assertEquals(WatchClient.UNRESPONSIVE,WatchClient.unresponsive(c))
        ShizukuStart.choose(c,true)
        assertEquals(WatchClient.UNRESPONSIVE_SHIZUKU,WatchClient.unresponsive(c))
        assertEquals(WatchClient.UNRESPONSIVE_SHIZUKU,app.bluedotoff.adb.UnresponsiveHelperException(WatchClient.unresponsive(c)).message)
        assertEquals(WatchClient.UNRESPONSIVE,app.bluedotoff.adb.UnresponsiveHelperException().message)
    }
    @Test fun choosingShizukuIsPcStartAndTheOfferIsAskedOnce(){
        assertFalse("Not offered without Shizuku",AndroidSetupRuntime(c).shizukuOffer)
        installShizuku()
        assertEquals(ShizukuStart.State.OFF,ShizukuStart.state(c))
        assertTrue(AndroidSetupRuntime(c).shizukuOffer)
        AndroidSetupRuntime(c).chooseShizuku(false)
        assertFalse("A no is not asked again",AndroidSetupRuntime(c).shizukuOffer);assertFalse(PcStart.chosen(c));assertFalse(ShizukuStart.chosen(c))
        ShizukuStart.choose(c,true)
        assertTrue(PcStart.chosen(c));assertTrue(AndroidSetupRuntime(c).shizuku);assertFalse(AndroidSetupRuntime(c).shizukuOffer)
        assertFalse("Wireless setup is the standalone way",AndroidSetupRuntime(c,true).shizuku)
        ShizukuStart.choose(c,false)
        assertFalse(PcStart.chosen(c));assertFalse(ShizukuStart.chosen(c))
        // Gemini review: a PC choice (e.g. during the switch back) ends Shizuku mode instead of reopening its step.
        ShizukuStart.choose(c,true);PcStart.choose(c,true)
        assertTrue(PcStart.chosen(c));assertFalse(ShizukuStart.chosen(c))
    }
    /** Gemini review: a user paired before must not get wireless debugging turned on by an automatic re-apply or a Home
     *  read in Shizuku mode; only setup's switch back to the standalone connection may connect. */
    @Test fun shizukuModeNeverOpensItsOwnWirelessConnection(){
        ShizukuStart.choose(c,true)
        val error=assertThrows(IllegalStateException::class.java){app.bluedotoff.adb.WirelessWork.runBatch(c,true){}}
        assertEquals(app.bluedotoff.adb.WirelessWork.SHIZUKU_DOWN,error.message)
        assertThrows(IllegalStateException::class.java){app.bluedotoff.adb.WirelessWork.run(c,true,forceWireless=true){}}.let{assertEquals(app.bluedotoff.adb.WirelessWork.SHIZUKU_DOWN,it.message)}
        assertEquals(0,Settings.Global.getInt(c.contentResolver,"adb_wifi_enabled",0))
    }
    @Test fun shizukuModeStartsOnlyThroughShizukuAndSaysWhatItNeeds(){
        Settings.Global.putInt(c.contentResolver,Settings.Global.ADB_ENABLED,1);BackgroundWatch.set(c,true);ForegroundState.started()
        ShizukuStart.choose(c,true)
        assertFalse(WatchClient.ensureStarted(c,true))
        val report=WatchDiagnostics.report(c)
        // Not WIFI_DISCONNECTED: the wireless way is never tried in Shizuku mode.
        assertTrue(report,report.contains("SHIZUKU_MISSING"));assertFalse(report.contains("WIFI_DISCONNECTED"));assertFalse(report.contains("Start attempt:"))
    }
    @Test fun restartRecoveryNeedsNoWifiInShizukuModeAndCountsEveryRun(){
        Settings.Global.putInt(c.contentResolver,Settings.Global.ADB_ENABLED,1);BackgroundWatch.set(c,true)
        assertFalse("Standalone without automatic management",RestartRecoveryJob.eligible(c))
        ShizukuStart.choose(c,true)
        assertTrue(RestartRecoveryJob.eligible(c))
        assertTrue(RestartRecoveryJob.countsAsTry(stopped=false,shizuku=true,wifi=false))
        assertFalse(RestartRecoveryJob.countsAsTry(stopped=false,shizuku=false,wifi=false))
        assertTrue(RestartRecoveryJob.countsAsTry(stopped=false,shizuku=false,wifi=true))
        assertFalse(RestartRecoveryJob.countsAsTry(stopped=true,shizuku=true,wifi=true))
        // The count survives a stop and a retry, and is cleared once the recovery ends (done or out of tries).
        assertEquals(2,RestartRecoveryJob.storedTries(stopped=true,again=false,tries=2))
        assertEquals(2,RestartRecoveryJob.storedTries(stopped=false,again=true,tries=2))
        assertEquals(0,RestartRecoveryJob.storedTries(stopped=false,again=false,tries=3))
    }
    @Test fun noticesAndGuideTalkAboutShizukuNotPcOrWifi(){
        for(usb in listOf(true,false))WatchNotification.advice(usb,true,pcOnly=true,shizuku=true).let{assertTrue(it.contains("Shizuku"));assertFalse(it.contains("PC"));assertFalse(it.contains("Wi-Fi"))}
        assertTrue(UsageGuide.caption(true,true).contains("Shizuku"))
        UsageGuide.items(true,true).forEach{(_,a)->assertTrue(a,a.contains("Shizuku"));assertFalse(a.contains("PC"))}
    }
}
