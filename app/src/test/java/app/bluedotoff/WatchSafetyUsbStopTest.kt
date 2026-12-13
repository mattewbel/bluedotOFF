package app.bluedotoff

import android.app.Application
import android.app.job.JobScheduler
import android.content.Context
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.bluedotoff.adb.WatchClient
import app.bluedotoff.adb.WatchProtocol
import app.bluedotoff.adb.WirelessControls
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Real owner-death callback with the main looper paused: USB observers cannot rescue the test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class WatchSafetyUsbStopTest {
    private val c get() = ApplicationProvider.getApplicationContext<Application>().also {
        it.applicationInfo.sourceDir = "/data/app/fixture/base.apk"
    }
    private val scheduler get() = c.getSystemService(JobScheduler::class.java)
    private fun usb(value: Int) = Settings.Global.putInt(c.contentResolver, Settings.Global.ADB_ENABLED, value)
    private fun resetSafetyStatics() {
        WatchSafetyNetJob::class.java.getDeclaredField("coldDeadline").apply { isAccessible = true }.setLong(null, 0L)
        WatchSafetyNetJob::class.java.getDeclaredField("scheduledToken").apply { isAccessible = true }.set(null, null)
    }

    private class Transport(private val onStop: () -> Unit) : Binder() {
        init { attachInterface(null, WatchProtocol.DESCRIPTOR) }
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface(WatchProtocol.DESCRIPTOR)
            data.readString()
            if (code == WatchProtocol.STOP) onStop()
            reply!!.writeNoException()
            reply.writeString("{}")
            return true
        }
    }
    private class Peer(val id: String, onStop: () -> Unit = {}) : IBinder by Transport(onStop) {
        private var alive = true
        val recipients = mutableListOf<IBinder.DeathRecipient>()
        override fun isBinderAlive() = alive
        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) { recipients += recipient }
        override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int) = recipients.remove(recipient)
        fun die() {
            check(alive && recipients.isNotEmpty())
            alive = false
            recipients.toList().forEach { it.binderDied() }
        }
    }
    private fun attach(id: String, onStop: () -> Unit = {}): Peer = Peer(id, onStop).also { peer ->
        val profile = JSONObject().put("pid", 100).put("uid", 2000).put("selinux", "u:r:shell:s0")
            .put("abiVerified", true).put("historyAbiVerified", true).put("indicatorAbiVerified", true)
            .put("fingerprint", Build.FINGERPRINT).put("oneUi", "90000").put("profileId", "fixture")
            .put("watchProtocol", 1).put("watchId", id).put("ownerLock", "abstract-v1")
            .put("appUpdatedAt", c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime)
        assertTrue(WatchClient.attach(c, peer, profile, c.applicationInfo.sourceDir, BuildConfig.VERSION_CODE.toLong()))
        assertNotNull(WatchSafetyNetJob.arm(c))
        assertNotNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
    }
    private fun assertCancelled() {
        assertNull("USB OFF must durably remove the safety arm", WatchSafetyNetJob.arm(c))
        assertNull("USB OFF must remove the periodic job", scheduler.getPendingJob(WatchSafetyNetJob.ID))
        assertNull(WatchRecoveryJob.episode(c))
        assertNull(scheduler.getPendingJob(WatchRecoveryJob.ID))
    }

    @Before fun prepare() {
        WatchClient.stopNow(c)
        ForegroundState.stopped()
        LifecycleEvents.widget = null
        LifecycleEvents.listener = null
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 7)
        usb(1)
        shadowOf(c).grantPermissions(WirelessControls.PERMISSION)
        c.getSharedPreferences("ui-state", Context.MODE_PRIVATE).edit().clear().commit()
        BackgroundWatch.set(c, true)
        WirelessControls(c).setConsent(true)
        scheduler.cancelAll()
        c.getSharedPreferences("watch-safety-net", 0).edit().clear().commit()
        c.getSharedPreferences("watch-recovery", 0).edit().clear().commit()
        resetSafetyStatics()
    }
    @After fun cleanup() {
        WatchUsbReadSequence.set()
        BackgroundWatch.set(c, false)
        WatchClient.stopNow(c)
        scheduler.cancelAll()
        resetSafetyStatics()
        LifecycleEvents.widget = null
        LifecycleEvents.listener = null
    }

    @Test fun usbOffOwnerDeathCancelsWithoutObserverAndUsbOnCannotReviveOldArm() {
        val owner = attach("off-first")
        val token = requireNotNull(WatchSafetyNetJob.arm(c)).token
        usb(0)
        owner.die()
        assertCancelled()
        usb(1)
        WatchSafetyNetJob.resume(c)
        assertFalse(WatchSafetyNetJob.wanted(c, token))
        assertCancelled()
    }

    @Test fun ownerDeathThenEightMillisecondsLaterExplicitStopCancelsBothJobs() {
        attach("death-first-stop").die()
        assertNotNull(WatchRecoveryJob.episode(c))
        assertNotNull(scheduler.getPendingJob(WatchRecoveryJob.ID))
        ShadowSystemClock.advanceBy(Duration.ofMillis(8))
        usb(0)
        WatchClient.stopNow(c, WatchNotification.Reason.USB_DEBUGGING_OFF)
        assertCancelled()
    }

    @Test fun ownerDeathThenExplicitUsbObserverCancelsBothJobs() {
        attach("death-first-observer").die()
        ShadowSystemClock.advanceBy(Duration.ofMillis(8))
        usb(0)
        WatchClient.usbMayBeBack(c)
        assertCancelled()
    }

    @Test fun lateOldOwnerDeathCannotCancelSuccessorEvenWhileUsbReadIsOff() {
        val old = attach("old")
        old.die()
        val late = old.recipients.single()
        attach("successor")
        val arm = requireNotNull(WatchSafetyNetJob.arm(c))
        usb(0)
        late.binderDied()
        assertEquals(arm, WatchSafetyNetJob.arm(c))
        assertEquals(arm.token, scheduler.getPendingJob(WatchSafetyNetJob.ID)?.extras?.getString("token"))
        assertNull(WatchRecoveryJob.episode(c))
        usb(1)
        assertTrue(WatchClient.available(c))
        assertTrue(WatchSafetyNetJob.wanted(c, arm.token))
    }

    @Test fun unknownAtRealOwnerDeathPreservesSafetyAndConfirmedRecovery() {
        val owner = attach("unknown")
        val arm = requireNotNull(WatchSafetyNetJob.arm(c))
        usb(-1)
        owner.die()
        assertEquals(arm, WatchSafetyNetJob.arm(c))
        assertNotNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
        val recovery = requireNotNull(WatchRecoveryJob.episode(c))
        assertEquals(recovery.token, scheduler.getPendingJob(WatchRecoveryJob.ID)?.extras?.getString("token"))
        assertTrue(WatchRecoveryJob.wanted(c, recovery.token))
        assertFalse(WatchRecoveryJob.admitAutomaticStart(c))
    }

    @Test
    @Config(shadows = [WatchUsbReadSequence::class])
    fun offObservedAtDeathCannotBecomeNewRecoveryWhenSubsequentReadsReturnOn() {
        val owner = attach("off-then-on-reads")
        WatchUsbReadSequence.set(0) // All following reads use the unchanged underlying ON setting.
        owner.die()
        assertEquals(WatchClient.UsbState.ON, WatchClient.usbState(c))
        assertCancelled()
    }

    @Test
    @Config(shadows = [WatchUsbReadSequence::class])
    fun onAtFirstDeathReadThenOffAtAdmissionStillCancelsSafety() {
        val owner = attach("on-then-off-reads")
        usb(0)
        WatchUsbReadSequence.set(1) // The first death read is ON; all later reads observe OFF.
        owner.die()
        assertEquals(WatchClient.UsbState.OFF, WatchClient.usbState(c))
        assertCancelled()
    }

    @Test fun usbOffStopCancelsBeforeRpcEvenIfUsbReturnsOnBeforeReply() {
        val stopReached = AtomicBoolean()
        val cancelledBeforeRpc = AtomicBoolean()
        attach("off-stop-on-reply") {
            cancelledBeforeRpc.set(WatchSafetyNetJob.arm(c) == null &&
                scheduler.getPendingJob(WatchSafetyNetJob.ID) == null)
            // Model a delayed STOP reply: the OFF observation predates this intervening ON.
            usb(1)
            stopReached.set(true)
        }
        val token = requireNotNull(WatchSafetyNetJob.arm(c)).token
        usb(0)
        WatchClient.stopNow(c, WatchNotification.Reason.USB_DEBUGGING_OFF)
        assertTrue("the real STOP RPC path reached the fixture", stopReached.get())
        assertEquals(WatchClient.UsbState.ON, WatchClient.usbState(c))
        assertTrue("cancel the observed OFF before waiting on the helper", cancelledBeforeRpc.get())
        assertCancelled()
        WatchSafetyNetJob.resume(c)
        assertFalse(WatchSafetyNetJob.wanted(c, token))
    }

    @Test fun packageReplacementNoticeObservingUsbOffCancelsLiveOwnersSafety() {
        attach("update-notice-off")
        val token = requireNotNull(WatchSafetyNetJob.arm(c)).token
        usb(0)
        WatchClient.packageReplaced(c)
        assertCancelled()
        usb(1)
        WatchSafetyNetJob.resume(c)
        assertFalse("ON alone cannot revive a cancelled update-time arm", WatchSafetyNetJob.wanted(c, token))
        assertCancelled()
    }

    @Test
    @Config(shadows = [WatchUsbReadSequence::class])
    fun asyncUnknownStopRetainsOffObservedBeforeLaterOnRead() {
        val stopped = CountDownLatch(1)
        val cancelledBeforeRpc = AtomicBoolean()
        attach("async-unknown-off-on") {
            cancelledBeforeRpc.set(WatchSafetyNetJob.arm(c) == null &&
                scheduler.getPendingJob(WatchSafetyNetJob.ID) == null)
            stopped.countDown()
        }
        // OFF in deferUsbRecheck, then OFF in the queued stop's admission gate.
        // The underlying setting stays ON for every subsequent read; no observer runs.
        WatchUsbReadSequence.set(0, 0)
        WatchClient.stop(c, WatchNotification.Reason.USB_STATE_UNKNOWN)
        assertTrue("the queued UNKNOWN stop reached the real STOP RPC", stopped.await(3, TimeUnit.SECONDS))
        assertTrue("the admission OFF must cancel before any later ON read", cancelledBeforeRpc.get())
        assertFalse(WatchClient.connected())
        assertEquals(WatchClient.UsbState.ON, WatchClient.usbState(c))
        assertCancelled()
    }

    @Test fun packageReplacementWhileUsbRemainsOffActuallyStopsCurrentOwner() {
        val stopped = CountDownLatch(1)
        attach("update-stop-owner") { stopped.countDown() }
        usb(0)
        WatchClient.packageReplaced(c)
        // Keep USB OFF until the asynchronous worker has sent STOP to the original owner.
        assertTrue("an update-time OFF must stop the live owner, not only cancel jobs", stopped.await(3, TimeUnit.SECONDS))
        assertFalse(WatchClient.connected())
        assertCancelled()
    }

    @Test fun currentOwnersRetryContactObservingOffCancelsEvenWhenUsbReturnsOn() {
        val owner = attach("retry-current")
        val token = requireNotNull(WatchSafetyNetJob.arm(c)).token
        usb(0)
        assertFalse(WatchClient.retryUsbContact(c, owner))
        usb(1) // No observer or subsequent authenticated contact is delivered.
        WatchSafetyNetJob.resume(c)
        assertFalse("the observed OFF cannot be undone by ON alone", WatchSafetyNetJob.wanted(c, token))
        assertCancelled()
    }

    @Test fun staleOwnersRetryContactCannotCancelSuccessorsArmWhileUsbIsOff() {
        val old = attach("retry-old")
        old.die()
        val successor = attach("retry-successor")
        val arm = requireNotNull(WatchSafetyNetJob.arm(c))
        usb(0)
        assertFalse(WatchClient.retryUsbContact(c, old))
        assertEquals(arm, WatchSafetyNetJob.arm(c))
        assertEquals(arm.token, scheduler.getPendingJob(WatchSafetyNetJob.ID)?.extras?.getString("token"))
        usb(1)
        assertTrue(WatchClient.owns(c, successor))
        assertTrue(WatchSafetyNetJob.wanted(c, arm.token))
    }

    @Test fun currentOwnersContactAdmissionObservingOffCancelsEvenWhenUsbReturnsOn() {
        val owner = attach("owns-current")
        val token = requireNotNull(WatchSafetyNetJob.arm(c)).token
        usb(0)
        assertFalse(WatchClient.owns(c, owner))
        usb(1)
        WatchSafetyNetJob.resume(c)
        assertFalse("the matching owner's OFF admission must durably cancel", WatchSafetyNetJob.wanted(c, token))
        assertCancelled()
    }

    @Test fun staleOwnersContactAdmissionCannotCancelSuccessorsArmWhileUsbIsOff() {
        val old = attach("owns-old")
        old.die()
        val successor = attach("owns-successor")
        val arm = requireNotNull(WatchSafetyNetJob.arm(c))
        usb(0)
        assertFalse(WatchClient.owns(c, old))
        assertEquals(arm, WatchSafetyNetJob.arm(c))
        assertEquals(arm.token, scheduler.getPendingJob(WatchSafetyNetJob.ID)?.extras?.getString("token"))
        usb(1)
        assertTrue(WatchClient.owns(c, successor))
        assertTrue(WatchSafetyNetJob.wanted(c, arm.token))
    }
    @Test fun delayedUsbRecheckCancelsBeforeQueuedStopCanObserveOn() {
        attach("delayed-recheck-off-on")
        val token = requireNotNull(WatchSafetyNetJob.arm(c)).token
        val worker = WatchClient::class.java.getDeclaredField("worker")
            .apply { isAccessible = true }.get(WatchClient) as java.util.concurrent.ExecutorService
        worker.submit {}.get(3, TimeUnit.SECONDS)
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val held = java.util.concurrent.FutureTask {
            app.bluedotoff.adb.LocalAdbSession.exclusive {
                locked.countDown()
                check(release.await(8, TimeUnit.SECONDS)) { "test lease was not released" }
            }
        }
        Thread(held, "usb-test-hold-lease").apply { isDaemon = true; start() }
        try {
            assertTrue(locked.await(3, TimeUnit.SECONDS))
            usb(-1)
            WatchClient.stop(c, WatchNotification.Reason.USB_STATE_UNKNOWN)
            assertNotNull("UNKNOWN grants the current owner a bounded recheck", WatchSafetyNetJob.arm(c))
            usb(0)
            shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(1_250))
            // The scheduled recheck has seen OFF, but stopCurrent cannot acquire the lease yet.
            usb(1)
            assertTrue("the original owner is still present while its stop is queued", WatchClient.connected())
            assertCancelled()
            assertFalse("OFF must be durable before the queued worker can see ON", WatchSafetyNetJob.wanted(c, token))
        } finally {
            release.countDown()
            held.get(3, TimeUnit.SECONDS)
            worker.submit {}.get(3, TimeUnit.SECONDS)
        }
        assertCancelled()
    }

    @Test
    @Config(shadows = [WatchUsbReadSequence::class])
    fun queuedSignalObservingOffCancelsSafetyEvenWhenLaterReadsReturnOn() {
        attach("queued-signal-off")
        val token = requireNotNull(WatchSafetyNetJob.arm(c)).token
        val worker = WatchClient::class.java.getDeclaredField("worker")
            .apply { isAccessible = true }.get(WatchClient) as java.util.concurrent.ExecutorService
        worker.submit {}.get(3, TimeUnit.SECONDS)
        // signal() admission reads ON; availableForQueued() on its real worker reads OFF.
        // No real target or transport is needed: OFF must reject the batch before a connection.
        WatchUsbReadSequence.set(1, 0)
        assertTrue(WatchClient.signal(c, setOf("test.usb.off.only")))
        worker.submit {}.get(3, TimeUnit.SECONDS)
        assertEquals(WatchClient.UsbState.ON, WatchClient.usbState(c))
        assertCancelled()
        WatchSafetyNetJob.resume(c)
        assertFalse(WatchSafetyNetJob.wanted(c, token))
    }

    @Test
    @Config(shadows = [WatchUsbReadSequence::class])
    fun initFailureOffObservationCancelsEvenIfAvailabilityImmediatelyReadsOn() {
        attach("init-failure-off-on")
        val token = requireNotNull(WatchSafetyNetJob.arm(c)).token
        // lost() observes OFF, then recordAvailability() sees a still-live Binder and ON.
        WatchUsbReadSequence.set(0)
        WatchClient.initFailed(c)
        assertTrue("the test keeps the current helper alive", WatchClient.connected())
        assertEquals(WatchClient.UsbState.ON, WatchClient.usbState(c))
        assertCancelled()
        WatchSafetyNetJob.resume(c)
        assertFalse(WatchSafetyNetJob.wanted(c, token))
    }

}
