package app.bluedotoff

import android.app.Application
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.bluedotoff.adb.PcStart
import app.bluedotoff.adb.ShizukuStart
import app.bluedotoff.adb.WatchClient
import app.bluedotoff.adb.WatchProtocol
import app.bluedotoff.adb.WirelessControls
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import rikka.shizuku.Shizuku

/** No real transport or job execution: exercise the production death callback, durable requests,
 * user cancellation and shared admission policy with authenticated local Binder fixtures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class WatchRecoveryJobTest {
    private val c get() = ApplicationProvider.getApplicationContext<Application>().also {
        it.applicationInfo.sourceDir = "/data/app/fixture/base.apk"
    }
    private val scheduler get() = c.getSystemService(JobScheduler::class.java)
    private val recovery get() = c.getSharedPreferences("watch-recovery", Context.MODE_PRIVATE)
    private fun usb(value: Int) = Settings.Global.putInt(c.contentResolver, Settings.Global.ADB_ENABLED, value)
    private fun advance(ms: Long) = ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
    private fun episode() = requireNotNull(WatchRecoveryJob.episode(c))
    private fun job() = scheduler.getPendingJob(WatchRecoveryJob.ID)
    private fun installShizuku() = shadowOf(c.packageManager).installPackage(PackageInfo().apply {
        packageName = ShizukuStart.PACKAGE
        applicationInfo = ApplicationInfo().apply { packageName = ShizukuStart.PACKAGE }
    })
    private fun jobParams(token: String): JobParameters {
        val constructor = JobParameters::class.java.declaredConstructors
            .filter { !it.parameterTypes.contains(Parcel::class.java) }.maxBy { it.parameterCount }
            .apply { isAccessible = true }
        val args = constructor.parameterTypes.map { type ->
            when (type) {
                java.lang.Integer.TYPE -> WatchRecoveryJob.ID
                java.lang.Boolean.TYPE -> false
                java.lang.Long.TYPE -> 0L
                PersistableBundle::class.java -> PersistableBundle().apply { putString("token", token) }
                Bundle::class.java -> Bundle()
                else -> null
            }
        }.toTypedArray()
        return constructor.newInstance(*args) as JobParameters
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

    private class Transport : Binder() {
        init { attachInterface(null, WatchProtocol.DESCRIPTOR) }
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface(WatchProtocol.DESCRIPTOR)
            data.readString()
            reply!!.writeNoException()
            reply.writeString("{}")
            return true
        }
    }
    private class Peer(val id: String, transport: Transport = Transport()) : IBinder by transport {
        private var alive = true
        val recipients = mutableListOf<IBinder.DeathRecipient>()
        override fun isBinderAlive() = alive
        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) { recipients += recipient }
        override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int) = recipients.remove(recipient)
        fun die() {
            check(alive)
            alive = false
            check(recipients.isNotEmpty())
            recipients.toList().forEach { it.binderDied() }
        }
    }
    private fun attach(peer: Peer, singleton: Boolean = false) {
        val profile = JSONObject().put("pid", 100).put("uid", 2000).put("selinux", "u:r:shell:s0")
            .put("abiVerified", true).put("historyAbiVerified", true).put("indicatorAbiVerified", true)
            .put("fingerprint", Build.FINGERPRINT).put("oneUi", "90000").put("profileId", "fixture")
            .put("watchProtocol", 1).put("watchId", peer.id)
            .put("appUpdatedAt", c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime)
        if (singleton) profile.put("ownerLock","abstract-v1").put("startAttempt",peer.id)
        assertTrue(WatchClient.attach(c, peer, profile, c.applicationInfo.sourceDir, BuildConfig.VERSION_CODE.toLong()))
    }
    private fun death(id: String = "owner"): Peer = Peer(id).also { attach(it); it.die() }

    @Before fun prepare() {
        ForegroundState.stopped()
        LifecycleEvents.widget = null
        LifecycleEvents.listener = null
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 7)
        usb(1)
        shadowOf(c).grantPermissions(WirelessControls.PERMISSION)
        BackgroundWatch.set(c, true)
        WirelessControls(c).setConsent(true)
        scheduler.cancelAll()
        recovery.edit().clear().commit()
    }
    @After fun cleanup() {
        BackgroundWatch.set(c, false)
        WatchClient.stopNow(c)
        scheduler.cancelAll()
        ForegroundState.stopped()
        LifecycleEvents.widget = null
        LifecycleEvents.listener = null
    }

    @Test fun onlyCurrentOwnersRealDeathSchedulesAndStaleCallbackCannotReplaceItsSuccessor() {
        val old = death("old")
        val first = episode()
        assertEquals(first.token, requireNotNull(job()).extras.getString("token"))
        old.recipients.single().binderDied()
        assertEquals("duplicate death cannot refresh the episode", first, episode())

        val replacement = Peer("replacement")
        attach(replacement)
        assertNull(WatchRecoveryJob.episode(c))
        assertNull(job())
        old.recipients.single().binderDied()
        assertTrue(WatchClient.available(c))
        assertNull(job())
        replacement.die()
        val second = episode()
        assertNotEquals(first.token, second.token)
        old.recipients.single().binderDied()
        assertEquals(second, episode())
    }

    @Test fun missingContactAndStartupFailureDoNotInventAConfirmedDeath() {
        BackgroundWatch.running(c)
        WatchClient.initialize(c)
        WatchClient.startupFailed(c)
        WatchRecoveryJob.resume(c)
        assertNull(WatchRecoveryJob.episode(c))
        assertNull(job())
        assertFalse(recovery.contains("deathBoot"))
    }

    @Test fun eligibilityRequiresWatchUsbAndConsentAndNeverUsesManualPcMode() {
        assertEquals("wireless", WatchRecoveryJob.mode(c))
        usb(0)
        WatchRecoveryJob.died(c)
        assertNull("explicit USB OFF refuses a recovery request", WatchRecoveryJob.mode(c))
        assertNull(job())
        usb(1)
        BackgroundWatch.set(c, false)
        assertNull(WatchRecoveryJob.mode(c))
        WatchRecoveryJob.died(c)
        assertNull(job())
        BackgroundWatch.set(c, true)
        WirelessControls(c).setConsent(false)
        assertNull(WatchRecoveryJob.mode(c))
        WatchRecoveryJob.died(c)
        assertNull(job())
        WirelessControls(c).setConsent(true)
        shadowOf(c).denyPermissions(WirelessControls.PERMISSION)
        assertNull(WatchRecoveryJob.mode(c))
        WatchRecoveryJob.died(c)
        assertNull(job())
        shadowOf(c).grantPermissions(WirelessControls.PERMISSION)
        PcStart.choose(c, true)
        assertNull(WatchRecoveryJob.mode(c))
        WatchRecoveryJob.died(c)
        assertNull(job())
    }

    @Test fun watchRecoveryIgnoresAutoReapplyAndOnlyWirelessJobsRequireWifi() {
        c.getSharedPreferences("ui-state", 0).edit().putBoolean("autoReapply", false).commit()
        assertFalse(RestartRecoveryJob.eligible(c))
        death("wireless")
        val network = requireNotNull(requireNotNull(job()).requiredNetwork)
        assertTrue(network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        assertFalse(network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertFalse(network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
        ShizukuStart.choose(c, true)
        WirelessControls(c).setConsent(false)
        shadowOf(c).denyPermissions(WirelessControls.PERMISSION)
        Settings.Global.putInt(c.contentResolver, "wifi_on", 0)
        death("shizuku")
        assertEquals("shizuku", episode().mode)
        assertNull(requireNotNull(job()).requiredNetwork)
        assertTrue(WatchRecoveryJob.wanted(c, episode().token))
    }

    @Test fun userSettingChangesInvalidateAndCancelTheQueuedEpisode() {
        fun pending(id: String): String = death(id).let { episode().token }
        fun cancelled(token: String) {
            assertFalse(WatchRecoveryJob.wanted(c, token))
            assertNull(WatchRecoveryJob.episode(c))
            assertNull(job())
        }
        pending("watch-off").also { BackgroundWatch.set(c, false); cancelled(it) }
        BackgroundWatch.set(c, true)
        pending("pc").also { PcStart.choose(c, true); cancelled(it) }
        PcStart.choose(c, false)
        pending("consent").also { WirelessControls(c).setConsent(false); cancelled(it) }
        WirelessControls(c).setConsent(true)
        pending("usb").also { usb(0); WatchClient.usbMayBeBack(c); cancelled(it) }
        usb(1)
        pending("shizuku-switch").also { ShizukuStart.choose(c, true); cancelled(it) }
    }

    @Test fun sameBootResumePreservesSavedTokenAndCountInsteadOfStartingANewEpisode() {
        death()
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        val saved = episode()
        scheduler.cancel(WatchRecoveryJob.ID)
        // Another Context reading durable preferences models a revived app without inventing a death.
        val revived = c.createPackageContext(c.packageName, 0)
        WatchRecoveryJob.resume(revived)
        assertEquals(saved, WatchRecoveryJob.episode(revived))
        // Robolectric keeps a scheduler shadow per Context; inspect the scheduler that resume used.
        val revivedScheduler = revived.getSystemService(JobScheduler::class.java)
        assertEquals(saved.token, requireNotNull(revivedScheduler.getPendingJob(WatchRecoveryJob.ID)).extras.getString("token"))
        WatchRecoveryJob.resume(revived)
        assertEquals(saved, episode())
        assertEquals(saved.token, requireNotNull(revivedScheduler.getPendingJob(WatchRecoveryJob.ID)).extras.getString("token"))
        assertFalse("a recreated caller still owes the retry gap", WatchRecoveryJob.admitAutomaticStart(revived))
        revivedScheduler.cancel(WatchRecoveryJob.ID)
    }

    @Test fun rebootInvalidatesTheDeathRequestInsteadOfReplacingBootRecovery() {
        death()
        val token = episode().token
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        RestartRecoveryJob.schedule(c).getOrThrow()
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 8)
        assertFalse(WatchRecoveryJob.wanted(c, token))
        WatchRecoveryJob.resume(c)
        assertNull(job())
        assertNull(WatchRecoveryJob.episode(c))
        assertNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertTrue("old-boot death quota cannot refuse the new boot starter", WatchRecoveryJob.admitAutomaticStart(c))
    }

    @Test fun stoppedAndSupersededRunsCannotConsumeBudgetOrEraseCurrentRequest() {
        death("old")
        val old = episode().token
        assertFalse(WatchRecoveryJob.recover(c, old) { false })
        assertEquals(0, episode().tries)
        death("new")
        val current = episode()
        assertFalse(WatchRecoveryJob.recover(c, old) { true })
        assertEquals(current, episode())
        assertEquals(current.token, requireNotNull(job()).extras.getString("token"))
        assertFalse(recovery.contains("starts"))
    }

    @Test fun repeatedSuccessfulAttachmentsAndDeathsCannotResetTheHourlyStartLimit() {
        death("first")
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        assertFalse(WatchRecoveryJob.admitAutomaticStart(c))
        advance(30_000)
        death("second")
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        advance(59_999)
        assertFalse(WatchRecoveryJob.admitAutomaticStart(c))
        advance(1)
        death("third")
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        advance(120_000)
        death("fourth")
        val fourth = episode().token
        assertFalse(WatchRecoveryJob.admitAutomaticStart(c))
        assertFalse(WatchRecoveryJob.recover(c, fourth) { true })
        assertNull(job())
        assertEquals("limit reached", recovery.getString("outcome", null))
    }

    @Test fun otherAutomaticStartersSharePersistedBudgetEvenAfterPendingEpisodeEnds() {
        death()
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        WatchRecoveryJob.attached(c)
        assertNull(WatchRecoveryJob.episode(c))
        val revived = c.createPackageContext(c.packageName, 0)
        advance(30_000)
        assertTrue("the existing boot/Shizuku caller uses the same admission", WatchRecoveryJob.admitAutomaticStart(revived))
        advance(120_000)
        assertTrue(WatchRecoveryJob.admitAutomaticStart(revived))
        advance(120_000)
        assertFalse("absence of a pending death job cannot bypass the global count", WatchRecoveryJob.admitAutomaticStart(revived))
        assertEquals(3, recovery.getString("starts", "")!!.split(',').size)
    }

    @Test fun unavailableShizukuDoesNotSpendAnActualLaunchAttempt() {
        installShizuku()
        ShizukuStart.choose(c, true)
        death()
        assertEquals(ShizukuStart.State.OFF, ShizukuStart.state(c))
        assertFalse(WatchClient.ensureStarted(c, afterRestart = true))
        assertEquals(0, episode().tries)
        assertFalse(recovery.contains("starts"))
        assertEquals(0, Settings.Global.getInt(c.contentResolver, "adb_wifi_enabled", 0))
        val token = episode().token
        assertTrue("the bounded death episode must survive a temporarily unavailable starter",
            WatchRecoveryJob.recover(c, token) { true })
        assertEquals(token, episode().token)
        assertEquals(token, requireNotNull(job()).extras.getString("token"))
        assertEquals(0, episode().tries)
        assertFalse(recovery.contains("starts"))
        assertEquals(BootSession.current(c), recovery.getString("deathBoot", null))
    }

    @Test fun missingShizukuEndsTheRequestWithoutSpendingATransportAttempt() {
        ShizukuStart.choose(c, true)
        death()
        assertEquals(ShizukuStart.State.MISSING, ShizukuStart.state(c))
        val token = episode().token
        assertFalse(WatchRecoveryJob.recover(c, token) { true })
        assertNull(WatchRecoveryJob.episode(c))
        assertNull(job())
        assertFalse(recovery.contains("starts"))
        assertEquals("starter unavailable", recovery.getString("outcome", null))
    }

    @Test fun expiredEpisodeStopsButRecentLaunchHistorySurvivesUntilItsHourPasses() {
        death()
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        val old = episode().token
        advance(30 * 60_000L + 1)
        WatchRecoveryJob.resume(c)
        assertFalse(WatchRecoveryJob.wanted(c, old))
        assertNull(job())
        assertTrue(recovery.contains("starts"))
        advance(30 * 60_000L)
        death("later")
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        assertEquals("the previous hour remains in the separate daily history", 2, recovery.getString("starts", "")!!.split(',').size)
        assertTrue(WatchRecoveryJob.automaticBudgetReport(c).contains("hour 1/3, 24h 2/6"))
    }

    @Test fun wirelessAutomaticQuotaRefusalClearsCooldownAndRecordsTheActualGate() {
        wifiConnected()
        death()
        repeat(3) {
            if (it > 0) advance(120_000)
            assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        }
        advance(120_000)
        val lastStart = WatchClient::class.java.getDeclaredField("lastStart").apply { isAccessible = true }
        lastStart.setLong(WatchClient, 0L)
        val starts = recovery.getString("starts", null)
        assertFalse(WatchClient.ensureStarted(c, afterRestart = true))
        assertEquals("quota denial must not delay a subsequent foreground start", 0L, lastStart.getLong(WatchClient))
        assertEquals(starts, recovery.getString("starts", null))
        val evidence = WatchEvidence.report(c)
        assertTrue(evidence, evidence.contains("AUTO_RECOVERY_PAUSED"))
        assertEquals("no wireless lease should open", 0, Settings.Global.getInt(c.contentResolver, "adb_wifi_enabled", 0))
    }

    @Test fun systemStopClearsExpiredTokenAndReportsAnInactiveRequest() {
        death()
        val token = episode().token
        val service = Robolectric.buildService(WatchRecoveryJob::class.java).create().get()
        WatchRecoveryJob.resume(service)
        val serviceScheduler = service.getSystemService(JobScheduler::class.java)
        assertEquals(token, requireNotNull(serviceScheduler.getPendingJob(WatchRecoveryJob.ID)).extras.getString("token"))
        val params = jobParams(token)
        advance(30 * 60_000L + 1)
        assertTrue("expired stored requests are already inactive before their stop callback",
            WatchRecoveryJob.report(c).contains("request active false"))
        assertFalse(service.onStopJob(params))
        assertNull(WatchRecoveryJob.episode(c))
        assertNull(serviceScheduler.getPendingJob(WatchRecoveryJob.ID))
        assertEquals("cancelled", recovery.getString("outcome", null))
        assertTrue(WatchRecoveryJob.report(c).contains("request active false"))
    }

    @Test fun lateSystemStopOfExpiredOwnerCannotEraseTheNewRecoveryToken() {
        death("old")
        val old = episode().token
        val params = jobParams(old)
        advance(30 * 60_000L + 1)
        death("new")
        val fresh = episode()
        val service = Robolectric.buildService(WatchRecoveryJob::class.java).create().get()
        WatchRecoveryJob.resume(service)
        val serviceScheduler = service.getSystemService(JobScheduler::class.java)
        assertFalse(service.onStopJob(params))
        assertEquals(fresh, episode())
        assertEquals(fresh.token, requireNotNull(serviceScheduler.getPendingJob(WatchRecoveryJob.ID)).extras.getString("token"))
        assertTrue(WatchRecoveryJob.wanted(c, fresh.token))
        assertTrue(WatchRecoveryJob.report(c).contains("request active true"))
        serviceScheduler.cancel(WatchRecoveryJob.ID)
    }

    @Test fun attachmentAfterRebootCancelsOldDeathRequestWithoutClaimingItsRecovery() {
        death("before-boot")
        assertTrue(WatchRecoveryJob.admitAutomaticStart(c))
        val old = episode()
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 8)
        attach(Peer("after-boot"))
        assertTrue(WatchClient.available(c))
        assertNull(WatchRecoveryJob.episode(c))
        assertNull(job())
        assertEquals("cancelled", recovery.getString("outcome", null))
        assertEquals("the old episode keeps its original boot identity", old.boot, recovery.getString("boot", null))
        val report = WatchRecoveryJob.report(c)
        assertTrue(report, report.contains("cancelled (previous boot)"))
        assertTrue(report, report.contains("request active false"))
        assertFalse(report, report.contains("connected (previous boot)"))
    }

    @Test fun genuineDeathDuringUnknownUsbKeepsTheSameRequestUntilUsbCanBeReadOn() {
        val owner = Peer("unknown-at-death")
        attach(owner)
        usb(-1)
        owner.die()
        val saved = episode()
        assertEquals("wireless", saved.mode)
        assertEquals(saved.token, requireNotNull(job()).extras.getString("token"))
        assertTrue(WatchRecoveryJob.recover(c, saved.token) { true })
        assertFalse("UNKNOWN cannot authorize a transport", WatchRecoveryJob.admitAutomaticStart(c))
        assertEquals(saved, episode())
        assertFalse(recovery.contains("starts"))
        usb(1)
        WatchClient.usbMayBeBack(c)
        WatchRecoveryJob.resume(c)
        assertEquals(saved, episode())
        assertTrue(WatchRecoveryJob.wanted(c, saved.token))
        assertTrue("the same saved request can now admit a start", WatchRecoveryJob.admitAutomaticStart(c))
        assertEquals(1, episode().tries)
    }

    @Test fun unknownUsbAtProcessResumeDoesNotErasePendingDeathOrSpendAnAttempt() {
        death()
        val saved = episode()
        usb(-1)
        scheduler.cancel(WatchRecoveryJob.ID)
        val revived = c.createPackageContext(c.packageName, 0)
        WatchRecoveryJob.resume(revived)
        val revivedScheduler = revived.getSystemService(JobScheduler::class.java)
        try {
            assertEquals(saved, WatchRecoveryJob.episode(revived))
            assertEquals(saved.token, requireNotNull(revivedScheduler.getPendingJob(WatchRecoveryJob.ID)).extras.getString("token"))
            assertTrue(WatchRecoveryJob.recover(revived, saved.token) { true })
            assertFalse(WatchRecoveryJob.admitAutomaticStart(revived))
            assertEquals(0, episode().tries)
            assertFalse(recovery.contains("starts"))
        } finally { revivedScheduler.cancel(WatchRecoveryJob.ID) }
    }

    @Test fun anExplicitUsbOffEndsTheUnknownWaitAndTurningUsbOnCannotReviveIt() {
        death()
        val token = episode().token
        usb(-1)
        assertTrue(WatchRecoveryJob.recover(c, token) { true })
        assertEquals(token, episode().token)
        usb(0)
        WatchClient.usbMayBeBack(c)
        assertNull(WatchRecoveryJob.episode(c))
        assertNull(job())
        usb(1)
        WatchClient.usbMayBeBack(c)
        WatchRecoveryJob.resume(c)
        assertNull(WatchRecoveryJob.episode(c))
        assertNull(job())
        assertFalse(WatchRecoveryJob.wanted(c, token))
        assertFalse(recovery.contains("starts"))
    }

    @Test fun anUnknownWaitExpiresAfterThirtyMinutesWithoutEverStartingATransport() {
        death()
        val token = episode().token
        usb(-1)
        assertTrue(WatchRecoveryJob.recover(c, token) { true })
        advance(30 * 60_000L + 1)
        assertFalse(WatchRecoveryJob.recover(c, token) { true })
        assertNull(WatchRecoveryJob.episode(c))
        assertNull(job())
        assertFalse(recovery.contains("starts"))
        assertEquals("cancelled", recovery.getString("outcome", null))
    }

    @Implements(value = Shizuku::class, isInAndroidSdk = false)
    class ChangingShizuku {
        companion object {
            @Volatile var ready = false
            var onBind: ((ServiceConnection) -> Unit)? = null
            val binds = AtomicInteger()
            val unbinds = AtomicInteger()
            @JvmStatic @Implementation fun pingBinder() = ready
            @JvmStatic @Implementation fun isPreV11() = false
            @JvmStatic @Implementation fun getVersion() = 12
            @JvmStatic @Implementation fun getUid() = 2000
            @JvmStatic @Implementation fun checkSelfPermission() = PackageManager.PERMISSION_GRANTED
            @JvmStatic @Implementation
            fun bindUserService(args: Shizuku.UserServiceArgs, connection: ServiceConnection) {
                binds.incrementAndGet()
                requireNotNull(onBind).invoke(connection)
            }
            @JvmStatic @Implementation
            fun unbindUserService(args: Shizuku.UserServiceArgs, connection: ServiceConnection, remove: Boolean) {
                unbinds.incrementAndGet()
            }
        }
    }

    @Test
    @Config(shadows = [ChangingShizuku::class], instrumentedPackages = ["rikka.shizuku"])
    fun unavailableShizukuThenReadyWithinCooldownStillRecoversThroughTheSavedDeathJob() {
        installShizuku()
        ChangingShizuku.ready = false
        ChangingShizuku.binds.set(0)
        ChangingShizuku.unbinds.set(0)
        c.getSharedPreferences("ui-state", 0).edit().putBoolean("autoReapply", false).commit()
        ShizukuStart.choose(c, true)
        death("shizuku-off")
        val token = episode().token
        advance(1_000)
        val lastStart = WatchClient::class.java.getDeclaredField("lastStart").apply { isAccessible = true }
        lastStart.setLong(WatchClient, SystemClock.elapsedRealtime())
        assertEquals(ShizukuStart.State.OFF, ShizukuStart.state(c))
        assertTrue(WatchRecoveryJob.recover(c, token) { true })
        assertEquals(token, episode().token)
        assertEquals(0, episode().tries)
        assertFalse(recovery.contains("starts"))

        ChangingShizuku.ready = true
        assertEquals("the actual external API shadow must switch to READY", ShizukuStart.State.READY, ShizukuStart.state(c))
        assertTrue("the early READY/cooldown visit must retain a retry", WatchRecoveryJob.recover(c, token) { true })
        assertEquals(token, requireNotNull(job()).extras.getString("token"))
        assertEquals(0, ChangingShizuku.binds.get())
        assertEquals(0, episode().tries)
        advance(30_000)
        val transactions = AtomicInteger()
        val starter = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                transactions.incrementAndGet()
                // The helper's normal authenticated attachment completes the actual ensureStarted handshake.
                attach(Peer("shizuku-recovered"))
                reply!!.writeInt(0)
                return true
            }
        }
        ChangingShizuku.onBind = { connection ->
            connection.onServiceConnected(ComponentName(c.packageName, "FixtureStarter"), starter)
        }
        val task = FutureTask { WatchRecoveryJob.recover(c, token) { true } }
        val thread = Thread(task, "test-shizuku-ready-recovery")
        thread.start()
        try {
            assertFalse("a completed recovery needs no further retry", task.get(8, TimeUnit.SECONDS))
        } finally {
            if (!task.isDone) { task.cancel(true); thread.interrupt() }
            thread.join(1_000)
            ChangingShizuku.onBind = null
        }
        assertFalse(thread.isAlive)
        assertEquals(1, ChangingShizuku.binds.get())
        assertEquals(1, ChangingShizuku.unbinds.get())
        assertEquals(1, transactions.get())
        assertTrue(WatchClient.available(c))
        assertNull(WatchRecoveryJob.episode(c))
        assertNull(job())
        assertEquals(1, recovery.getString("starts", "")!!.split(',').size)
        assertEquals(0, Settings.Global.getInt(c.contentResolver, "adb_wifi_enabled", 0))
    }

    private fun fresh()=Peer(java.util.UUID.randomUUID().toString())
    @Test @Config(shadows = [ChangingShizuku::class], instrumentedPackages = ["rikka.shizuku"])
    fun freshRecheckRestoresMissingBootWithoutWaitingForPeriodic()=delivery(true,false)
    @Test @Config(shadows = [ChangingShizuku::class], instrumentedPackages = ["rikka.shizuku"])
    fun periodicAloneResumesMissingBoot()=delivery(false,false)
    @Test @Config(shadows = [ChangingShizuku::class], instrumentedPackages = ["rikka.shizuku"])
    fun expiredBootIsNeverRecreated()=delivery(true,true)
    @Test @Config(shadows = [ChangingShizuku::class], instrumentedPackages = ["rikka.shizuku"])
    fun latePeriodicCheckDoesNotReplaceTheResumedBootJob()=delivery(true,false,true)
    @Test fun mixedHourDayAndUnconfirmedHourWaitForLatestLimit() {
        advance(26*3600_000L)
        val now=SystemClock.elapsedRealtime()
        val peer=fresh()
        attach(peer, singleton = true)
        peer.die()
        val starts=listOf(1410,600,120,40,20,5).map { now-it*60_000L }
        recovery.edit().putString("historyBoot",BootSession.current(c)).putString("starts",starts.joinToString(","))
            .putString("safetyStarts",starts.last().toString()).commit()
        assertFalse(WatchRecoveryJob.recover(c,episode().token){true})
        val job=requireNotNull(scheduler.getPendingJob(WatchRecheck.ID))
        assertEquals(55*60_000L,job.minLatencyMillis)
        assertEquals(WatchRecoveryJob.Reason.UNCONFIRMED_HOUR,WatchRecoveryJob.automaticBlock(c,false)?.reason)
        advance(55*60_000L-1)
        assertFalse(WatchRecoveryJob.canAutomaticStart(c))
        advance(1)
        assertTrue(WatchRecoveryJob.canAutomaticStart(c))
        assertEquals(starts.joinToString(","),recovery.getString("starts",""))
    }
    @Test @Config(shadows = [ChangingShizuku::class], instrumentedPackages = ["rikka.shizuku"])
    fun stopDuringAttachDoesNotResumeBoot()=delivery(true,false,stop=true)
    @Test @Config(shadows = [ChangingShizuku::class], instrumentedPackages = ["rikka.shizuku"])
    fun disabledReapplyDuringAttachDoesNotResumeBoot()=delivery(true,false,disable=true)

    private fun delivery(once:Boolean,expired:Boolean,delay:Boolean=false,stop:Boolean=false,disable:Boolean=false) {
        // The Robolectric clock starts over between cases, production singleton fields do not.
        WatchClient::class.java.getDeclaredField("lastStart").apply{isAccessible=true}.setLong(WatchClient,0L)
        val grace=WatchSafetyNetJob::class.java.getDeclaredField("coldDeadline").apply{isAccessible=true}
        grace.setLong(null,0L)
        WatchSafetyNetJob::class.java.getDeclaredField("scheduledToken").apply{isAccessible=true}.set(null,null)
        installShizuku()
        ShizukuStart.choose(c,true)
        ChangingShizuku.ready=true
        Settings.Global.putInt(c.contentResolver,"wifi_on",0)
        Settings.Global.putInt(c.contentResolver,"adb_wifi_enabled",0)
        assertFalse(WifiConnection.connected(c))
        assertEquals(ShizukuStart.State.READY,ShizukuStart.state(c))
        ChangingShizuku.binds.set(0)
        ChangingShizuku.unbinds.set(0)
        val stopped=java.util.concurrent.atomic.AtomicBoolean()
        val live=java.util.concurrent.atomic.AtomicReference(fresh())
        attach(live.get(), singleton = true)
        val starter=object:Binder(){
            override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean{
                val peer=fresh()
                attach(peer, singleton = true)
                if(stop) stopped.set(true)
                if(disable) c.getSharedPreferences("ui-state",0).edit().putBoolean("autoReapply",false).commit()
                live.set(peer)
                reply!!.writeInt(0)
                return true
            }
        }
        ChangingShizuku.onBind={it.onServiceConnected(ComponentName(c.packageName,"FixtureStarter"),starter)}

        val prefs=c.getSharedPreferences("restart-follow-up",0)
        prefs.edit().clear().putLong("start",SystemClock.elapsedRealtime()).putString("boot",BootSession.current(c)).putString("mode","shizuku").commit()
        c.getSharedPreferences("ui-state",0).edit().putBoolean("autoReapply",true).commit()
        val ticket=requireNotNull(BootFollowUp.active(c))
        assertTrue(RestartRecoveryJob.eligible(c))
        assertNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        val arm=requireNotNull(WatchSafetyNetJob.arm(c))
        live.get().die()
        val episode=episode().token
        advance(if(expired)46*60000L else 31*60000L)
        assertFalse(WatchRecoveryJob.recover(c,episode){true})
        assertNull(WatchRecoveryJob.episode(c))
        val pending=requireNotNull(scheduler.getPendingJob(WatchRecheck.ID))
        val key=requireNotNull(pending.extras.getString("once"))
        if(once)assertTrue(WatchRecheck.claim(c,key))
        val work=FutureTask {WatchSafetyNetJob.check(c,arm.token,if(once)key else null){!stopped.get()}}
        val th=Thread(work)
        th.start()
        try{
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(6)
            while(th.isAlive && grace.getLong(null)==0L && System.nanoTime()<deadline) Thread.sleep(10)
            assertTrue("grace",grace.getLong(null)>0)
            advance(WatchSafetyNetJob.CONTACT_GRACE+10)
            work.get(8,TimeUnit.SECONDS)
            assertTrue(WatchClient.available(c))
            assertEquals(1,ChangingShizuku.binds.get())
            assertFalse(WatchRecheck.current(c,key))
            assertTrue(WatchSafetyNetJob.wanted(c,arm.token))
            if(!expired)assertEquals(ticket,BootFollowUp.active(c)) else assertNull(BootFollowUp.active(c))
            if(stop || disable) {
                assertNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
                assertFalse(prefs.getBoolean("resumed",false))
                return
            }
            assertEquals(!expired,scheduler.getPendingJob(RestartRecoveryJob.ID)!=null)
            assertEquals(!expired,prefs.getBoolean("resumed",false))
            if(once) {
                val scheduled=scheduler.getPendingJob(RestartRecoveryJob.ID)
                assertTrue(WatchRecoveryJob.charged(c,key))
                if(!expired) {
                    assertEquals(ticket.boot,scheduled!!.extras.getString("recoveryBoot"))
                    assertEquals(ticket.start,scheduled.extras.getLong("recoveryStart"))
                }
                if(delay) {
                    advance(15*60_000L)
                    assertNull(BootFollowUp.active(c))
                }
                WatchSafetyNetJob.check(c,arm.token){true}
                assertEquals(scheduled,scheduler.getPendingJob(RestartRecoveryJob.ID))
                assertEquals(!expired,scheduler.getPendingJob(RestartRecoveryJob.ID)!=null)
                assertEquals(!expired,prefs.getBoolean("resumed",false))
                assertEquals(1,ChangingShizuku.binds.get())
            }
        }finally{
            if(!work.isDone)th.interrupt()
            th.join(1_000)
            ChangingShizuku.onBind=null
            c.getSharedPreferences("ui-state",0).edit().remove("autoReapply").commit()
            prefs.edit().clear().commit()
        }
    }
    @Test @Config(shadows = [ChangingShizuku::class], instrumentedPackages = ["rikka.shizuku"])
    fun staleSafetyTokenNeitherReportsPauseNorConsumesSlot() {
        installShizuku()
        ShizukuStart.choose(c,true)
        ChangingShizuku.ready=true
        ChangingShizuku.binds.set(0)
        WatchClient::class.java.getDeclaredField("lastStart").apply{isAccessible=true}.setLong(WatchClient,0L)
        WatchSafetyNetJob.attached(c)
        val old=requireNotNull(WatchSafetyNetJob.arm(c))
        WatchSafetyNetJob.cancel(c)
        WatchSafetyNetJob.attached(c)
        assertNotEquals(old.token,WatchSafetyNetJob.arm(c)?.token)
        advance(120_000L)
        WatchSafetyNetJob::class.java.getDeclaredField("coldDeadline").apply{isAccessible=true}.setLong(null,SystemClock.uptimeMillis()-1L)
        c.getSharedPreferences("watch-evidence",0).edit().clear().commit()
        val work=FutureTask { WatchClient.ensureStarted(c,afterRestart=true,safetyToken=old.token,origin=WatchEvidence.Origin.PERIODIC) }
        Thread(work).start()
        assertFalse(work.get(8,TimeUnit.SECONDS))
        val report=WatchEvidence.report(c)
        assertFalse(report,report.contains("AUTO_RECOVERY_PAUSED") || report.contains("INELIGIBLE"))
        assertEquals(0,ChangingShizuku.binds.get())
        assertFalse(recovery.contains("starts"))
    }
}
