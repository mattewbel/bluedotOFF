package app.bluedotoff

import android.app.Application
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.bluedotoff.adb.LocalAdbSetupActivity
import app.bluedotoff.adb.ShizukuStart
import app.bluedotoff.adb.WirelessControls
import app.bluedotoff.adb.WirelessWork
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Cleanup policy tests seeded at the persisted boundary of an earlier direct lease.
 * No ADB transport is needed for the delayed release path. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class WirelessTransitionTest {
    private val c get()=ApplicationProvider.getApplicationContext<Application>()
    private val controls get()=WirelessControls(c)
    private val prefs get()=c.getSharedPreferences("wireless-management",0)

    private fun priorLease() {
        while(ForegroundState.active) ForegroundState.stopped()
        c.getSharedPreferences("ui-state",0).edit().clear().commit()
        prefs.edit().clear().commit()
        Settings.Global.putInt(c.contentResolver,Settings.Global.ADB_ENABLED,0)
        Settings.Global.putInt(c.contentResolver,"adb_wifi_enabled",1)
        shadowOf(c).grantPermissions(WirelessControls.PERMISSION)
        controls.setConsent(true)
        prefs.edit().putBoolean("heldOn",true).commit()
        assertTrue(WirelessWork.held(c))
    }

    @After fun cleanup() {
        prefs.edit().clear().commit()
        c.getSharedPreferences("ui-state",0).edit().clear().commit()
        while(ForegroundState.active) ForegroundState.stopped()
    }

    @Test fun ordinaryHiddenDirectReleaseStillTurnsOffWireless() {
        priorLease()
        WirelessWork.releaseIfHidden(c)
        assertFalse(controls.wireless)
        assertFalse(WirelessWork.held(c))
    }

    @Test fun switchThenLeaveAndLateReleaseKeepsWirelessOnlyTransport() {
        priorLease()
        ForegroundState.started()
        LocalAdbSetupActivity.beginShizukuSwitch(c)
        assertTrue(ShizukuStart.chosen(c))
        ForegroundState.stopped()
        repeat(2) {
            WirelessWork.releaseIfHidden(c)
            assertTrue("Shizuku may depend on wireless debugging",controls.wireless)
        }
    }

    @Test fun cancelledSwitchDoesNotLetOldReleaseTurnOffManuallyRetainedWireless() {
        priorLease()
        ForegroundState.started()
        LocalAdbSetupActivity.beginShizukuSwitch(c)
        ShizukuStart.choose(c,false)
        // A user has explicitly retained wireless debugging after the switch.
        Settings.Global.putInt(c.contentResolver,"adb_wifi_enabled",0)
        Settings.Global.putInt(c.contentResolver,"adb_wifi_enabled",1)
        ForegroundState.stopped()
        WirelessWork.releaseIfHidden(c)
        assertTrue(controls.wireless)
    }

    @Test fun permissionLossThenRestorationDoesNotApplyStaleCleanupToUserConnection() {
        priorLease()
        shadowOf(c).denyPermissions(WirelessControls.PERMISSION)
        WirelessWork.releaseIfHidden(c)
        assertTrue(controls.wireless)
        assertFalse("A retired request cannot start writing again",WirelessWork.held(c))
        assertTrue("A failed cleanup must remain visible for review",WirelessWork.needsReview(c))
        // Observe the user's OFF while permission is still missing.
        Settings.Global.putInt(c.contentResolver,"adb_wifi_enabled",0)
        WirelessWork.releaseIfHidden(c)
        assertFalse(WirelessWork.needsReview(c))
        Settings.Global.putInt(c.contentResolver,"adb_wifi_enabled",1)
        shadowOf(c).grantPermissions(WirelessControls.PERMISSION)
        WirelessWork.releaseIfHidden(c)
        assertTrue(controls.wireless)
    }

    @Test fun permissionRestoredWithoutObservedOffCannotReviveRetiredWrite(){
        priorLease()
        shadowOf(c).denyPermissions(WirelessControls.PERMISSION)
        WirelessWork.releaseIfHidden(c)
        shadowOf(c).grantPermissions(WirelessControls.PERMISSION)
        WirelessWork.releaseIfHidden(c)
        assertTrue(controls.wireless)
        assertTrue(WirelessWork.takeReview(c))
        assertFalse(WirelessWork.takeReview(c))
    }
    @Test fun unreadableWirelessDoesNotMeanOff(){
        priorLease()
        Settings.Global.putInt(c.contentResolver,"adb_wifi_enabled",-1)
        WirelessWork.releaseIfHidden(c)
        assertEquals(-1,Settings.Global.getInt(c.contentResolver,"adb_wifi_enabled",0))
        assertTrue(WirelessWork.needsReview(c))
        assertFalse(WirelessWork.held(c))
    }
    @Test @Config(shadows=[RefusedWirelessSettings::class])
    fun refusedOffIsNeverRecordedAsSuccessOrRetriedLater(){
        RefusedWirelessSettings.acceptEnable=true
        priorLease()
        RefusedWirelessSettings.rejectDisable=true
        try{WirelessWork.releaseIfHidden(c)}finally{RefusedWirelessSettings.rejectDisable=false}
        assertTrue(controls.wireless)
        assertTrue(WirelessWork.needsReview(c))
        assertFalse(WirelessWork.held(c))
        WirelessWork.releaseIfHidden(c)
        assertTrue(controls.wireless)
    }
    @Test fun consentWithdrawalCancelsOldReleaseEvenIfReenabled(){
        priorLease()
        controls.setConsent(false);controls.setConsent(true)
        WirelessWork.releaseIfHidden(c)
        assertTrue(controls.wireless)
        assertFalse(WirelessWork.held(c))
    }
    @Test fun upgradeWithOldMarkerAndShizukuPreservesEachUsbState(){
        for(usb in listOf(1,0,-1)){
            priorLease()
            Settings.Global.putInt(c.contentResolver,Settings.Global.ADB_ENABLED,usb)
            c.getSharedPreferences("ui-state",0).edit().putBoolean("shizukuStart",true).putBoolean("pcStart",true).commit()
            WirelessWork.releaseIfHidden(c)
            assertTrue(controls.wireless)
            assertFalse(WirelessWork.held(c))
        }
    }
    @Test fun confirmedSwitchBackResumesNormalCleanupOnlyWhenLeaving(){
        priorLease()
        ForegroundState.started()
        ShizukuStart.choose(c,true)
        WirelessWork.changeRoute(c,confirmedDirect=true){
            c.getSharedPreferences("ui-state",0).edit().putBoolean("pcStart",false).putBoolean("shizukuStart",false).commit()
        }
        WirelessWork.releaseIfHidden(c)
        assertTrue(controls.wireless)
        assertTrue(WirelessWork.held(c))
        ForegroundState.stopped()
        WirelessWork.releaseIfHidden(c)
        assertFalse(controls.wireless)
        assertFalse(WirelessWork.needsReview(c))
    }

    @Test fun noOwnedLeaseLeavesUserWirelessOnInDirectMode() {
        priorLease()
        prefs.edit().putBoolean("heldOn",false).commit()
        assertFalse(ShizukuStart.chosen(c))
        WirelessWork.releaseIfHidden(c)
        assertTrue(controls.wireless)
    }
}
