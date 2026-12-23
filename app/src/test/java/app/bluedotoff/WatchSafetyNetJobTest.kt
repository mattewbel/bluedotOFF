package app.bluedotoff

import android.app.Application
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.bluedotoff.adb.ShizukuStart
import app.bluedotoff.adb.WatchClient
import app.bluedotoff.adb.WatchProtocol
import app.bluedotoff.adb.WirelessControls
import app.bluedotoff.core.Entry
import app.bluedotoff.core.Identity
import app.bluedotoff.core.TargetState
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
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Safety-net checks use the real attach/admission paths with local Binder peers; no transport starts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class WatchSafetyNetJobTest {
    private val c get() = ApplicationProvider.getApplicationContext<Application>().also {
        it.applicationInfo.sourceDir = "/data/app/fixture/base.apk"
    }
    private val scheduler get() = c.getSystemService(JobScheduler::class.java)
    private val safety get() = c.getSharedPreferences("watch-safety-net", Context.MODE_PRIVATE)
    private val recovery get() = c.getSharedPreferences("watch-recovery", Context.MODE_PRIVATE)
    private fun usb(value: Int) = Settings.Global.putInt(c.contentResolver, Settings.Global.ADB_ENABLED, value)
    private fun resetSafetyStatics() {
        WatchSafetyNetJob::class.java.getDeclaredField("coldDeadline").apply { isAccessible = true }.setLong(null, 0L)
        WatchSafetyNetJob::class.java.getDeclaredField("scheduledToken").apply { isAccessible = true }.set(null, null)
    }
    private fun awaitGraceEntry() {
        val field = WatchSafetyNetJob::class.java.getDeclaredField("coldDeadline").apply { isAccessible = true }
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
        while (field.getLong(null) == 0L && System.nanoTime() < end) Thread.sleep(10)
        assertTrue("awaitContact entered its grace window", field.getLong(null) > 0L)
    }
    private fun awaitContactTask() = FutureTask { WatchSafetyNetJob.awaitContact(c) { true } }.also {
        Thread(it, "safety-test-await-contact").apply { isDaemon = true; start() }
    }
    private fun coldDeadline() = WatchSafetyNetJob::class.java.getDeclaredField("coldDeadline")
        .apply { isAccessible = true }.getLong(null)
    private fun jobParams(token: String): android.app.job.JobParameters {
        val constructor = android.app.job.JobParameters::class.java.declaredConstructors
            .filter { !it.parameterTypes.contains(android.os.Parcel::class.java) }.maxBy { it.parameterCount }
            .apply { isAccessible = true }
        val args = constructor.parameterTypes.map { type -> when (type) {
            java.lang.Integer.TYPE -> WatchSafetyNetJob.ID
            java.lang.Boolean.TYPE -> false
            java.lang.Long.TYPE -> 0L
            android.os.PersistableBundle::class.java -> android.os.PersistableBundle().apply { putString("token", token) }
            android.os.Bundle::class.java -> android.os.Bundle()
            else -> null
        } }.toTypedArray()
        return constructor.newInstance(*args) as android.app.job.JobParameters
    }
    private fun restartJobParams(job: JobInfo? = null): android.app.job.JobParameters {
        val constructor = android.app.job.JobParameters::class.java.declaredConstructors
            .filter { !it.parameterTypes.contains(android.os.Parcel::class.java) }.maxBy { it.parameterCount }
            .apply { isAccessible = true }
        val args = constructor.parameterTypes.map { type -> when (type) {
            java.lang.Integer.TYPE -> job?.id ?: RestartRecoveryJob.ID
            java.lang.Boolean.TYPE -> false
            java.lang.Long.TYPE -> 0L
            android.os.PersistableBundle::class.java -> job?.extras ?: android.os.PersistableBundle()
            android.os.Bundle::class.java -> android.os.Bundle()
            else -> null
        } }.toTypedArray()
        return constructor.newInstance(*args) as android.app.job.JobParameters
    }
    private fun wifiConnected() {
        val manager = c.getSystemService(ConnectivityManager::class.java)
        val network = requireNotNull(manager.activeNetwork)
        val capabilities = NetworkCapabilities()
        NetworkCapabilities::class.java.getMethod("addTransportType", Int::class.javaPrimitiveType)
            .invoke(capabilities, NetworkCapabilities.TRANSPORT_WIFI)
        NetworkCapabilities::class.java.getMethod("addCapability", Int::class.javaPrimitiveType)
            .invoke(capabilities, NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
        shadowOf(manager).setNetworkCapabilities(network, capabilities)
        shadowOf(manager).setLinkProperties(network, LinkProperties().apply { interfaceName = "wlan0" })
        assertTrue(WifiConnection.connected(c))
    }

    private class Peer(val id: String) : IBinder by SafetyBinderTransport() {
        private var alive = true
        private val recipients = mutableListOf<IBinder.DeathRecipient>()
        override fun isBinderAlive() = alive
        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) { recipients += recipient }
        override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int) = recipients.remove(recipient)
        fun die() { alive = false; recipients.toList().forEach { it.binderDied() } }
    }

    private fun profile(peer: Peer) = JSONObject()
        .put("pid", 100).put("uid", 2000).put("selinux", "u:r:shell:s0")
        .put("abiVerified", true).put("historyAbiVerified", true).put("indicatorAbiVerified", true)
        .put("fingerprint", Build.FINGERPRINT).put("oneUi", "90000").put("profileId", "fixture")
        .put("watchProtocol", 1).put("watchId", peer.id).put("ownerLock", "abstract-v1")
        .put("appUpdatedAt", c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime)

    private fun attach(peer: Peer) = WatchClient.attach(
        c, peer, profile(peer), c.applicationInfo.sourceDir, BuildConfig.VERSION_CODE.toLong()
    )

    @Before fun prepare() {
        WatchClient.stopNow(c)
        ForegroundState.stopped()
        LifecycleEvents.widget = null
        LifecycleEvents.listener = null
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 7)
        usb(1)
        shadowOf(c).grantPermissions(WirelessControls.PERMISSION)
        c.getSharedPreferences("ui-state", 0).edit().clear().commit()
        BackgroundWatch.set(c, true)
        WirelessControls(c).setConsent(true)
        scheduler.cancelAll()
        c.getSharedPreferences("update-recheck", 0).edit().clear().commit()
        safety.edit().clear().commit()
        recovery.edit().clear().commit()
        resetSafetyStatics()
        WatchSafetyNetJob.resume(c)
    }

    @After fun cleanup() {
        BackgroundWatch.set(c, false)
        WatchClient.stopNow(c)
        scheduler.cancelAll()
        c.getSharedPreferences("update-recheck", 0).edit().clear().commit()
        safety.edit().clear().commit()
        recovery.edit().clear().commit()
        resetSafetyStatics()
        ForegroundState.stopped()
        LifecycleEvents.widget = null
        LifecycleEvents.listener = null
        WirelessControls(c).setConsent(false)
    }

    private fun advanceWindow(ms: Long) = ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(ms))

    private fun blockedUpdate(): JobInfo {
        wifiConnected()
        WatchSafetyNetJob.attached(c)
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        WatchRecoveryJob.attached(c)
        advanceWindow(32 * 60_000L)
        val ui = c.getSharedPreferences("ui-state", 0)
        ui.edit().putInt("restartRecoveryTries", 1).commit()
        val history = recovery.all.toMap()
        RestartRecoveryJob.packageReplaced(c).getOrThrow()
        val original = requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertNotNull(original.extras.getString(UpdateRecheck.KEY))
        val service = org.robolectric.Robolectric.buildService(RestartRecoveryJob::class.java).create().get()
        assertTrue(service.onStartJob(restartJobParams(original)))
        val task = shadowOf(service as android.app.job.JobService)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        while (!task.isJobFinished && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue(task.isJobFinished)
        assertFalse(task.isRescheduleNeeded)
        scheduler.cancel(original.id) // Robolectric's manually dispatched job is not removed automatically.
        assertEquals(1, ui.getInt("restartRecoveryTries", -1))
        assertEquals(history, recovery.all)
        assertFalse(WatchClient.connected())
        assertEquals(0L, coldDeadline())
        val wait = requireNotNull(scheduler.getPendingJob(UpdateRecheck.ID))
        assertEquals(28 * 60_000L, wait.minLatencyMillis)
        assertFalse(wait.isExpedited)
        assertFalse(wait.isPeriodic)
        assertTrue(wait.requiredNetwork!!.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        val report = WatchEvidence.report(c)
        assertTrue(report, report.contains("UNCONFIRMED_HOUR"))
        assertTrue(report, report.contains("minimum wait at decision: 1680000 ms"))
        assertTrue(report, report.contains("Update quota recheck pending: true"))
        assertFalse(report.contains(wait.extras.getString(UpdateRecheck.KEY)!!))
        return wait
    }

    private fun deliverWait(job: JobInfo) {
        val service = org.robolectric.Robolectric.buildService(RestartRecoveryJob::class.java).create().get()
        assertFalse(service.onStartJob(restartJobParams(job)))
    }

    private fun runRegular(job: JobInfo): Boolean {
        val service=org.robolectric.Robolectric.buildService(RestartRecoveryJob::class.java).create().get()
        assertTrue(service.onStartJob(restartJobParams(job)))
        val task=shadowOf(service as android.app.job.JobService)
        val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
        while(!task.isJobFinished && System.nanoTime()<end) Thread.sleep(10)
        assertTrue(task.isJobFinished)
        return task.isRescheduleNeeded
    }
    private fun recentStart(){
        wifiConnected()
        WatchSafetyNetJob.attached(c)
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        WatchRecoveryJob.attached(c)
        advanceWindow(32*60_000L)
        assertEquals(WatchRecoveryJob.Reason.UNCONFIRMED_HOUR,WatchRecoveryJob.automaticBlock(c,false)?.reason)
    }
    private fun sharedUpdateOrder(ordinaryFirst:Boolean) {
        recentStart()
        val history=recovery.all.toMap()
        if(ordinaryFirst) assertTrue(RestartRecoveryJob.schedule(c,resetTries=false).getOrThrow())
        RestartRecoveryJob.packageReplaced(c).getOrThrow()
        val first=requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertEquals(!ordinaryFirst, first.extras.containsKey(UpdateRecheck.KEY))
        if(!ordinaryFirst) assertTrue(RestartRecoveryJob.schedule(c,resetTries=false).getOrThrow())
        val job=requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertSame(first,job)
        assertEquals(!ordinaryFirst,job.extras.containsKey(UpdateRecheck.KEY))
        val ui=c.getSharedPreferences("ui-state",0)
        val historyAttempts = ui.getInt("restartRecoveryTries",0)
        assertFalse(runRegular(job))
        scheduler.cancel(job.id)
        val wait = requireNotNull(scheduler.getPendingJob(UpdateRecheck.ID))
        assertEquals(28 * 60_000L,wait.minLatencyMillis)
        assertEquals(UpdateRecheck.key(c),wait.extras.getString(UpdateRecheck.KEY))
        assertEquals(historyAttempts,ui.getInt("restartRecoveryTries",0))
        assertEquals(history,recovery.all)
        // A later ordinary job while the wait is still pending must not spend tries.
        assertTrue(RestartRecoveryJob.schedule(c,resetTries=false).getOrThrow())
        val another=requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertFalse(runRegular(another))
        scheduler.cancel(another.id)
        assertSame(wait,scheduler.getPendingJob(UpdateRecheck.ID))
        assertEquals(historyAttempts,ui.getInt("restartRecoveryTries",0))
        advanceWindow(wait.minLatencyMillis)
        assertTrue(WatchRecoveryJob.canAutomaticStart(c))
        deliverWait(wait)
        val next = requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertEquals(UpdateRecheck.key(c),next.extras.getString(UpdateRecheck.KEY))
        assertTrue(RestartRecoveryJob.schedule(c,resetTries=false).getOrThrow())
        assertSame(next,scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertEquals(history,recovery.all)
        assertNotNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
        assertNull(UpdateRecheck.sharedReplacement(c))
    }

    @Test fun markerClearedWhenDisabled() {
        recentStart()
        RestartRecoveryJob.packageReplaced(c).getOrThrow()
        assertEquals(UpdateRecheck.key(c),UpdateRecheck.sharedReplacement(c))
        BackgroundWatch.set(c,false)
        BackgroundWatch.set(c,true)
        assertNull(UpdateRecheck.sharedReplacement(c))
    }
    @Test fun unrelatedJobSpendsNormalTries() {
        recentStart()
        assertTrue(RestartRecoveryJob.schedule(c,resetTries=false).getOrThrow())
        val job=requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertTrue(runRegular(job))
        assertEquals(1,c.getSharedPreferences("ui-state",0).getInt("restartRecoveryTries",-1))
        assertNull(scheduler.getPendingJob(UpdateRecheck.ID))
    }
    @Test fun markerIgnoresChangedIdentity() {
        recentStart()
        RestartRecoveryJob.packageReplaced(c).getOrThrow()
        val info=c.packageManager.getPackageInfo(c.packageName,0)
        info.lastUpdateTime+=1000L
        shadowOf(c.packageManager).installPackage(info)
        assertNull(UpdateRecheck.sharedReplacement(c))
        RestartRecoveryJob.packageReplaced(c).getOrThrow()
        assertEquals(UpdateRecheck.key(c),UpdateRecheck.sharedReplacement(c))
        Settings.Global.putInt(c.contentResolver,Settings.Global.BOOT_COUNT,9)
        assertNull(UpdateRecheck.sharedReplacement(c))
    }
    @Test fun bootTicketOnOrdinaryJobStillPresentDuringWait() {
        recentStart()
        val p = c.getSharedPreferences("restart-follow-up",0)
        p.edit().putLong("start",android.os.SystemClock.elapsedRealtime()).putString("boot",BootSession.current(c)).putString("mode","wireless").commit()
        val initial=requireNotNull(BootFollowUp.active(c))
        assertTrue(RestartRecoveryJob.schedule(c,resetTries=false).getOrThrow())
        val general=requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        RestartRecoveryJob.packageReplaced(c).getOrThrow()
        assertSame(general,scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertFalse(runRegular(general))
        assertEquals(initial,BootFollowUp.active(c))
        assertNotNull(scheduler.getPendingJob(UpdateRecheck.ID))
    }

    @Test fun ordinaryPendingBeforeUpdate() = sharedUpdateOrder(true)
    @Test fun ordinaryReplacesPendingUpdate() = sharedUpdateOrder(false)


    @Test fun delayedCallbackAfterAttachmentCannotRearmSharedWork() {
        recentStart()
        val update=requireNotNull(UpdateRecheck.key(c))
        RestartRecoveryJob.packageReplaced(c).getOrThrow()
        assertEquals(update,UpdateRecheck.sharedReplacement(c))
        assertTrue(attach(Peer("new-helper")))
        assertNull(UpdateRecheck.sharedReplacement(c))
        UpdateRecheck.noteReplacement(c,update)
        assertNull(UpdateRecheck.sharedReplacement(c))
    }

    @Test fun rejectedInitialScheduleDoesNotLeakMarkerToUnrelatedWork() {
        recentStart()
        shadowOf(scheduler).failOnJob(RestartRecoveryJob.ID)
        RestartRecoveryJob.packageReplaced(c).getOrThrow()
        assertNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertNull(UpdateRecheck.sharedReplacement(c))
    }

    @Test fun missingBootIdentityCannotClaimSharedWork() {
        recentStart()
        RestartRecoveryJob.packageReplaced(c).getOrThrow()
        assertNotNull(UpdateRecheck.sharedReplacement(c))
        Settings.Global.putInt(c.contentResolver,Settings.Global.BOOT_COUNT,-1)
        assertNull(UpdateRecheck.sharedReplacement(c))
    }

    @Test fun revokingRunningWorkStillFinishesAndReleasesTheOwner() {
        recentStart()
        assertTrue(RestartRecoveryJob.schedule(c,resetTries=false).getOrThrow())
        val old=requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        val service=org.robolectric.Robolectric.buildService(RestartRecoveryJob::class.java).create().get()
        val task=shadowOf(service as android.app.job.JobService)
        val before=recovery.getString("starts",null)
        synchronized(UpdateRecheck){
            assertTrue(service.onStartJob(restartJobParams(old)))
            BootFollowUp.cancel(c)
            UpdateRecheck.cancel(c)
        }
        val end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
        while(!task.isJobFinished && System.nanoTime()<end)Thread.sleep(10)
        assertTrue(task.isJobFinished)
        assertFalse(task.isRescheduleNeeded)
        val runs=RestartRecoveryJob::class.java.getDeclaredField("runs").apply{isAccessible=true}.get(service) as Set<*>
        assertTrue(runs.isEmpty())
        assertEquals(before,recovery.getString("starts",null))
        assertNull(scheduler.getPendingJob(UpdateRecheck.ID))
    }

    @Test fun timedRefusalOnRunningJobCanJoinUpdateBeforeCompletion() {
        recentStart()
        assertTrue(RestartRecoveryJob.schedule(c,resetTries=false).getOrThrow())
        val pending=requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        val service=org.robolectric.Robolectric.buildService(RestartRecoveryJob::class.java).create().get()
        val task=shadowOf(service as android.app.job.JobService)
        // Hold the join check until the replacement arrives on this already-dispatched job.
        synchronized(UpdateRecheck) {
            assertTrue(service.onStartJob(restartJobParams(pending)))
            RestartRecoveryJob.packageReplaced(c).getOrThrow()
            assertSame(pending,scheduler.getPendingJob(RestartRecoveryJob.ID))
        }
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
        while(!task.isJobFinished && System.nanoTime()<deadline)Thread.sleep(10)
        assertTrue(task.isJobFinished)
        assertFalse(task.isRescheduleNeeded)
        assertNotNull(scheduler.getPendingJob(UpdateRecheck.ID))
    }

    @Test fun consecutiveUpdateDefersOnceAndRestartsThroughNormalAdmissionAfterExpiry() {
        val wait = blockedUpdate()
        RestartRecoveryJob.packageReplaced(c).getOrThrow()
        assertSame(wait, scheduler.getPendingJob(UpdateRecheck.ID))
        assertNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        advanceWindow(wait.minLatencyMillis - 1)
        assertFalse(WatchRecoveryJob.canAutomaticStart(c))
        advanceWindow(1)
        assertTrue(WatchRecoveryJob.canAutomaticStart(c))
        deliverWait(wait)
        scheduler.cancel(wait.id)
        val resumed = requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertTrue(resumed.requiredNetwork!!.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        assertEquals(1, c.getSharedPreferences("ui-state", 0).getInt("restartRecoveryTries", -1))
        val service = org.robolectric.Robolectric.buildService(RestartRecoveryJob::class.java).create().get()
        assertTrue(service.onStartJob(restartJobParams(resumed)))
        awaitGraceEntry()
        assertTrue(WatchRecoveryJob.canAutomaticStart(c))
        assertTrue(service.onStopJob(restartJobParams(resumed)))
        advanceWindow(90_001)
        scheduler.cancel(resumed.id)
        deliverWait(wait)
        assertNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
    }

    @Test fun anotherStartUsingCapacityBeforeHandoffCannotCauseARecheckLoop() {
        val wait = blockedUpdate()
        advanceWindow(wait.minLatencyMillis)
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        val history = recovery.all.toMap()
        deliverWait(wait)
        scheduler.cancel(wait.id)
        val job = requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        val service = org.robolectric.Robolectric.buildService(RestartRecoveryJob::class.java).create().get()
        assertTrue(service.onStartJob(restartJobParams(job)))
        val task = shadowOf(service as android.app.job.JobService)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        while (!task.isJobFinished && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue(task.isJobFinished)
        assertFalse(task.isRescheduleNeeded)
        assertNull(scheduler.getPendingJob(UpdateRecheck.ID))
        assertEquals(history, recovery.all)
        assertNotNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
    }

    @Test fun disablingWatchCancelsDelayedWorkEvenIfTheSwitchIsReenabled() {
        val job = blockedUpdate()
        BackgroundWatch.set(c, false)
        BackgroundWatch.set(c, true)
        advanceWindow(job.minLatencyMillis)
        assertNull(scheduler.getPendingJob(job.id))
        deliverWait(job)
        assertNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
    }

    @Test fun authenticatedAttachmentDuringWaitRetiresItWithoutRefundingAStart() {
        val job = blockedUpdate()
        val starts = recovery.getString("safetyStarts", null)
        assertTrue(attach(Peer("early")))
        assertNull(scheduler.getPendingJob(job.id))
        advanceWindow(job.minLatencyMillis)
        deliverWait(job)
        assertNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertEquals(starts, recovery.getString("safetyStarts", null))
    }

    @Test fun newBootPreventsADelayedUpdateFromStarting() {
        val job = blockedUpdate()
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 8)
        deliverWait(job)
        assertNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
    }

    @Test fun deferredUpdateCannotReplaceAnotherRecovery() {
        val wait = blockedUpdate()
        advanceWindow(wait.minLatencyMillis)
        assertTrue(RestartRecoveryJob.schedule(c).getOrThrow())
        val newer = requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        deliverWait(wait)
        assertSame(newer, scheduler.getPendingJob(RestartRecoveryJob.ID))
    }

    @Test fun usbOffPreventsDeferredRecovery() {
        val wait = blockedUpdate()
        advanceWindow(wait.minLatencyMillis)
        usb(0)
        deliverWait(wait)
        assertNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
    }

    @Test fun stoppedWorkCannotArmAnUpdateWait() {
        assertEquals(UpdateRecheck.Result.DONE, UpdateRecheck.defer(c, requireNotNull(UpdateRecheck.key(c)), 1000) { true })
        assertNull(scheduler.getPendingJob(UpdateRecheck.ID))
    }

    @Test fun latestOfDailyHourlyAndSpacingLimitsWinsWithoutChangingAdmission() {
        val now = android.os.SystemClock.elapsedRealtime()
        val day = 86_400_000L
        recovery.edit().putString("historyBoot", BootSession.current(c))
            .putString("starts", listOf(now - day + 200, now - 6_000_000, now - 5_000_000,
                now - 200_000, now - 100_000, now).joinToString(",")).commit()
        assertEquals(WatchRecoveryJob.Block(WatchRecoveryJob.Reason.HOUR, now + 3_400_000L),
            WatchRecoveryJob.automaticBlock(c, false))
        WatchSafetyNetJob.attached(c)
        recovery.edit().putString("safetyStarts", listOf(now-6_000_000, now-5_000_000, now).joinToString(",")).commit()
        val before = recovery.all.toMap()
        assertEquals(WatchRecoveryJob.Block(WatchRecoveryJob.Reason.UNCONFIRMED_DAY, now + 2*3_600_000L),
            WatchRecoveryJob.automaticBlock(c, true))
        assertEquals(before, recovery.all)
        advanceWindow(2*3_600_000L - 1)
        assertFalse(WatchRecoveryJob.canAutomaticStart(c))
        advanceWindow(1)
        assertTrue(WatchRecoveryJob.canAutomaticStart(c))
    }

    @Test fun automaticReapplyOffPreventsDeferredRecovery() {
        val wait = blockedUpdate()
        advanceWindow(wait.minLatencyMillis)
        c.getSharedPreferences("ui-state", 0).edit().putBoolean("autoReapply", false).commit()
        deliverWait(wait)
        assertNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
    }

    @Test fun waitingForOneUpdateDoesNotRetireTheNextInstall() {
        val old = blockedUpdate()
        val info = c.packageManager.getPackageInfo(c.packageName, 0)
        val oldKey = UpdateRecheck.key(c)
        info.lastUpdateTime += 1000L
        shadowOf(c.packageManager).installPackage(info)
        assertNotEquals(oldKey, UpdateRecheck.key(c))
        RestartRecoveryJob.packageReplaced(c).getOrThrow()
        val next = requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertEquals(UpdateRecheck.key(c), next.extras.getString(UpdateRecheck.KEY))
        deliverWait(old)
        assertSame(next, scheduler.getPendingJob(RestartRecoveryJob.ID))
    }

    @Test fun dayAndSpacingReasonsRemainDistinctAndExpireAtTheExactBoundary() {
        val start = android.os.SystemClock.elapsedRealtime()
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        assertEquals(WatchRecoveryJob.Block(WatchRecoveryJob.Reason.SPACING, start + 30_000L),
            WatchRecoveryJob.automaticBlock(c, false))
        advanceWindow(30_000L)
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        assertEquals(WatchRecoveryJob.Block(WatchRecoveryJob.Reason.SPACING, start + 90_000L),
            WatchRecoveryJob.automaticBlock(c, true))
        repeat(4) {
            advanceWindow(3_600_001L)
            assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        }
        assertEquals(WatchRecoveryJob.Block(WatchRecoveryJob.Reason.DAY, start + 86_400_000L),
            WatchRecoveryJob.automaticBlock(c, true))
        advanceWindow(start + 86_400_000L - android.os.SystemClock.elapsedRealtime())
        assertTrue(WatchRecoveryJob.canAutomaticStart(c))
    }

    @Test fun failureToScheduleTheWaitDoesNotSpendAStartOrLeaveAPhantomWait() {
        val before = recovery.all.toMap()
        val key = requireNotNull(UpdateRecheck.key(c))
        shadowOf(scheduler).failOnJob(UpdateRecheck.ID)
        val until = android.os.SystemClock.elapsedRealtime() + 1000
        assertEquals(UpdateRecheck.Result.RETRY_SCHEDULE, UpdateRecheck.defer(c, key, until) { false })
        assertEquals(UpdateRecheck.Result.DONE, UpdateRecheck.defer(c, key, until) { false })
        assertTrue(WatchEvidence.report(c).contains("SCHEDULE_REFUSED"))
        assertFalse(UpdateRecheck.pending(c, key))
        assertEquals(before, recovery.all)
    }

    @Test fun previouslyQueuedUpdateCannotBlockANewerInstallation() {
        RestartRecoveryJob.packageReplaced(c).getOrThrow()
        val one = requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        val info = c.packageManager.getPackageInfo(c.packageName, 0)
        info.lastUpdateTime += 1000L
        shadowOf(c.packageManager).installPackage(info)
        RestartRecoveryJob.packageReplaced(c).getOrThrow()
        val two = requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertNotEquals(one.extras.getString(UpdateRecheck.KEY), two.extras.getString(UpdateRecheck.KEY))
        assertEquals(UpdateRecheck.key(c), two.extras.getString(UpdateRecheck.KEY))
        val service = org.robolectric.Robolectric.buildService(RestartRecoveryJob::class.java).create().get()
        assertFalse(service.onStartJob(restartJobParams(one)))
        assertSame(two, scheduler.getPendingJob(RestartRecoveryJob.ID))
    }

    @Test fun refusedHandoffIsReportedAndPeriodicRecoveryIsPreserved() {
        val wait = blockedUpdate()
        advanceWindow(wait.minLatencyMillis)
        shadowOf(scheduler).failOnJob(RestartRecoveryJob.ID)
        deliverWait(wait)
        assertNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertTrue(WatchEvidence.report(c).contains("HANDOFF_REFUSED"))
        assertNotNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
    }

    @Test fun onlyAuthenticatedOwnerLockAttachmentArmsAUniquePeriodicWifiJob() {
        val peer = Peer("owner")
        assertTrue(attach(peer))
        val arm = requireNotNull(WatchSafetyNetJob.arm(c))
        assertEquals("count:7", arm.boot)
        assertEquals("wireless", arm.mode)
        val job = requireNotNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
        assertEquals(arm.token, job.extras.getString("token"))
        assertTrue(job.isPeriodic)
        assertEquals(WatchSafetyNetJob.INTERVAL, job.intervalMillis)
        assertFalse(job.isPersisted)
        assertFalse(job.isExpedited)
        assertTrue(requireNotNull(job.requiredNetwork).hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI))
        assertNotEquals(WatchRecoveryJob.ID, WatchSafetyNetJob.ID)
        assertNotEquals(RestartRecoveryJob.ID, WatchSafetyNetJob.ID)
    }

    @Test fun uiStateAloneDoesNotArmAndRepeatedAttachKeepsTheSavedToken() {
        c.getSharedPreferences("ui-state", 0).edit().putBoolean("watchRunning", true).commit()
        WatchSafetyNetJob.resume(c)
        assertNull(WatchSafetyNetJob.arm(c))
        assertNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
        assertTrue("no stale arm means cold contact wait is not blocked", WatchSafetyNetJob.awaitContact(c) { true })
        val peer = Peer("owner")
        assertTrue(attach(peer))
        val token = requireNotNull(WatchSafetyNetJob.arm(c)).token
        assertTrue(attach(peer))
        assertEquals(token, WatchSafetyNetJob.arm(c)?.token)
        assertEquals(token, scheduler.getPendingJob(WatchSafetyNetJob.ID)?.extras?.getString("token"))
    }

    @Test fun attachmentWithoutOwnerLockProofDoesNotArm() {
        val peer = Peer("owner")
        assertTrue(WatchClient.attach(c, peer, profile(peer).put("ownerLock", ""), c.applicationInfo.sourceDir,
            BuildConfig.VERSION_CODE.toLong()))
        assertNull(WatchSafetyNetJob.arm(c))
        assertNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
    }

    @Test fun unverifiedBootAndUnknownUsbCannotCreateAnArm() {
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1)
        assertTrue(attach(Peer("estimate-only")))
        assertNull("wall-clock boot estimates do not arm the experiment", WatchSafetyNetJob.arm(c))
        WatchClient.stopNow(c)
        scheduler.cancelAll()
        c.getSharedPreferences("update-recheck", 0).edit().clear().commit()
        safety.edit().clear().commit()
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 7)
        usb(-1)
        assertFalse(attach(Peer("usb-unknown")))
        assertNull(WatchSafetyNetJob.arm(c))
    }

    @Test fun bootOrModeChangeInvalidatesTheOldReservation() {
        assertTrue(attach(Peer("owner")))
        val token = requireNotNull(WatchSafetyNetJob.arm(c)).token
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 8)
        assertFalse(WatchSafetyNetJob.wanted(c, token))
        WatchSafetyNetJob.resume(c)
        assertNull(WatchSafetyNetJob.arm(c))
        assertNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))

        WatchClient.stopNow(c)
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 7)
        assertTrue(attach(Peer("next-owner")))
        val wireless = requireNotNull(WatchSafetyNetJob.arm(c)).token
        ShizukuStart.choose(c, true)
        assertFalse(WatchSafetyNetJob.wanted(c, wireless))
        assertNull(WatchSafetyNetJob.arm(c))
    }

    @Test fun sameAuthenticatedBinderRearmsAfterModeChangeBeforeAttachEarlyReturn() {
        val peer = Peer("owner")
        assertTrue(attach(peer))
        val wirelessToken = requireNotNull(WatchSafetyNetJob.arm(c)).token
        ShizukuStart.choose(c, true)
        assertNull(WatchSafetyNetJob.arm(c))
        assertTrue("same live Binder remains an authenticated contact", attach(peer))
        val shizuku = requireNotNull(WatchSafetyNetJob.arm(c))
        assertNotEquals(wirelessToken, shizuku.token)
        assertEquals("shizuku", shizuku.mode)
        assertNull(requireNotNull(scheduler.getPendingJob(WatchSafetyNetJob.ID)).requiredNetwork)
    }

    @Test fun liveAuthenticatedHelperIsPositiveControlAndNeverStartsAnotherTransport() {
        val peer = Peer("owner")
        assertTrue(attach(peer))
        val arm = requireNotNull(WatchSafetyNetJob.arm(c))
        WatchSafetyNetJob.check(c, arm.token) { true }
        assertEquals("authenticated helper present", safety.getString("outcome", null))
        assertTrue(WatchClient.connected())
        assertEquals("owner", c.getSharedPreferences("ui-state", 0).getString("watchId", null))
        assertFalse("positive control did not request a new helper start", recovery.contains("starts"))
        assertFalse("positive control did not record a launch attempt", c.getSharedPreferences("watch-evidence", 0).contains("starts"))
    }

    @Test fun confirmedDeathEpisodeTakesPriorityOverUnconfirmedSafetyCheck() {
        val peer = Peer("owner")
        assertTrue(attach(peer))
        peer.die()
        val episode = requireNotNull(WatchRecoveryJob.episode(c))
        val arm = requireNotNull(WatchSafetyNetJob.arm(c))
        WatchSafetyNetJob.check(c, arm.token) { true }
        assertEquals("confirmed-death recovery has priority", safety.getString("outcome", null))
        assertEquals(episode, WatchRecoveryJob.episode(c))
        assertEquals(0, recovery.getString("starts", "").orEmpty().split(',').count { it.isNotBlank() })
    }

    @Test fun cancellingArmDuringGraceStopsWaitWithinOnePoll() {
        WatchSafetyNetJob.attached(c)
        assertNotNull(WatchSafetyNetJob.arm(c))
        val waiting = awaitContactTask()
        awaitGraceEntry()
        WatchSafetyNetJob.cancel(c)
        assertEquals(0L, coldDeadline())
        assertFalse(waiting.get(2, TimeUnit.SECONDS))
    }

    @Test fun authenticatedAttachmentDuringGraceEndsWaitWithoutSpendingStartBudget() {
        WatchSafetyNetJob.attached(c)
        val token = requireNotNull(WatchSafetyNetJob.arm(c)).token
        val waiting = awaitContactTask()
        awaitGraceEntry()
        Thread.sleep(30) // Let the worker enter its timed wait before delivering contact.
        assertTrue(attach(Peer("arrived")))
        assertEquals("verified contact starts a fresh grace window", 0L, coldDeadline())
        assertTrue(waiting.get(2, TimeUnit.SECONDS))
        assertEquals(token, WatchSafetyNetJob.arm(c)?.token)
        assertEquals("arrived", c.getSharedPreferences("ui-state", 0).getString("watchId", null))
        assertFalse(recovery.contains("starts"))
        assertFalse(c.getSharedPreferences("watch-evidence", 0).contains("starts"))
    }

    @Test fun confirmedDeathDuringGraceReturnsBeforeDeadline() {
        WatchSafetyNetJob.attached(c)
        val waiting = awaitContactTask()
        awaitGraceEntry()
        Thread.sleep(30)
        val owner = Peer("died-during-grace")
        assertTrue(attach(owner))
        assertFalse("authenticated contact alone has not yet returned from the grace wait", waiting.isDone)
        owner.die()
        assertNotNull(WatchRecoveryJob.episode(c))
        assertTrue(waiting.get(2, TimeUnit.SECONDS))
        assertEquals(0, recovery.getString("starts", "").orEmpty().split(',').count { it.isNotBlank() })
    }

    @Test fun onStopWithReplacementParametersStopsTheMatchingTokenRun() {
        WatchSafetyNetJob.attached(c)
        val token = requireNotNull(WatchSafetyNetJob.arm(c)).token
        val service = org.robolectric.Robolectric.buildService(WatchSafetyNetJob::class.java).create().get()
        assertTrue(service.onStartJob(jobParams(token)))
        awaitGraceEntry()
        assertFalse(service.onStopJob(jobParams(token)))
        ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(WatchSafetyNetJob.CONTACT_GRACE + 1))
        Thread.sleep(1_100) // Worker observes its stopped flag after the bounded sleep poll.
        assertEquals("job stopped", safety.getString("outcome", null))
        assertFalse(recovery.contains("starts"))
        assertTrue(WatchSafetyNetJob.wanted(c, token))
    }

    @Test fun staleJobTokenCannotAuthorizeOrCountAReplacementReservation() {
        val first = Peer("first")
        assertTrue(attach(first))
        val stale = requireNotNull(WatchSafetyNetJob.arm(c)).token
        WatchSafetyNetJob.cancel(c)
        first.die()
        assertTrue(attach(Peer("second")))
        val current = requireNotNull(WatchSafetyNetJob.arm(c)).token
        assertNotEquals(stale, current)
        safety.edit().putString("outcome", "contact remains unconfirmed").commit()
        val parameters = android.app.job.JobParameters::class.java.declaredConstructors
            .filter { !it.parameterTypes.contains(android.os.Parcel::class.java) }
            .maxBy { it.parameterCount }.apply { isAccessible = true }.let { constructor ->
                constructor.newInstance(*constructor.parameterTypes.map { type -> when (type) {
                    java.lang.Integer.TYPE -> WatchSafetyNetJob.ID
                    java.lang.Boolean.TYPE -> false
                    java.lang.Long.TYPE -> 0L
                    android.os.PersistableBundle::class.java -> android.os.PersistableBundle().apply { putString("token", stale) }
                    android.os.Bundle::class.java -> android.os.Bundle()
                    else -> null
                } }.toTypedArray()) as android.app.job.JobParameters
            }
        val service = org.robolectric.Robolectric.buildService(WatchSafetyNetJob::class.java).create().get()
        assertFalse(service.onStartJob(parameters))
        assertEquals(0, safety.getInt("checks", 0))
        assertEquals(current, WatchSafetyNetJob.arm(c)?.token)
        assertEquals(current, scheduler.getPendingJob(WatchSafetyNetJob.ID)?.extras?.getString("token"))
        assertEquals("contact remains unconfirmed", safety.getString("outcome", null))
    }

    @Test fun deliveredJobForStaleBootRetiresOnlyItsInvalidReservation() {
        assertTrue(attach(Peer("owner")))
        val stale = requireNotNull(WatchSafetyNetJob.arm(c)).token
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 8)
        val service = org.robolectric.Robolectric.buildService(WatchSafetyNetJob::class.java).create().get()
        assertFalse(service.onStartJob(jobParams(stale)))
        assertNull(WatchSafetyNetJob.arm(c))
        assertNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
        assertEquals(0, safety.getInt("checks", 0))
    }

    @Test fun restartRecoveryWithdrawsAtSafetyGraceWhenAutomaticReapplyTurnsOff() {
        ForegroundState.stopped()
        assertTrue(RestartRecoveryJob.eligible(c))
        Settings.Global.putInt(c.contentResolver, "adb_wifi_enabled", 0)
        c.getSharedPreferences("ui-state", 0).edit().putInt("restartRecoveryTries", 2).commit()
        WatchSafetyNetJob.attached(c)
        val service = org.robolectric.Robolectric.buildService(RestartRecoveryJob::class.java).create().get()
        assertTrue(service.onStartJob(restartJobParams()))
        awaitGraceEntry()
        c.getSharedPreferences("ui-state", 0).edit().putBoolean("autoReapply", false).commit()
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (c.getSharedPreferences("ui-state", 0).getInt("restartRecoveryTries", -1) == 2 && System.nanoTime() < until)
            Thread.sleep(10)
        assertEquals("the live JobService run withdraws and retires its retry count", 0,
            c.getSharedPreferences("ui-state", 0).getInt("restartRecoveryTries", -1))
        assertFalse(WatchClient.connected())
        assertEquals(0, Settings.Global.getInt(c.contentResolver, "adb_wifi_enabled", 0))
        assertFalse(c.getSharedPreferences("watch-evidence", 0).contains("starts"))
    }

    @Test fun terminalRestartRetryStillShowsReminderForUnresolvedEntry() {
        shadowOf(c).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(RestartRecoveryJob.eligible(c))
        val entry = Entry(
            Identity("demo.pending", 0, 10050, listOf("fixture"), 1, 1, 1),
            "Pending app", 256, true, TargetState.NEEDS_REAPPLY_BOOT, 1,
            "firmware", BootSession.current(c), true, invariantDigest = "fixture", settlingVerified = true
        )
        assertTrue(JournalStore(c).commit(entry))
        val now = android.os.SystemClock.elapsedRealtime()
        recovery.edit().putString("historyBoot", BootSession.current(c))
            .putString("starts", (1..6).map { now - it * 60_000L }.joinToString(","))
            .putString("safetyStarts", "").commit()
        assertFalse(WatchRecoveryJob.canAutomaticStart(c))
        wifiConnected()
        c.getSharedPreferences("ui-state", 0).edit().putInt("restartRecoveryTries", 2).commit()
        val service = org.robolectric.Robolectric.buildService(RestartRecoveryJob::class.java).create().get()
        assertTrue(service.onStartJob(restartJobParams()))
        val manager = c.getSystemService(NotificationManager::class.java)
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (manager.activeNotifications.none { it.notification.channelId == ReapplyNotification.CHANNEL } && System.nanoTime() < until)
            Thread.sleep(10)
        val notice = manager.activeNotifications.firstOrNull { it.notification.channelId == ReapplyNotification.CHANNEL }
        assertNotNull("terminal retry retains an actionable unresolved-work reminder", notice)
        assertEquals(0, c.getSharedPreferences("ui-state", 0).getInt("restartRecoveryTries", -1))
        assertEquals(TargetState.NEEDS_REAPPLY_BOOT, JournalStore(c).entries().single().state)
        assertFalse(WatchClient.connected())
    }

    @Test fun recoveryAdmissionUsesThreePerHourAndSixPerBootDayForEveryStarter() {
        assertEquals("wireless", WatchRecoveryJob.mode(c))
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        assertFalse(WatchRecoveryJob.admitAutomaticStart(c))
        ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(31))
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(61))
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(61))
        assertFalse(WatchRecoveryJob.admitAutomaticStart(c))
        assertNull(WatchRecoveryJob.episode(c))
        assertFalse(recovery.contains("deathBoot"))
        ShadowSystemClock.advanceBy(java.time.Duration.ofHours(1).plusSeconds(1))
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(61))
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(61))
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(61))
        assertFalse(WatchRecoveryJob.admitAutomaticStart(c))
    }

    private fun expiredJob(): JobInfo {
        val owner = Peer("one-off")
        assertTrue(attach(owner))
        owner.die()
        val token = requireNotNull(WatchRecoveryJob.episode(c)).token
        advanceWindow(30*60_000L)
        assertTrue(WatchRecoveryJob.wanted(c,token))
        advanceWindow(1)
        assertFalse(WatchRecoveryJob.recover(c,token) { true })
        assertNull(WatchRecoveryJob.episode(c))
        assertNull(scheduler.getPendingJob(WatchRecoveryJob.ID))
        return requireNotNull(scheduler.getPendingJob(WatchRecheck.ID))
    }

    @Test fun interruptedWaitCanResumeInANewProcessButDurableDebitIsFinal() {
        val job=expiredJob()
        val token=requireNotNull(job.extras.getString("token"))
        val key=requireNotNull(job.extras.getString("once"))
        val memory=WatchRecheck::class.java.getDeclaredField("active").apply { isAccessible=true }
        assertTrue(WatchRecheck.claim(c,key))
        assertFalse(WatchRecheck.claim(c,key))
        memory.set(null,null) // model loss of in-process state, keep every persisted preference
        assertTrue(WatchRecheck.claim(c,key))
        assertNull(WatchRecoveryJob.automaticBlock(c,true,token,key))
        assertTrue(WatchRecoveryJob.charged(c,key))
        memory.set(null,null)
        advanceWindow(61*60_000L)
        assertTrue(WatchRecoveryJob.canAutomaticStart(c))
        assertFalse(WatchRecheck.claim(c,key))
        assertFalse(WatchRecheck.current(c,key))
        assertEquals(1,recovery.getString("starts",null)!!.split(',').size)
    }

    private fun seedBudget(minutesAgo: List<Int>, safetyCount: Int) {
        val now=android.os.SystemClock.elapsedRealtime()
        val starts=minutesAgo.map{now-it*60_000L}
        recovery.edit().putString("historyBoot",BootSession.current(c)).putString("starts",starts.joinToString(","))
            .putString("safetyStarts",starts.takeLast(safetyCount).joinToString(",")).commit()
    }

    @Test fun exhaustedBudgetRequiresPriorContactAndOnlyTwoUnansweredExtensions() {
        advanceWindow(26*3_600_000L)
        seedBudget(listOf(200,180,160,115,90,60),2)
        assertEquals(WatchRecoveryJob.Reason.DAY,WatchRecoveryJob.automaticBlock(c,false)?.reason)
        WatchSafetyNetJob.attached(c)
        val before=recovery.all.toMap()
        repeat(100){assertTrue(WatchRecoveryJob.canAutomaticStart(c))}
        assertEquals(before,recovery.all)
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        assertFalse(WatchRecoveryJob.admitAutomaticStart(c))
        advanceWindow(2*3_600_000L-1)
        assertFalse(WatchRecoveryJob.canAutomaticStart(c))
        advanceWindow(1)
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        advanceWindow(4*3_600_000L)
        resetSafetyStatics()
        WatchSafetyNetJob.resume(c)
        assertFalse(WatchRecoveryJob.canAutomaticStart(c))
        assertEquals(2,recovery.getString("unansweredPaced",null)!!.split(',').size)
        val owner=Peer("reauthenticated")
        assertTrue(attach(owner))
        assertFalse(recovery.contains("unansweredPaced"))
        owner.die()
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
    }

    @Test fun absoluteCeilingsSurviveNewContactsAndReleaseOnTheRollingBoundary() {
        advanceWindow(26*3_600_000L)
        WatchSafetyNetJob.attached(c)
        seedBudget(listOf(1439,1360,1320,1250,1190,1130,1050,940,850,760,630,520,300),0)
        assertFalse(WatchRecoveryJob.canAutomaticStart(c))
        advanceWindow(59_999)
        assertFalse(WatchRecoveryJob.canAutomaticStart(c))
        advanceWindow(1)
        assertTrue(WatchRecoveryJob.canAutomaticStart(c))
        seedBudget(listOf(1439,1300,1200,1100,900,750,500,300),8)
        assertFalse(WatchRecoveryJob.canAutomaticStart(c))
        advanceWindow(60_000)
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
    }

    @Test fun slowAdmissionCannotOutliveConsentUsbOrBoot() {
        advanceWindow(26*3_600_000L)
        WatchSafetyNetJob.attached(c)
        seedBudget(listOf(200,180,160,115,90,60),2)
        val token=requireNotNull(WatchSafetyNetJob.arm(c)).token
        assertNull(WatchRecoveryJob.automaticBlock(c,false,token))
        usb(0)
        assertNotNull(WatchRecoveryJob.automaticBlock(c,true,token))
        usb(1)
        BackgroundWatch.set(c,false)
        assertNotNull(WatchRecoveryJob.automaticBlock(c,true,token))
        WatchRecoveryJob.cancel(c)
        BackgroundWatch.set(c,true)
        assertNotNull(WatchRecoveryJob.automaticBlock(c,true,token))
        Settings.Global.putInt(c.contentResolver,Settings.Global.BOOT_COUNT,8)
        assertNotNull(WatchRecoveryJob.automaticBlock(c,true,token))
        assertFalse(recovery.contains("unansweredPaced"))
    }

    @Test fun dailyBlockWithinLifetimeKeepsTheConfirmedRequest() {
        advanceWindow(26*3_600_000L)
        val now=android.os.SystemClock.elapsedRealtime()
        val owner=Peer("recent-day")
        assertTrue(attach(owner))
        owner.die()
        val token=requireNotNull(WatchRecoveryJob.episode(c)).token
        val starts=listOf(now-86_400_000L+10_000L,now-18*3_600_000L,now-12*3_600_000L,
            now-8*3_600_000L,now-5*3_600_000L,now-600_000L)
        recovery.edit().putString("historyBoot",BootSession.current(c)).putString("starts",starts.joinToString(","))
            .putString("safetyStarts",starts.takeLast(3).joinToString(",")).commit()
        assertEquals(WatchRecoveryJob.Reason.DAY,WatchRecoveryJob.automaticBlock(c,false)?.reason)
        assertTrue(WatchRecoveryJob.recover(c,token){true})
        assertTrue(WatchRecoveryJob.wanted(c,token))
        assertNull(scheduler.getPendingJob(WatchRecheck.ID))
        advanceWindow(10_000L)
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        assertEquals(1,WatchRecoveryJob.episode(c)?.tries)
    }

    @Test fun unconfirmedRecheckCannotChargeAgainstNewConfirmationOrRetiredArm() {
        val job=expiredJob()
        val token=requireNotNull(job.extras.getString("token"))
        val key=requireNotNull(job.extras.getString("once"))
        assertTrue(WatchRecheck.claim(c,key))
        val owner=Peer("replacement")
        assertTrue(attach(owner))
        owner.die()
        val request=requireNotNull(WatchRecoveryJob.episode(c))
        assertEquals(WatchRecoveryJob.Reason.INELIGIBLE,WatchRecoveryJob.automaticBlock(c,true,token,key)?.reason)
        assertFalse(recovery.contains("starts"))
        assertEquals(request,WatchRecoveryJob.episode(c))
        WatchRecoveryJob.cancel(c)
        assertEquals(WatchRecoveryJob.Reason.INELIGIBLE,WatchRecoveryJob.automaticBlock(c,true,token,key)?.reason)
        assertFalse(recovery.contains("starts"))
    }

    @Test fun onceAfterLongWifiWaitRespectsStricterQuotaAndKeepsPeriodic() {
        WatchSafetyNetJob.attached(c)
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        val history = recovery.getString("starts",null)
        val job = expiredJob()
        assertNotNull(job.requiredNetwork)
        assertFalse(job.isPeriodic || job.isPersisted)
        assertTrue(job.minLatencyMillis in 1_799_900L..1_800_000L)
        assertNotNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
        assertEquals(history,recovery.getString("starts",null))
        assertEquals(WatchRecoveryJob.Reason.UNCONFIRMED_HOUR,WatchRecoveryJob.automaticBlock(c,false)?.reason)
        val key=requireNotNull(job.extras.getString("once"))
        assertTrue(WatchRecheck.claim(c,key))
        assertFalse(WatchRecheck.claim(c,key))
        WatchRecheck.finish(c,key,false)
        assertFalse(WatchRecheck.claim(c,key))
        assertFalse(WatchRecheck.current(c,key))
    }


    @Test fun reconnectBeforeClaimStillCancelsPendingOneOff() {
        val job=expiredJob()
        val key=requireNotNull(job.extras.getString("once"))
        assertTrue(attach(Peer("early-back")))
        assertNull(scheduler.getPendingJob(WatchRecheck.ID))
        assertFalse(WatchRecheck.claim(c,key))
        assertFalse(recovery.contains("starts"))
        assertNotNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
    }


    @Test fun contactBetweenClaimAndWorkerEntryStillResumesBootWithoutLaunching() {
        val job=expiredJob()
        val token=requireNotNull(job.extras.getString("token"))
        val key=requireNotNull(job.extras.getString("once"))
        val follow=c.getSharedPreferences("restart-follow-up",0)
        follow.edit().clear().putLong("start",android.os.SystemClock.elapsedRealtime()-30*60_000L)
            .putString("boot",BootSession.current(c)).putString("mode","wireless").commit()
        assertNotNull(BootFollowUp.active(c))
        assertTrue(WatchRecheck.claim(c,key))
        assertTrue(attach(Peer("returned")))
        assertFalse(WatchRecheck.current(c,key))
        assertNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        WatchSafetyNetJob.check(c,token,key){true}
        assertNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertTrue(follow.getBoolean("resumed",false))
        assertFalse(recovery.contains("starts"))
    }

    @Test fun onceStaleJobCannotConsumeOrCancelTheNewOne() {
        val old=expiredJob()
        val oldKey=requireNotNull(old.extras.getString("once"))
        val job=expiredJob()
        val key=requireNotNull(job.extras.getString("once"))
        assertNotEquals(oldKey,key)
        val service=org.robolectric.Robolectric.buildService(WatchSafetyNetJob::class.java).create().get()
        assertFalse(service.onStartJob(restartJobParams(old)))
        WatchRecheck.finish(c,oldKey,true)
        assertTrue(WatchRecheck.claim(c,key))
        assertFalse(service.onStopJob(restartJobParams(old)))
        assertTrue(WatchRecheck.current(c,key))
        assertTrue(attach(Peer("back")))
        assertFalse(WatchRecheck.current(c,key))
        // This worker already claimed the job. Attach must not cancel its running callback.
        assertEquals(key,scheduler.getPendingJob(WatchRecheck.ID)?.extras?.getString("once"))
        assertFalse(WatchRecheck.claim(c,key))
        assertFalse(service.onStartJob(restartJobParams(job)))
        assertFalse(recovery.contains("starts"))
    }

    @Test fun onceRetiresWhenWatchIsOffOrBootChanges() {
        val job=expiredJob()
        val service=org.robolectric.Robolectric.buildService(WatchSafetyNetJob::class.java).create().get()
        Settings.Global.putInt(c.contentResolver,Settings.Global.BOOT_COUNT,8)
        assertFalse(service.onStartJob(restartJobParams(job)))
        assertFalse(recovery.contains("starts"))
        val fresh=expiredJob()
        BackgroundWatch.set(c,false)
        assertFalse(service.onStartJob(restartJobParams(fresh)))
        assertNull(scheduler.getPendingJob(WatchRecheck.ID))
        assertFalse(recovery.contains("starts"))
    }

    @Test fun onceCancelledDuringGraceDoesNotRearmOrSpend() {
        val job=expiredJob()
        wifiConnected()
        val service=org.robolectric.Robolectric.buildService(WatchSafetyNetJob::class.java).create().get()
        assertTrue(service.onStartJob(restartJobParams(job)))
        awaitGraceEntry()
        assertFalse(service.onStopJob(restartJobParams(job)))
        assertFalse(service.onStartJob(restartJobParams(job)))
        advanceWindow(WatchSafetyNetJob.CONTACT_GRACE+1)
        Thread.sleep(1100)
        assertFalse(recovery.contains("starts"))
        assertNotNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
    }

    @Test fun expiredThreeTryDeathEpisodeIsCleanedAndUnconfirmedArmGetsOneLaunchPerHour() {
        ShadowSystemClock.advanceBy(java.time.Duration.ofHours(3))
        val peer = Peer("owner")
        assertTrue(attach(peer))
        val arm = requireNotNull(WatchSafetyNetJob.arm(c))
        peer.die()
        val episode = requireNotNull(WatchRecoveryJob.episode(c))
        val now = android.os.SystemClock.elapsedRealtime()
        recovery.edit().putInt("tries", 3).putString("historyBoot", BootSession.current(c))
            .putString("starts", listOf(now - 2 * 60 * 60_000L, now - 2 * 60 * 60_000L + 30_000, now - 2 * 60 * 60_000L + 90_000).joinToString(","))
            .putString("safetyStarts", "").commit()
        ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(31))
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        assertNull("expired confirmed-death request is cleared", WatchRecoveryJob.episode(c))
        assertEquals(arm.token, WatchSafetyNetJob.arm(c)?.token)
        ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(15))
        assertFalse("unconfirmed path is capped at one launch per hour", WatchRecoveryJob.admitAutomaticStart(c))
        assertEquals(4, recovery.getString("starts", "").orEmpty().split(',').count { it.isNotBlank() })
        assertEquals(1, recovery.getString("safetyStarts", "").orEmpty().split(',').count { it.isNotBlank() })
        assertNotEquals("expired episode token is not retained", episode.token, WatchRecoveryJob.episode(c)?.token)
    }

    @Test fun confirmedDeathCanUseSharedBudgetAfterUnconfirmedDailyReserveIsExhausted() {
        val owner = Peer("owner")
        assertTrue(attach(owner))
        repeat(3) { index ->
            assertTrue("unconfirmed admission $index", WatchRecoveryJob.admitAutomaticStart(c))
            if (index < 2) ShadowSystemClock.advanceBy(java.time.Duration.ofHours(1).plusSeconds(1))
        }
        assertEquals(3, recovery.getString("safetyStarts", "").orEmpty().split(',').count { it.isNotBlank() })
        owner.die()
        assertNotNull(WatchRecoveryJob.episode(c))
        ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(61))
        assertTrue("confirmed-death recovery is not blocked by the unconfirmed-only subcap", WatchRecoveryJob.admitAutomaticStart(c))
        assertEquals(4, recovery.getString("starts", "").orEmpty().split(',').count { it.isNotBlank() })
        assertEquals(3, recovery.getString("safetyStarts", "").orEmpty().split(',').count { it.isNotBlank() })
    }

    @Test fun modeCancellationClearsSafetyReservationAndScheduledJob() {
        val owner = Peer("owner")
        assertTrue(attach(owner))
        assertNotNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
        ShizukuStart.choose(c, true)
        assertNull(WatchSafetyNetJob.arm(c))
        assertNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
        owner.die()
        ShizukuStart.choose(c, false)
        assertTrue(attach(Peer("owner-two")))
        BackgroundWatch.set(c, false)
        assertNull(WatchSafetyNetJob.arm(c))
        assertNull(scheduler.getPendingJob(WatchSafetyNetJob.ID))
    }
}

private class SafetyBinderTransport : Binder() {
    init { attachInterface(null, WatchProtocol.DESCRIPTOR) }

}
