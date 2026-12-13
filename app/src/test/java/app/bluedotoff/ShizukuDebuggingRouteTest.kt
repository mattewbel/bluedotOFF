package app.bluedotoff

import android.app.Application
import android.app.job.JobScheduler
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.bluedotoff.adb.PcStart
import app.bluedotoff.adb.ShizukuStart
import app.bluedotoff.adb.WatchClient
import app.bluedotoff.adb.WirelessControls
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=Application::class)
class ShizukuDebuggingRouteTest {
    private val c get() = ApplicationProvider.getApplicationContext<Application>()
    private val scheduler get() = c.getSystemService(JobScheduler::class.java)
    private fun settings(usb: Int, wireless: Int) {
        Settings.Global.putInt(c.contentResolver, Settings.Global.ADB_ENABLED, usb)
        Settings.Global.putInt(c.contentResolver, "adb_wifi_enabled", wireless)
    }

    @Before fun prepare() {
        ShizukuStart.permissionResult(c, true)
        WatchSafetyNetJob.cancel(c)
        WatchRecoveryJob.cancel(c)
        scheduler.cancelAll()
        c.getSharedPreferences("ui-state", 0).edit().clear().commit()
        ShizukuStart.choose(c, false)
        PcStart.choose(c, false)
        BackgroundWatch.set(c, false)
        WirelessControls(c).setConsent(false)
        shadowOf(c).grantPermissions(WirelessControls.PERMISSION)
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 7)
        settings(1, 0)
    }

    @After fun cleanup() {
        WatchSafetyNetJob.cancel(c)
        WatchRecoveryJob.cancel(c)
        scheduler.cancelAll()
        BackgroundWatch.set(c, false)
        WirelessControls(c).setConsent(false)
        ShizukuStart.choose(c, false)
        ShizukuStart.permissionResult(c, true)
        PcStart.choose(c, false)
        c.getSharedPreferences("ui-state", 0).edit().clear().commit()
    }

    @Test fun combineDebuggingUsesUsbAloneForOrdinaryModeAndEitherKnownOnForShizuku() {
        val states = WatchClient.UsbState.values().toList()
        for (usb in states) for (wireless in states) {
            assertEquals("ordinary route must use raw USB=$usb regardless of wireless=$wireless",
                usb, WatchClient.combineDebugging(usb, wireless, shizuku = false))
            val expected = when {
                usb == WatchClient.UsbState.ON || wireless == WatchClient.UsbState.ON -> WatchClient.UsbState.ON
                usb == WatchClient.UsbState.OFF && wireless == WatchClient.UsbState.OFF -> WatchClient.UsbState.OFF
                else -> WatchClient.UsbState.UNKNOWN
            }
            assertEquals("Shizuku USB=$usb wireless=$wireless", expected,
                WatchClient.combineDebugging(usb, wireless, shizuku = true))
        }
    }

    @Test fun actualSettingsAndModeSwitchKeepRawUsbAndReportRouteSpecificStopReasons() {
        settings(0, 1)
        ShizukuStart.choose(c, false)
        assertEquals(WatchClient.UsbState.OFF, WatchClient.usbState(c))
        assertFalse("raw USB helper stays USB-only", WatchClient.usbEnabled(c))
        assertTrue(WatchClient.wirelessDebuggingEnabled(c))
        assertEquals(WatchClient.UsbState.OFF, WatchClient.transportState(c))
        assertFalse(WatchClient.transportEnabled(c))
        assertEquals(WatchNotification.Reason.USB_DEBUGGING_OFF, WatchClient.transportStopReason(c))

        ShizukuStart.choose(c, true)
        assertEquals(WatchClient.UsbState.OFF, WatchClient.usbState(c))
        assertFalse(WatchClient.usbEnabled(c))
        assertEquals(WatchClient.UsbState.ON, WatchClient.transportState(c))
        assertTrue(WatchClient.transportEnabled(c))
        assertEquals(WatchNotification.Reason.STOPPED, WatchClient.transportStopReason(c))

        settings(0, 0)
        assertEquals(WatchClient.UsbState.OFF, WatchClient.transportState(c))
        assertEquals(WatchNotification.Reason.DEBUGGING_OFF, WatchClient.transportStopReason(c))

        settings(-1, -1)
        assertEquals(WatchClient.UsbState.UNKNOWN, WatchClient.usbState(c))
        assertFalse(WatchClient.usbEnabled(c))
        assertEquals(WatchClient.UsbState.UNKNOWN, WatchClient.transportState(c))
        assertFalse(WatchClient.transportEnabled(c))
        assertEquals(WatchNotification.Reason.DEBUGGING_STATE_UNKNOWN, WatchClient.transportStopReason(c))

        settings(1, -1)
        assertEquals(WatchClient.UsbState.ON, WatchClient.transportState(c))
        assertTrue(WatchClient.transportEnabled(c))
    }

    @Test fun restartAndDeathRecoveryGatesFollowCombinedTransportAndStillRefuseUnknownStarts() {
        BackgroundWatch.set(c, true)
        c.getSharedPreferences("ui-state", 0).edit().putBoolean("autoReapply", true).commit()
        ShizukuStart.choose(c, true)

        settings(0, 1)
        assertEquals("shizuku", WatchRecoveryJob.mode(c))
        assertTrue("wireless debugging can carry Shizuku mode with USB off", RestartRecoveryJob.eligible(c))
        assertTrue(WatchRecoveryJob.canAutomaticStart(c))
        RestartRecoveryJob.schedule(c)
        assertNull("Shizuku recovery does not wait for Wi-Fi", scheduler.getPendingJob(RestartRecoveryJob.ID)?.requiredNetwork)

        settings(-1, 1)
        assertEquals(WatchClient.UsbState.ON, WatchClient.transportState(c))
        assertTrue(RestartRecoveryJob.eligible(c))
        assertTrue(WatchRecoveryJob.canAutomaticStart(c))

        settings(-1, -1)
        assertEquals("unknown is retained as a route but cannot authorize a start", "shizuku", WatchRecoveryJob.mode(c))
        assertFalse(RestartRecoveryJob.eligible(c))
        assertFalse(WatchRecoveryJob.canAutomaticStart(c))
        assertFalse(WatchRecoveryJob.admitAutomaticStart(c))
        assertFalse(c.getSharedPreferences("watch-recovery", 0).contains("starts"))

        settings(0, 0)
        assertNull(WatchRecoveryJob.mode(c))
        assertFalse(RestartRecoveryJob.eligible(c))
        assertFalse(WatchRecoveryJob.canAutomaticStart(c))

        settings(0, 1)
        ShizukuStart.choose(c, false)
        WirelessControls(c).setConsent(true)
        assertFalse("ordinary mode does not treat wireless debugging as its transport", WatchClient.transportEnabled(c))
        assertNull(WatchRecoveryJob.mode(c))
        assertFalse(RestartRecoveryJob.eligible(c))

        settings(1, 0)
        assertEquals(WatchClient.UsbState.ON, WatchClient.transportState(c))
        assertEquals("wireless", WatchRecoveryJob.mode(c))
        assertTrue(RestartRecoveryJob.eligible(c))
        c.getSharedPreferences("ui-state", 0).edit().putBoolean("autoReapply", false).commit()
        assertFalse("auto-reapply remains an independent restart gate", RestartRecoveryJob.eligible(c))
    }

    @Test fun safetyNetAttachmentRequiresKnownOnTransportAndUsesNoWifiInShizukuMode() {
        BackgroundWatch.set(c, true)
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 7)
        ShizukuStart.choose(c, true)

        settings(-1, -1)
        WatchSafetyNetJob.attached(c)
        assertNull("UNKNOWN cannot arm a new safety-net run", WatchSafetyNetJob.arm(c))
        assertNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))

        settings(0, 1)
        WatchSafetyNetJob.attached(c)
        val saved = requireNotNull(WatchSafetyNetJob.arm(c))
        assertEquals("shizuku", saved.mode)
        assertTrue(WatchSafetyNetJob.wanted(c, saved.token))
        val job = requireNotNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
        assertNull("Shizuku safety-net checks are not Wi-Fi jobs", job.requiredNetwork)

        settings(0, 0)
        assertFalse("settings changing to both OFF invalidates the saved route", WatchSafetyNetJob.wanted(c, saved.token))
        WatchSafetyNetJob.resume(c)
        assertNull(WatchSafetyNetJob.arm(c))
        assertNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
    }

    @Test fun explicitShizukuDenialBlocksThatRouteAndGrantOrOrdinaryModeRestoresEligibility() {
        BackgroundWatch.set(c, true)
        c.getSharedPreferences("ui-state", 0).edit().putBoolean("autoReapply", true).commit()
        settings(0, 1)
        ShizukuStart.choose(c, true)
        assertFalse(ShizukuStart.accessBlocked(c))
        assertTrue(RestartRecoveryJob.eligible(c))

        ShizukuStart.permissionResult(c, false)
        assertTrue(ShizukuStart.accessBlocked(c))
        assertNull(WatchRecoveryJob.mode(c))
        assertFalse(RestartRecoveryJob.eligible(c))
        assertFalse(WatchRecoveryJob.canAutomaticStart(c))

        ShizukuStart.permissionResult(c, true)
        assertFalse(ShizukuStart.accessBlocked(c))
        assertEquals("shizuku", WatchRecoveryJob.mode(c))
        assertTrue(RestartRecoveryJob.eligible(c))

        ShizukuStart.permissionResult(c, false)
        ShizukuStart.choose(c, false)
        WirelessControls(c).setConsent(true)
        settings(1, 0)
        assertFalse("a denial only blocks the selected Shizuku route", ShizukuStart.accessBlocked(c))
        assertEquals("wireless", WatchRecoveryJob.mode(c))
        assertTrue(RestartRecoveryJob.eligible(c))
    }
}
