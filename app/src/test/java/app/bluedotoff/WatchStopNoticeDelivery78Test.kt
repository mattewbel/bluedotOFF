package app.bluedotoff

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=Application::class)
class WatchStopNoticeDelivery78Test {
    private val c get()=RuntimeEnvironment.getApplication()
    private val prefs get()=c.getSharedPreferences("ui-state",0)
    private val manager get()=c.getSystemService(NotificationManager::class.java)
    private fun active()=manager.activeNotifications.any{it.id==4201}

    @After fun clean() {
        manager.cancel(4201)
        prefs.edit().clear().commit()
    }

    @Test fun deniedFirstAttemptCanRetryAndAcceptedNoticeDoesNotReplayAfterDismissal() {
        BackgroundWatch.set(c,true)
        shadowOf(c).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        WatchNotification.stopped(c,WatchNotification.Reason.STOPPED)
        assertFalse(active())
        assertTrue(WatchNotification.noticeWasBlockedForCurrentStop(c))
        assertTrue(WatchNotification.lastStopNoticeOutcome(c)!!.contains("denied"))

        shadowOf(c).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        WatchNotification.stopped(c,WatchNotification.Reason.STOPPED)
        assertTrue(active())
        assertFalse(WatchNotification.noticeWasBlockedForCurrentStop(c))
        assertTrue(WatchNotification.lastStopNoticeOutcome(c)!!.contains("post accepted"))

        manager.cancel(4201) // user dismissed the notice
        WatchNotification.stopped(c,WatchNotification.Reason.STOPPED)
        assertFalse("repeated signal must not restore a dismissed notice",active())
    }

    @Test fun legacyStopMarkerIsSuppressedAndRecoveryKeepsDiagnosticButClearsCurrentBlock() {
        BackgroundWatch.set(c,true)
        shadowOf(c).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        prefs.edit().putString("watchStopNotified","STOPPED").commit()
        WatchNotification.stopped(c,WatchNotification.Reason.STOPPED)
        assertFalse("legacy state is conservatively treated as already delivered",active())
        assertFalse(WatchNotification.noticeWasBlockedForCurrentStop(c))

        prefs.edit().remove("watchStopNotified").commit()
        WatchNotification.stopped(c,WatchNotification.Reason.STOPPED)
        val outcome=WatchNotification.lastStopNoticeOutcome(c)
        assertNotNull(outcome)
        BackgroundWatch.running(c)
        assertFalse(WatchNotification.noticeWasBlockedForCurrentStop(c))
        assertEquals("recovery retains last diagnostic outcome",outcome,WatchNotification.lastStopNoticeOutcome(c))
    }

    @Test fun disablingWatchClearsCurrentStopMarkerWithoutErasingOutcomeHistory() {
        BackgroundWatch.set(c,true)
        shadowOf(c).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        WatchNotification.stopped(c,WatchNotification.Reason.STOPPED)
        assertTrue(WatchNotification.noticeWasBlockedForCurrentStop(c))
        val outcome=WatchNotification.lastStopNoticeOutcome(c)
        BackgroundWatch.set(c,false)
        assertFalse(WatchNotification.noticeWasBlockedForCurrentStop(c))
        assertFalse(prefs.contains("watchStopNotified"))
        assertFalse(prefs.contains("watchStopNoticeDelivery"))
        BackgroundWatch.set(c,true)
        assertFalse(WatchNotification.noticeWasBlockedForCurrentStop(c))
        assertEquals(outcome,WatchNotification.lastStopNoticeOutcome(c))
    }

    @Test fun channelDisabledIsRecordedAsBlocked() {
        BackgroundWatch.set(c,true)
        shadowOf(c).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager.createNotificationChannel(NotificationChannel(WatchNotification.CHANNEL,"watch",NotificationManager.IMPORTANCE_NONE))
        WatchNotification.stopped(c,WatchNotification.Reason.STOPPED)
        assertFalse(active())
        assertTrue(WatchNotification.noticeWasBlockedForCurrentStop(c))
        assertTrue(WatchNotification.lastStopNoticeOutcome(c)!!.contains("channel disabled"))
    }

    @Test fun acceptedConfirmedStopSuppressesDifferentReasonAfterDismissal() {
        BackgroundWatch.set(c,true)
        shadowOf(c).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        WatchNotification.stopped(c,WatchNotification.Reason.STOPPED)
        assertTrue(active())
        manager.cancel(4201)
        WatchNotification.stopped(c,WatchNotification.Reason.USB_STATE_UNKNOWN)
        assertFalse("a second reason in the same stop episode must stay suppressed",active())
        assertTrue(WatchNotification.lastStopNoticeOutcome(c)!!.contains("STOPPED"))
    }

    @Test fun confirmedStopUpgradesAnAcceptedUnconfirmedContactNotice() {
        BackgroundWatch.set(c,true)
        shadowOf(c).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        WatchNotification.contactMissing(c)
        assertTrue(active())
        manager.cancel(4201)
        WatchNotification.stopped(c,WatchNotification.Reason.STOPPED)
        assertTrue("confirmed stop should replace the unconfirmed contact notice",active())
        assertFalse(WatchNotification.unconfirmed(c))
        assertTrue(WatchNotification.lastStopNoticeOutcome(c)!!.contains("STOPPED"))
    }
}
