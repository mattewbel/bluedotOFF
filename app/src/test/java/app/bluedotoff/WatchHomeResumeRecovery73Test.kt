package app.bluedotoff

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.os.Binder
import android.os.Build
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.provider.Settings
import app.bluedotoff.adb.WatchClient
import app.bluedotoff.adb.WatchProtocol
import app.bluedotoff.adb.WirelessControls
import app.bluedotoff.adb.WirelessWork
import app.bluedotoff.core.ApplicationScope
import app.bluedotoff.core.Entry
import app.bluedotoff.core.Identity
import app.bluedotoff.core.TargetState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.lifecycle.lifecycleScope
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Real Home lifecycle and real LOCAL journal refresh overlap. Binder contacts and wireless discovery
 * are fixtures: there is no actual ADB endpoint, target app or permission setter in these tests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class WatchHomeResumeRecovery73Test {
    private val app get() = RuntimeEnvironment.getApplication()
    private val originalSdk = Build.VERSION.SDK_INT
    private val originalMaker = Build.MANUFACTURER
    private val originalAbis = Build.SUPPORTED_ABIS
    private val key get() = File(app.noBackupFilesDir, "local-adb-identity.enc")
    private val lastStart = WatchClient::class.java.getDeclaredField("lastStart").apply { isAccessible = true }

    private fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun model(activity: MainActivity) = MainActivity::class.java.getDeclaredMethod("getModel")
        .apply { isAccessible = true }.invoke(activity) as UiModel
    private fun refresh(activity: MainActivity) = field("refreshJob").get(activity) as? Job
    private fun attempts() = WatchDiagnostics.report(app).lines().count { it.startsWith("Start attempt:") }
    private fun step(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun pumpUntil(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(24)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("$message\n${WatchDiagnostics.report(app)}", condition())
    }
    private fun settle(activity: MainActivity) {
        shadowOf(Looper.getMainLooper()).idle()
        pumpUntil("Home's real refresh and history read must complete") {
            refresh(activity)?.isActive != true &&
                (field("reapplyHistoryJob").get(activity) as? Job)?.isActive != true
        }
    }
    private fun assertLifecycle(started: Int, resumed: Int) {
        fun count(name: String) = (ForegroundState::class.java.getDeclaredField(name)
            .apply { isAccessible = true }.get(ForegroundState) as AtomicInteger).get()
        assertEquals("started Activity count", started, count("activities"))
        assertEquals("resumed Activity count", resumed, count("focused"))
    }

    private class Peer : Binder() {
        val requests = AtomicInteger()
        init { attachInterface(null, WatchProtocol.DESCRIPTOR) }
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface(WatchProtocol.DESCRIPTOR)
            data.readString()
            requests.incrementAndGet()
            reply!!.writeNoException()
            reply.writeString("{}")
            return true
        }
    }
    private fun attach(peer: Peer, id: String) {
        val profile = JSONObject().put("pid", 100).put("uid", 2000).put("selinux", "u:r:shell:s0")
            .put("abiVerified", true).put("fingerprint", Build.FINGERPRINT).put("oneUi", "90000")
            .put("profileId", "fixture").put("watchProtocol", 1).put("watchId", id)
            .put("appUpdatedAt", app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime)
        assertTrue(WatchClient.attach(app, peer, profile, app.applicationInfo.sourceDir, BuildConfig.VERSION_CODE.toLong()))
    }
    private fun loseOwner(peer: Peer) {
        val owner = WatchClient::class.java.getDeclaredField("current").apply { isAccessible = true }
            .get(WatchClient) as WatchClient.Connection
        assertSame(peer, owner.binder)
        owner.death.binderDied()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(WatchClient.available(app))
        assertEquals("STOPPED", app.getSharedPreferences("ui-state", 0).getString("watchStopNotified", null))
    }

    /** Own the actual journal read lock, so the production lifecycle listener creates a LOCAL refresh
     * which onResume must encounter. No synthetic busy model or replacement coroutine is involved. */
    private class HeldJournal : AutoCloseable {
        private val release = CountDownLatch(1)
        private val entered = CountDownLatch(1)
        private val thread: Thread
        init {
            val lock = checkNotNull(JournalStore::class.java.getDeclaredField("lock")
                .apply { isAccessible = true }.get(null))
            thread = Thread {
                synchronized(lock) {
                    entered.countDown()
                    check(release.await(30, TimeUnit.SECONDS))
                }
            }.also { it.start() }
            assertTrue("fixture must own JournalStore's lock", entered.await(3, TimeUnit.SECONDS))
        }
        override fun close() {
            release.countDown()
            thread.join(3_000)
            assertFalse("journal lock holder must exit", thread.isAlive)
        }
    }
    private fun overlap(activity: MainActivity): HeldJournal = HeldJournal().also {
        checkNotNull(LifecycleEvents.listener).invoke()
        assertTrue("production listener must start a real LOCAL refresh", refresh(activity)?.isActive == true)
        assertFalse("refresh overlap is independent of model.busy", model(activity).busy)
    }

    private fun setup() {
        app.getSharedPreferences("ui-state", 0).edit().putBoolean("welcomed", true)
            .putBoolean("autoReapply", false).commit()
        app.getSharedPreferences("local-adb", 0).edit().putString("pairedGuid", "fixture").commit()
        key.writeText("fixture existence marker; never used for a connection")
        ScopePreferences(app).select(ApplicationScope.ALL)
        WirelessControls(app).setConsent(false)
        Settings.Global.putInt(app.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1)
        Settings.Global.putInt(app.contentResolver, Settings.Global.ADB_ENABLED, 1)
        Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 1)
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val capabilities = NetworkCapabilities()
        NetworkCapabilities::class.java.getMethod("addTransportType", Int::class.javaPrimitiveType)
            .invoke(capabilities, NetworkCapabilities.TRANSPORT_WIFI)
        NetworkCapabilities::class.java.getMethod("addCapability", Int::class.javaPrimitiveType)
            .invoke(capabilities, NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
        // A registration snapshot includes only networks the default Wi-Fi request can receive.
        val request=android.net.NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        for(flag in request.capabilities){
            NetworkCapabilities::class.java.getMethod("addCapability",Int::class.javaPrimitiveType)
                .invoke(capabilities,flag)
        }
        assertTrue("fixture must match $request with $capabilities",request.canBeSatisfiedBy(capabilities))
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
        shadowOf(manager).setLinkProperties(manager.activeNetwork, LinkProperties().apply { interfaceName = "wlan0" })
        shadowOf(app).removeSystemService(Context.NSD_SERVICE)
        BackgroundWatch.set(app, true)
        // Robolectric replaces the resolver between cases; re-establish this simulated process's USB observer.
        WatchClient::class.java.getDeclaredField("initialized").apply { isAccessible=true }.setBoolean(WatchClient,false)
        WatchClient.initialize(app)
        lastStart.setLong(WatchClient, 0)
        step(2_000)
    }

    private inline fun home(withRow:Boolean=false,block: (ActivityController<MainActivity>, MainActivity, Peer) -> Unit) {
        setup()
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()
        // Robolectric registers the callback but does not deliver the initial Wi-Fi.
        // Real Android does. Otherwise the registration recheck races synthetic later edges.
        val cm=app.getSystemService(ConnectivityManager::class.java)
        val net=checkNotNull(cm.activeNetwork)
        shadowOf(cm).networkCallbacks.forEach{
            it.onAvailable(net)
            it.onCapabilitiesChanged(net,checkNotNull(cm.getNetworkCapabilities(net)))
            it.onLinkPropertiesChanged(net,checkNotNull(cm.getLinkProperties(net)))
        }
        try {
            settle(activity) // Create the Android 14 framework before changing only support-gate inputs.
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 37)
            ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", "samsung")
            ReflectionHelpers.setStaticField(Build::class.java, "SUPPORTED_ABIS", arrayOf("arm64-v8a"))
            MainActivity::class.java.getDeclaredMethod("setModel", UiModel::class.java)
                .apply { isAccessible = true }.invoke(activity,
                    UiModel(gate = Gate.READY, scopeResolved = true, paired = true, backgroundWatch = true))
            (field("clock").get(activity) as RecheckClock).fullChecked(SystemClock.elapsedRealtime())
            val first = Peer()
            attach(first, "home73-initial")
            settle(activity)
            assertLifecycle(1, 1)
            assertTrue(DeviceSupport.basic())
            assertTrue(WifiConnection.connected(app))
            assertTrue(WatchClient.available(app))
            assertEquals(0, attempts())
            assertTrue(JournalStore(app).entries().isEmpty())
            block(controller, activity, first)
            if(withRow)assertEquals(registered128(),JournalStore(app).entries().single())
            else assertTrue("no target records or write work was introduced", JournalStore(app).entries().isEmpty())
            assertEquals(if(withRow)"managed wireless returns to OFF" else "manual wireless remains ON", if(withRow)0 else 1,
                Settings.Global.getInt(app.contentResolver, "adb_wifi_enabled"))
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", originalSdk)
            controller.pause().stop().destroy()
        }
    }
    @Test fun watch133CoalescesARealPcAttachAndRejectsLateCompletion()=home { controller,activity,peer->
        assertNull("direct connection stays unchanged",field("watchDisplay").get(activity))
        app.getSharedPreferences("ui-state",0).edit().putBoolean("pcStart",true).commit()
        loseOwner(peer)
        settle(activity)
        val fresh=Peer()
        val held=Job()
        field("refreshJob").set(activity,held)
        try {
            attach(fresh,"new-pc-host")
            val first=checkNotNull(WatchClient.displayOwner())
            pumpUntil("owner receipt"){field("seenWatchOwner").get(activity)===first}
            val pending=field("watchDisplay").get(activity) as Job
            assertTrue(pending.isActive)
            repeat(3){attach(fresh,"new-pc-host");LifecycleEvents.changed();step(10)}
            assertSame(pending,field("watchDisplay").get(activity))
            assertSame(first,WatchClient.displayOwner())
            controller.pause()
            assertTrue(pending.isCancelled)
            held.complete()
            controller.resume()
            settle(activity)
            assertFalse(BatchRuntime.state.value.busy)
            assertTrue(model(activity).freshPackages.isEmpty())
        }finally{held.cancel()}
    }
    @Test fun watch133EachOwnerHasADistinctReceiptAndIdleEventsDoNotRetry()=home { _,activity,peer->
        app.getSharedPreferences("ui-state",0).edit().putBoolean("pcStart",true).commit()
        loseOwner(peer)
        settle(activity)
        val fresh=Peer()
        attach(fresh,"new-pc-host")
        val first=checkNotNull(WatchClient.displayOwner())
        pumpUntil("first owner"){field("seenWatchOwner").get(activity)===first}
        val started=field("watchDisplay").get(activity) as Job
        pumpUntil("empty registry ends once"){started.isCompleted}
        attach(fresh,"new-pc-host");LifecycleEvents.changed();settle(activity)
        assertSame(started,field("watchDisplay").get(activity))
        loseOwner(fresh)
        assertNull(WatchClient.displayOwner())
        val second=Peer()
        attach(second,"home133-restarted")
        val next=checkNotNull(WatchClient.displayOwner())
        assertNotSame(first,next)
        pumpUntil("replacement after death"){field("seenWatchOwner").get(activity)===next}
        assertNotSame(started,field("watchDisplay").get(activity))
        settle(activity)
    }

    private fun returnAfterStop(controller: ActivityController<MainActivity>, peer: Peer) {
        controller.pause().stop()
        assertLifecycle(0, 0)
        assertFalse(ForegroundState.active)
        loseOwner(peer)
        // Robolectric restart() includes onStart; start() here would count it twice.
        controller.restart()
        assertLifecycle(1, 0)
    }
    private fun expectOneAttempt(activity: MainActivity) {
        pumpUntil("eligible foreground Home must make exactly one watch startup attempt") { attempts() == 1 }
        settle(activity)
        pumpUntil("fixture startup must complete at discovery") {
            !model(activity).watchStarting && WatchDiagnostics.report(app).contains("app: ADB_DISCOVERY_FAILED")
        }
        step(60_000)
        settle(activity)
        assertEquals("one Home visit must not become a repeated startup loop", 1, attempts())
    }

    @After fun cleanup() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", originalSdk)
        ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", originalMaker)
        ReflectionHelpers.setStaticField(Build::class.java, "SUPPORTED_ABIS", originalAbis)
        BackgroundWatch.set(app, false)
        WatchClient.stopNow(app)
        lastStart.setLong(WatchClient, 0)
        key.delete()
        while (ForegroundState.active) ForegroundState.stopped()
        ForegroundState.paused()
        LifecycleEvents.listener = null
    }

    private fun reopened(activity:MainActivity):Boolean {
        val visit=checkNotNull(field("watchVisit").get(activity))
        return visit.javaClass.getDeclaredField("reopened").apply{isAccessible=true}.getBoolean(visit)
    }

    @Test fun return127OnlyAStopCreatesANewReopen()=home { controller,activity,_ ->
        controller.pause().resume()
        settle(activity)
        assertFalse(reopened(activity))
        controller.pause().stop().restart().resume()
        settle(activity)
        assertTrue(reopened(activity))
        controller.pause().resume()
        settle(activity)
        assertFalse(reopened(activity))
    }

    @Test fun return127InFlightReadCannotSwallowReopenAfterBriefFocusLoss()=home { controller,activity,_ ->
        app.getSharedPreferences("ui-state",0).edit().putBoolean("autoReapply",true).commit()
        controller.pause().stop().restart()
        val running=overlap(activity).use {
            val old=checkNotNull(refresh(activity))
            controller.resume()
            assertTrue(reopened(activity))
            controller.pause().resume()
            assertTrue(reopened(activity))
            assertSame(old,refresh(activity))
            old
        }
        pumpUntil("The new visit gets a distinct journal read after pending work"){refresh(activity)!==running}
        settle(activity)
        val second=refresh(activity)
        step(2_000)
        assertSame(second,refresh(activity))
        controller.pause().resume()
        settle(activity)
        assertFalse(reopened(activity))
    }

    @Test fun return127AnEarlierFailureCannotVetoTheNextVisitsQueuedCheck()=home { controller,activity,_ ->
        app.getSharedPreferences("ui-state",0).edit().putBoolean("autoReapply",true).commit()
        MainActivity::class.java.getDeclaredMethod("setModel",UiModel::class.java)
            .apply { isAccessible=true }.invoke(activity,model(activity).copy(lastCheckFailed=true))
        controller.pause().stop().restart()
        val running=overlap(activity).use {
            controller.resume()
            assertTrue(reopened(activity))
            assertTrue(model(activity).lastCheckFailed)
            checkNotNull(refresh(activity))
        }
        settle(activity)
        step(2_000)
        assertNotSame("Previous failure is not a veto on a new visit",running,refresh(activity))
        settle(activity)
    }

    @Test fun return127OptOutWhileQueuedRetiresReopen()=home { controller,activity,_ ->
        val prefs=app.getSharedPreferences("ui-state",0)
        prefs.edit().putBoolean("autoReapply",true).commit()
        controller.pause().stop().restart()
        val running=overlap(activity).use {
            controller.resume()
            prefs.edit().putBoolean("autoReapply",false).commit()
            checkNotNull(refresh(activity))
        }
        settle(activity)
        step(2_000)
        assertSame(running,refresh(activity))
    }

    @Test fun aFullyStoppedIdleHomeReturnStillStartsTheWatch() = home { controller, activity, first ->
        returnAfterStop(controller, first)
        controller.resume()
        expectOneAttempt(activity)
    }

    @Test fun aFullyStoppedHomeReturnWaitsForTheRealLocalRefreshThenStartsOnce() = home { controller, activity, first ->
        returnAfterStop(controller, first)
        overlap(activity).use {
            val running = refresh(activity)
            controller.resume()
            assertSame("Home returned during the existing refresh", running, refresh(activity))
            assertEquals(0, attempts())
        }
        expectOneAttempt(activity)
    }

    @Test fun leavingBeforeTheOverlappingRefreshCompletesCancelsTheVisit() = home { controller, activity, first ->
        returnAfterStop(controller, first)
        overlap(activity).use {
            controller.resume()
            controller.pause().stop()
            assertLifecycle(0, 0)
        }
        settle(activity)
        step(60_000)
        settle(activity)
        assertEquals("a background Activity must not repair an expired Home visit", 0, attempts())
    }

    @Test fun disablingWatchBeforeTheOverlappingRefreshCompletesCancelsTheVisit() = home { controller, activity, first ->
        returnAfterStop(controller, first)
        overlap(activity).use {
            controller.resume()
            BackgroundWatch.set(app, false)
        }
        settle(activity)
        step(60_000)
        settle(activity)
        assertEquals("a disabled watch must not be restarted by refresh completion", 0, attempts())
    }

    @Test fun aRecentStartWaitsForThirtySecondsThenRepairsThisHomeVisitOnlyOnce() = home { controller, activity, first ->
        returnAfterStop(controller, first)
        // Models a real recent failed discovery. Seeding its timestamp avoids an unrelated network wait.
        val startedAt = SystemClock.elapsedRealtime()
        lastStart.setLong(WatchClient, startedAt)
        controller.resume()
        settle(activity)
        val remaining = 30_000L - (SystemClock.elapsedRealtime() - startedAt)
        assertTrue("fixture must still be inside the start cooldown", remaining > 1)
        step(remaining - 1)
        settle(activity)
        assertEquals("deferred Home repair must honor the complete 30-second cooldown", 0, attempts())
        step(1)
        expectOneAttempt(activity)
    }

    @Test fun leavingHomeDuringTheStartCooldownCancelsItsDeferredRepair() = home { controller, activity, first ->
        returnAfterStop(controller, first)
        lastStart.setLong(WatchClient, SystemClock.elapsedRealtime())
        controller.resume()
        settle(activity)
        assertEquals(0, attempts())
        controller.pause().stop()
        step(60_000)
        settle(activity)
        assertEquals("a delayed repair belongs to the resumed Home visit", 0, attempts())
    }

    @Test fun anAlreadyRecoveredOwnerMakesAnotherHomeStartUnnecessary() = home { controller, activity, first ->
        returnAfterStop(controller, first)
        val recovered = Peer()
        attach(recovered, "home73-recovered-before-resume")
        settle(activity)
        overlap(activity).use {
            controller.resume()
        }
        settle(activity)
        step(60_000)
        settle(activity)
        assertTrue(WatchClient.available(app))
        assertTrue(model(activity).watchRunning)
        assertEquals("the fresh contact satisfies the pending Home visit", 0, attempts())
        assertEquals("an empty LOCAL refresh must not send target RPCs", 0, recovered.requests.get())
        assertNull(app.getSharedPreferences("ui-state", 0).getString("watchStopNotified", null))
    }

    /** Keep the real startup queue busy until the first visit is canceled and a second visit is open. */
    private fun pendingOldStart(controller: ActivityController<MainActivity>, activity: MainActivity, first: Peer) {
        returnAfterStop(controller, first)
        val wirelessLock = checkNotNull(WirelessWork::class.java.getDeclaredField("lock")
            .apply { isAccessible = true }.get(null))
        synchronized(wirelessLock) {
            overlap(activity).use { controller.resume() }
            pumpUntil("the old visit's actual startup reaches the serialized wireless queue") {
                attempts() == 1 && model(activity).watchStarting
            }
            assertTrue(WatchClient.usbEnabled(app))
            assertTrue(WifiConnection.connected(app))
            controller.pause().stop()
            controller.restart().resume()
            settle(activity)
            assertLifecycle(1, 1)
            assertEquals("the new visit waits for the old in-flight startup", 1, attempts())
        }
    }

    @Test fun aNewHomeVisitWaitsForTheOldInFlightStartThenStartsExactlyOnce() = home { controller, activity, first ->
        pendingOldStart(controller, activity, first)
        pumpUntil("the old visit is withdrawn and the new one reaches discovery") {
            attempts() == 2 && !model(activity).watchStarting &&
                WatchDiagnostics.report(app).contains("app: ADB_DISCOVERY_FAILED")
        }
        step(180_000)
        settle(activity)
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1_500)
        while (System.nanoTime() < until) { step(0); Thread.sleep(10) }
        assertNull("startup must finish after discovery failure",
            WatchClient::class.java.getDeclaredField("activeStart").apply { isAccessible = true }.get(WatchClient))
        assertEquals("ordinary discovery failure does not loop on an open Home", 2, attempts())
    }

    @Test fun leavingTheNewVisitOrConfirmingUsbOffCancelsTheOldStartHandoff() = home { controller, activity, first ->
        pendingOldStart(controller, activity, first)
        controller.pause().stop()
        assertLifecycle(0, 0)
        step(180_000)
        settle(activity)
        assertEquals("leaving cancels the queued handoff", 1, attempts())

        // Reopen while the old startup has finished; explicit OFF must also prevent recovery.
        Settings.Global.putInt(app.contentResolver, Settings.Global.ADB_ENABLED, 0)
        app.contentResolver.notifyChange(Settings.Global.getUriFor(Settings.Global.ADB_ENABLED), null)
        controller.restart().resume()
        step(0)
        settle(activity)
        step(180_000)
        settle(activity)
        assertEquals("confirmed USB OFF never starts a new helper", 1, attempts())
    }

    @Test fun unknownUsbThenConfirmedOnRecoversOnceWhileTheSameHomeVisitStaysOpen() = home { controller, activity, first ->
        returnAfterStop(controller, first)
        Settings.Global.putInt(app.contentResolver, Settings.Global.ADB_ENABLED, -1)
        controller.resume()
        settle(activity)
        pumpUntil("resume must observe the unreadable USB setting") {
            WatchDiagnostics.report(app).contains(" | USB_UNREADABLE")
        }
        assertEquals(0, attempts())
        Settings.Global.putInt(app.contentResolver, Settings.Global.ADB_ENABLED, 1)
        app.contentResolver.notifyChange(Settings.Global.getUriFor(Settings.Global.ADB_ENABLED), null)
        pumpUntil("the still-open visit retries once after confirmed USB ON") { attempts() == 1 }
        pumpUntil("the recovery attempt completes at ordinary discovery") {
            !model(activity).watchStarting && WatchDiagnostics.report(app).contains("app: ADB_DISCOVERY_FAILED")
        }
        step(60_000)
        settle(activity)
        assertEquals("USB readability recovery is one-shot", 1, attempts())
    }

    // Exercise the same UI-thread callback as ConnectivityManager, on the real Activity.
    // A synthetic registration must survive journal reload. No actual devices or connection.
    private fun direct128(activity:MainActivity,peer:Peer):WifiReturnCheck{
        loseOwner(peer)
        settle(activity)
        BackgroundWatch.set(app,false)
        app.getSharedPreferences("ui-state",0).edit().putBoolean("autoReapply",true).commit()
        shadowOf(app).grantPermissions(WirelessControls.PERMISSION)
        WirelessControls(app).setConsent(true)
        Settings.Global.putInt(app.contentResolver,Settings.Global.BOOT_COUNT,17)
        Settings.Global.putInt(app.contentResolver,"adb_wifi_enabled",0)
        assertFalse(WirelessControls(activity).wireless)
        assertTrue(WirelessControls(activity).granted)
        field("autoReapplyTried").setBoolean(activity,true)
        field("returnCheckedThisVisit").setBoolean(activity,true)
        return field("wifiReturn").get(activity) as WifiReturnCheck
    }
    private fun network128(activity:MainActivity,online:Boolean){
        MainActivity::class.java.getDeclaredMethod("wifiChanged",Boolean::class.javaPrimitiveType)
            .apply{isAccessible=true}.invoke(activity,online)
    }
    private fun assertDiscoveryWait129(activity:MainActivity,edge:WifiReturnCheck){
        // The fixture has no wireless service. 128 consumed recovery before discovery.
        // In 129 one real discovery must time out and leave only a passive, single-use
        // advertisement wait. A stale positive or another minute cannot start a read.
        val logs=org.robolectric.shadows.ShadowLog.getLogsForTag("bluedotOFF").map{it.msg}
        val stages=logs.filter{it.startsWith("wifi-return: ")}
        assertEquals(stages.toString(),1,logs.count{it.startsWith("refresh failed: ServiceNotFound:")})
        assertEquals(1,stages.count{it=="wifi-return: read-failure"})
        assertEquals(1,stages.count{it=="wifi-return: await-advertisement"})
        assertTrue(edge.recoveryPending && edge.replayedPort && edge.awaitingEndpoint)
        assertFalse(edge.waiting)
        val data=model(activity)
        assertTrue(data.lastCheckFailed && !data.connected && data.freshPackages.isEmpty())
        assertFalse(data.readRetrying || data.rechecking || data.journalProblem || data.pairingExpired)
        val before=refresh(activity)
        val token=edge.token()
        network128(activity,true)
        step(60_000)
        assertSame(before,refresh(activity))
        assertTrue(edge.current(token) && edge.awaitingEndpoint && !edge.waiting)
        assertTrue((field("admissionRetry").get(activity) as? Job)?.isActive!=true)
        assertTrue((field("currentReadRetryJob").get(activity) as? Job)?.isActive!=true)
    }
    private fun registered128()=Entry(Identity("fixture.test",0,10025,listOf("fixture"),1,1,1),
        "Fixture",256,true,TargetState.APPLIED,1,Build.FINGERPRINT+"|fixture",BootSession.current(app),
        true,settlingVerified=true)
    private fun row128(activity:MainActivity){
        val e=registered128()
        assertTrue(JournalStore(app).commit(e))
        MainActivity::class.java.getDeclaredMethod("setModel",UiModel::class.java)
            .apply{isAccessible=true}.invoke(activity,UiModel(gate=Gate.READY,entries=listOf(e),
                autoReapply=true,paired=true,scopeResolved=true,automaticReady=true))
    }
    @Test fun reconnect128QuickSettingsCanOutliveTheLossProbe()=home(withRow=true) { controller,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        controller.pause()
        network128(activity,false)
        step(41_000)
        assertTrue(edge.recoveryPending)
        network128(activity,true)
        val before=refresh(activity)
        controller.resume()
        assertTrue(edge.waiting)
        step(500)
        pumpUntil("resume must finish the idle handoff"){!edge.waiting}
        assertEquals(edge.token(),field("returnReading").get(activity))
        pumpUntil("the new connection admits one registered read"){refresh(activity)!==before}
        settle(activity)
        assertDiscoveryWait129(activity,edge)
        assertEquals(0,attempts())
    }
    @Test fun reconnect128DoubleSignalAndShadeDoNotDropThePendingRequest()=home(withRow=true) { controller,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        network128(activity,false)
        network128(activity,true)
        val queued=edge.token()
        network128(activity,true)
        assertEquals(queued,edge.token())
        controller.pause()
        assertTrue(edge.recoveryPending)
        controller.resume()
        val before=refresh(activity)
        step(500)
        pumpUntil("resume must finish the idle handoff"){!edge.waiting}
        assertEquals(edge.token(),field("returnReading").get(activity))
        pumpUntil("a transient pause must not consume the request"){refresh(activity)!==before}
        settle(activity)
        assertDiscoveryWait129(activity,edge)
        assertEquals(0,attempts())
    }
    @Test fun reconnect128SwitchOffDuringTheWaitRetiresTheLink()=home(withRow=true) { _,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        network128(activity,false)
        network128(activity,true)
        assertTrue(edge.waiting)
        MainActivity::class.java.getDeclaredMethod("autoReapplyChanged",Boolean::class.javaPrimitiveType)
            .apply{isAccessible=true}.invoke(activity,false)
        val original=refresh(activity)
        step(20_000)
        assertFalse(edge.waiting || edge.recoveryPending)
        assertSame(original,refresh(activity))
        assertEquals(0,attempts())
    }
    @Test fun retry128PauseJoinsTheOutstandingRetryBeforeDeciding()=home(withRow=true){controller,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        network128(activity,false)
        edge.claimRecovery()
        field("autoReapplyTried").setBoolean(activity,false)
        field("returnCheckedThisVisit").setBoolean(activity,false)
        val old=edge.token()
        val episode=field("homeReadRetries").get(activity) as app.bluedotoff.core.CurrentReadRetry
        val start=SystemClock.elapsedRealtime()
        val due=checkNotNull(episode.fail("home",start))
        val prior=refresh(activity)
        var woke=false
        field("returnRetry").set(activity,old)
        // Real currentReadRetryJob wait and stale token test. The failed transport is simulated.
        val scheduled=activity.lifecycleScope.launch{
            delay(due-start)
            assertFalse(edge.current(old))
            woke=true
        }
        field("currentReadRetryJob").set(activity,scheduled)
        controller.pause().resume()
        assertTrue(edge.waiting)
        step(1000)
        assertTrue("retry wait is not bypassed",edge.waiting)
        assertSame(prior,refresh(activity))
        assertFalse(woke)
        step(due-start+100)
        pumpUntil("the original delay must finish before the queue is allowed to read"){woke && !edge.waiting}
        assertNotSame(prior,refresh(activity))
        settle(activity)
        assertEquals(0,attempts())
    }

    @Test fun retry128ShortStopCancelsTheDelayAndUsesTheNormalReopen()=home(withRow=true){controller,activity,peer->
        direct128(activity,peer)
        row128(activity)
        val edge=field("wifiReturn").get(activity) as WifiReturnCheck
        val budget=field("homeReadRetries").get(activity) as app.bluedotoff.core.CurrentReadRetry
        assertNotNull(budget.fail("home",SystemClock.elapsedRealtime()))
        field("returnRetry").set(activity,edge.token())
        val scheduled=activity.lifecycleScope.launch{delay(5_000)}
        field("currentReadRetryJob").set(activity,scheduled)
        controller.pause()
        assertTrue(field("reconnectOnResume").getBoolean(activity))
        controller.stop()
        assertFalse(field("reconnectOnResume").getBoolean(activity))
        assertTrue(scheduled.isCancelled)
        val prior=refresh(activity)
        controller.restart().resume()
        assertTrue(reopened(activity))
        pumpUntil("the new visit must not wait on a cancelled retry"){refresh(activity)!==prior}
        settle(activity)
        assertEquals(0,attempts())
    }

    @Test fun reconnect129KeepsRequestUntilTheJournalAndConnectionAreRevalidated()=home(withRow=true){_,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        val manager=app.getSystemService(ConnectivityManager::class.java)
        val net=checkNotNull(manager.activeNetwork)
        val caps=checkNotNull(manager.getNetworkCapabilities(net))
        val link=checkNotNull(manager.getLinkProperties(net))
        val callbacks=shadowOf(manager).networkCallbacks.toList()
        shadowOf(manager).setNetworkCapabilities(net,null)
        shadowOf(manager).setLinkProperties(net,null)
        callbacks.forEach{it.onLost(net)}
        settle(activity)
        assertTrue(edge.recoveryPending)
        assertFalse(model(activity).wifiConnected)
        step(5_000)
        shadowOf(manager).setNetworkCapabilities(net,caps)
        shadowOf(manager).setLinkProperties(net,link)
        HeldJournal().use {
            callbacks.forEach{it.onAvailable(net);it.onCapabilitiesChanged(net,caps);it.onLinkPropertiesChanged(net,link)}
            step(200)
            assertEquals(edge.token(),field("returnReading").get(activity))
            assertTrue(edge.recoveryPending)
            shadowOf(manager).setLinkProperties(net,null)
        }
        settle(activity)
        assertTrue(edge.recoveryPending)
        val prior=refresh(activity)
        val token=edge.token()
        shadowOf(manager).setLinkProperties(net,link)
        HeldJournal().use {
            step(2_000)
            assertNotSame(prior,refresh(activity))
            assertFalse(edge.current(token))
            assertEquals(edge.token(),field("returnReading").get(activity))
            assertTrue(edge.recoveryPending)
            MainActivity::class.java.getDeclaredMethod("autoReapplyChanged",Boolean::class.javaPrimitiveType)
                .apply{isAccessible=true}.invoke(activity,false)
        }
        settle(activity)
        step(30_000)
        assertFalse(edge.recoveryPending || edge.waiting)
        assertEquals(0,attempts())
    }


    private fun endpoint129(activity:MainActivity,old:Int?,next:Int?):Boolean =
        MainActivity::class.java.getDeclaredMethod("handleReturnEndpoint",Int::class.javaObjectType,Int::class.javaObjectType)
            .apply{isAccessible=true}.invoke(activity,old,next) as Boolean

    @Test fun reconnect129ServiceAloneMayConfirmAnActualOutageButNotInventOne()=home(withRow=true){_,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        val manager=app.getSystemService(ConnectivityManager::class.java)
        val net=checkNotNull(manager.activeNetwork)
        val link=checkNotNull(manager.getLinkProperties(net))
        MainActivity::class.java.getDeclaredMethod("setModel",UiModel::class.java)
            .apply{isAccessible=true}.invoke(activity,model(activity).copy(connected=true,wifiConnected=true))
        assertFalse(endpoint129(activity,18000,null))
        assertFalse(edge.recoveryPending)
        shadowOf(manager).setLinkProperties(net,null)
        assertTrue(endpoint129(activity,18000,null))
        settle(activity)
        step(45_000)
        assertTrue(edge.recoveryPending)
        assertFalse(model(activity).wifiConnected)
        shadowOf(manager).setLinkProperties(net,link)
        HeldJournal().use {
            assertTrue(endpoint129(activity,null,18001))
            step(300)
            assertEquals(edge.token(),field("returnReading").get(activity))
            assertTrue(edge.recoveryPending)
            MainActivity::class.java.getDeclaredMethod("autoReapplyChanged",Boolean::class.javaPrimitiveType)
                .apply{isAccessible=true}.invoke(activity,false)
        }
        settle(activity)
        assertFalse(edge.recoveryPending)
        assertEquals(0,attempts())
    }

    @Test fun reconnect129SecondPortChangeCannotKeepRestartingTheCheck()=home(withRow=true){_,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        network128(activity,false)
        settle(activity)
        network128(activity,true)
        HeldJournal().use {
            step(250)
            val prior=edge.token()
            assertEquals(prior,field("returnReading").get(activity))
            assertTrue(endpoint129(activity,null,18000))
            assertTrue(edge.current(prior))
            assertTrue(endpoint129(activity,18000,18001))
            assertFalse(edge.current(prior))
            assertTrue(edge.waiting)
        }
        settle(activity)
        HeldJournal().use {
            step(500)
            val next=edge.token()
            assertEquals(next,field("returnReading").get(activity))
            assertTrue(endpoint129(activity,18001,18002))
            assertFalse(edge.current(next))
            assertFalse(edge.recoveryPending || edge.waiting)
        }
        settle(activity)
        val latest=refresh(activity)
        step(45_000)
        assertSame(latest,refresh(activity))
        assertTrue(model(activity).freshPackages.isEmpty())
        assertEquals(0,attempts())
    }

    @Test fun reconnect129FinalGetterIsBoundToThisVisibleVisit()=home(withRow=true){controller,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        val manager=app.getSystemService(ConnectivityManager::class.java)
        val net=checkNotNull(manager.activeNetwork)
        val link=checkNotNull(manager.getLinkProperties(net))
        shadowOf(manager).setLinkProperties(net,null)
        network128(activity,false)
        settle(activity)
        network128(activity,true)
        val old=refresh(activity)
        step(21000)
        assertTrue(edge.recoveryPending)
        assertTrue((field("admissionRetry").get(activity) as Job).isActive)
        shadowOf(manager).setLinkProperties(net,link)
        controller.pause()
        step(30000)
        assertSame(old,refresh(activity))
        assertFalse(edge.waiting)
        assertEquals(0,attempts())
    }

    @Test fun reconnect129ServiceHintCanPrecedeTheOnlyReturnAfterALongOutage()=home(withRow=true){_,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        val manager=app.getSystemService(ConnectivityManager::class.java)
        val net=checkNotNull(manager.activeNetwork)
        val link=checkNotNull(manager.getLinkProperties(net))
        shadowOf(manager).setLinkProperties(net,null)
        network128(activity,false)
        settle(activity)
        val previous=refresh(activity)
        step(44000)
        assertTrue(endpoint129(activity,null,18001))
        step(2000)
        assertTrue(edge.waiting)
        assertSame(previous,refresh(activity))
        shadowOf(manager).setLinkProperties(net,link)
        HeldJournal().use {
            step(2000)
            assertEquals(edge.token(),field("returnReading").get(activity))
            assertTrue(edge.recoveryPending)
            MainActivity::class.java.getDeclaredMethod("autoReapplyChanged",Boolean::class.javaPrimitiveType)
                .apply{isAccessible=true}.invoke(activity,false)
        }
        settle(activity)
        assertFalse(edge.recoveryPending)
        assertEquals(0,attempts())
    }

    @Test fun reconnect129AdmissionDelaySurvivesAnEarlyServiceAndRepeatedWifiSignal()=home(withRow=true){_,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        network128(activity,false)
        settle(activity)
        val set=MainActivity::class.java.getDeclaredMethod("setModel",UiModel::class.java).apply{isAccessible=true}
        set.invoke(activity,model(activity).copy(scopePending=true))
        network128(activity,true)
        step(300)
        val token=edge.token()
        assertTrue((field("admissionRetry").get(activity) as Job).isActive)
        assertTrue(endpoint129(activity,null,18000))
        network128(activity,true)
        step(700)
        assertTrue(edge.current(token))
        assertFalse(edge.waiting)
        set.invoke(activity,model(activity).copy(scopePending=false))
        HeldJournal().use {
            step(1100)
            assertEquals(edge.token(),field("returnReading").get(activity))
            assertFalse(edge.current(token))
            network128(activity,false)
        }
        settle(activity)
        assertEquals(0,attempts())
    }

    @Test fun reconnect129AmbiguousServiceWaitsForOnePortEvenAcrossPause()=home(withRow=true){controller,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        network128(activity,false)
        settle(activity)
        network128(activity,true)
        HeldJournal().use {
            step(250)
            val token=edge.token()
            assertEquals(token,field("returnReading").get(activity))
            assertTrue(endpoint129(activity,18000,null))
            assertFalse(edge.current(token))
            network128(activity,true)
            assertTrue(edge.awaitingEndpoint && edge.recoveryPending)
            assertFalse(edge.waiting)
        }
        settle(activity)
        step(2500)
        assertTrue(edge.awaitingEndpoint && !edge.waiting)
        controller.pause()
        assertFalse(endpoint129(activity,null,18001))
        assertFalse(edge.awaitingEndpoint || edge.waiting)
        controller.resume()
        HeldJournal().use {
            step(500)
            assertEquals(edge.token(),field("returnReading").get(activity))
            network128(activity,false)
        }
        settle(activity)
        assertEquals(0,attempts())
    }

    @Test fun reconnect129StopCancelsTheWifiStatusProbe()=home(withRow=true){controller,activity,peer->
        direct128(activity,peer)
        row128(activity)
        network128(activity,true)
        val job=field("wifiStatusJob").get(activity) as Job
        assertTrue(job.isActive)
        controller.pause().stop()
        assertTrue(job.isCancelled)
        network128(activity,true)
        assertTrue((field("wifiStatusJob").get(activity) as Job).isCancelled)
        controller.start().resume()
        settle(activity)
    }

    @Test fun reconnect129MultipleCandidatesHoldAQueuedReadUntilOneIsLeft()=home(withRow=true){_,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        network128(activity,false)
        settle(activity)
        network128(activity,true)
        val old=refresh(activity)
        field("multipleEndpoints").setBoolean(activity,true)
        assertTrue(endpoint129(activity,18000,null))
        step(6000)
        assertSame(old,refresh(activity))
        assertTrue(edge.recoveryPending && !edge.waiting)
        field("multipleEndpoints").setBoolean(activity,false)
        assertTrue(endpoint129(activity,null,18001))
        HeldJournal().use {
            step(350)
            assertNotSame(old,refresh(activity))
            assertEquals(edge.token(),field("returnReading").get(activity))
            network128(activity,false)
        }
        settle(activity)
        assertEquals(0,attempts())
    }


    private fun signal130(activity:MainActivity,change:HomeWifiObserver.Change){
        MainActivity::class.java.getDeclaredMethod("homeWifiChanged",HomeWifiObserver.Change::class.java)
            .apply{isAccessible=true}.invoke(activity,change)
    }
    @Test fun reconnect130WifiLossBeatsLingeringVpnBeforeALongOutage()=home(withRow=true){_,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        val cm=app.getSystemService(ConnectivityManager::class.java)
        val n=checkNotNull(cm.activeNetwork)
        val caps=checkNotNull(cm.getNetworkCapabilities(n))
        val props=checkNotNull(cm.getLinkProperties(n))
        val vpn=android.net.Network::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
            .apply{isAccessible=true}.newInstance(331)
        val tunnel=NetworkCapabilities(caps)
        NetworkCapabilities::class.java.getMethod("addTransportType",Int::class.javaPrimitiveType)
            .invoke(tunnel,NetworkCapabilities.TRANSPORT_VPN)
        shadowOf(cm).addNetwork(vpn,checkNotNull(cm.activeNetworkInfo))
        shadowOf(cm).setNetworkCapabilities(vpn,tunnel)
        shadowOf(cm).setLinkProperties(vpn,props)
        val events=shadowOf(cm).networkCallbacks.toList()
        assertTrue(events.isNotEmpty())
        shadowOf(cm).setNetworkCapabilities(n,null)
        shadowOf(cm).setLinkProperties(n,null)
        events.forEach{it.onLost(n)}
        step(1)
        assertTrue(WifiConnection.connected(app))
        assertFalse(HomeWifiObserver.connected(app))
        assertTrue(edge.recoveryPending)
        assertFalse(model(activity).wifiConnected)
        shadowOf(cm).setNetworkCapabilities(vpn,null)
        shadowOf(cm).setLinkProperties(vpn,null)
        settle(activity)
        step(95_000)
        assertFalse(edge.waiting)
        assertTrue(edge.recoveryPending)
        shadowOf(cm).setNetworkCapabilities(n,caps)
        shadowOf(cm).setLinkProperties(n,props)
        repeat(6){
            events.forEach{it.onAvailable(n);it.onCapabilitiesChanged(n,caps);it.onLinkPropertiesChanged(n,props)}
        }
        step(500);settle(activity)
        assertDiscoveryWait129(activity,edge)
        assertEquals(0,attempts())
    }

    @Test fun reconnect130DiscoveryAndWifiLossJoinDuringJournalLoad()=home(withRow=true){_,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        MainActivity::class.java.getDeclaredMethod("setModel",UiModel::class.java).apply{isAccessible=true}
            .invoke(activity,model(activity).copy(connected=true,wifiConnected=true))
        val manager=app.getSystemService(ConnectivityManager::class.java)
        shadowOf(manager).setLinkProperties(manager.activeNetwork,null)
        HeldJournal().use {
            assertTrue(endpoint129(activity,18000,null))
            val version=edge.link
            signal130(activity,HomeWifiObserver.Change.LOST)
            assertEquals(version,edge.link)
            assertTrue(edge.recoveryPending)
        }
        settle(activity)
        assertFalse(model(activity).connected || model(activity).wifiConnected)
    }

    @Test fun reconnect130PhysicalLossCancelsDeferredAdmission()=home(withRow=true){_,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        val manager=app.getSystemService(ConnectivityManager::class.java)
        MainActivity::class.java.getDeclaredMethod("setModel",UiModel::class.java).apply{isAccessible=true}
            .invoke(activity,model(activity).copy(connected=true,wifiConnected=true))
        shadowOf(manager).setLinkProperties(manager.activeNetwork,null)
        assertTrue(endpoint129(activity,18000,null))
        settle(activity)
        assertTrue(endpoint129(activity,null,18001))
        step(12_000)
        val deferred=field("admissionRetry").get(activity) as Job
        assertTrue(deferred.isActive)
        val version=edge.link
        signal130(activity,HomeWifiObserver.Change.LOST)
        assertTrue(deferred.isCancelled)
        assertTrue(edge.link>version)
        settle(activity)
        assertEquals(0,attempts())
    }

    @Test fun reconnect130ReplacementWaitsForUniqueEndpointAndRevokesOldRead()=home(withRow=true){_,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        network128(activity,false)
        settle(activity)
        HeldJournal().use {
            network128(activity,true)
            step(250)
            val token=edge.token()
            assertEquals(token,field("returnReading").get(activity))
            field("multipleEndpoints").setBoolean(activity,true)
            signal130(activity,HomeWifiObserver.Change.REPLACED)
            assertFalse(edge.current(token))
            assertTrue(model(activity).wifiConnected)
            assertTrue(edge.recoveryPending && !edge.waiting)
            assertTrue(field("multipleEndpoints").getBoolean(activity))
        }
        settle(activity)
        assertFalse(model(activity).connected)
        field("multipleEndpoints").setBoolean(activity,false)
        assertTrue(endpoint129(activity,null,18001))
        step(300);settle(activity)
        assertDiscoveryWait129(activity,edge)
        assertEquals(0,attempts())
    }

    @Test fun reconnect130OptOutRejectsHandoff()=home(withRow=true){_,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        app.getSharedPreferences("ui-state",0).edit().putBoolean("autoReapply",false).commit()
        val token=edge.token()
        val prior=refresh(activity)
        signal130(activity,HomeWifiObserver.Change.REPLACED)
        step(30_000)
        assertTrue(edge.current(token))
        assertSame(prior,refresh(activity))
        assertFalse(edge.recoveryPending || edge.waiting)
        assertEquals(0,attempts())
    }


    @Test fun reconnect130EarlyServiceRetiresOnlyTheSupersededLateTimer()=home(withRow=true){_,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        val manager=app.getSystemService(ConnectivityManager::class.java)
        val net=checkNotNull(manager.activeNetwork)
        val link=checkNotNull(manager.getLinkProperties(net))
        shadowOf(manager).setLinkProperties(net,null)
        network128(activity,false);settle(activity)
        network128(activity,true)
        step(12_000)
        val old=field("admissionRetry").get(activity) as Job
        assertTrue(old.isActive)
        shadowOf(manager).setLinkProperties(net,link)
        HeldJournal().use {
            assertTrue(endpoint129(activity,null,18001))
            assertTrue(old.isCancelled)
            assertNull(field("admissionRetry").get(activity))
            step(250)
            assertEquals(edge.token(),field("returnReading").get(activity))
            assertTrue(edge.recoveryPending)
            network128(activity,false)
        }
        settle(activity)
        assertEquals(0,attempts())
    }

    @Test fun reconnect130ShortStopCanWaitForOneEndpointAgain()=home(withRow=true){controller,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        network128(activity,false);settle(activity)
        network128(activity,true)
        val old=edge.token()
        assertTrue(edge.waiting)
        controller.pause().stop()
        assertFalse(edge.current(old) || edge.recoveryPending || edge.waiting)
        field("multipleEndpoints").setBoolean(activity,true)
        step(500)
        controller.restart().resume()
        step(500)
        assertTrue(edge.recoveryPending && !edge.waiting)
        field("multipleEndpoints").setBoolean(activity,false)
        HeldJournal().use {
            assertTrue(endpoint129(activity,null,18001))
            step(300)
            assertEquals(edge.token(),field("returnReading").get(activity))
            network128(activity,false)
        }
        settle(activity)
        assertEquals(0,attempts())
    }

    @Test fun reconnect130QuickStopDuringOldRetryHonorsOriginalDeadline()=home(withRow=true){controller,activity,peer->
        val edge=direct128(activity,peer)
        row128(activity)
        val budget=field("homeReadRetries").get(activity) as app.bluedotoff.core.CurrentReadRetry
        val due=checkNotNull(budget.fail("home",SystemClock.elapsedRealtime()))
        field("homeRetryDue").setLong(activity,due)
        val scheduled=activity.lifecycleScope.launch{delay(5_000)}
        field("currentReadRetryJob").set(activity,scheduled)
        network128(activity,false)
        network128(activity,true)
        step(250)
        assertTrue(edge.waiting && edge.recoveryPending)
        controller.pause().stop()
        assertTrue(scheduled.isCancelled)
        assertFalse(edge.recoveryPending || edge.waiting)
        step(300)
        val prior=refresh(activity)
        controller.restart().resume()
        step(500)
        assertTrue(edge.recoveryPending && edge.waiting)
        assertSame(prior,refresh(activity))
        HeldJournal().use {
            step(due-SystemClock.elapsedRealtime()-100)
            assertSame(prior,refresh(activity))
            step(350)
            assertEquals(edge.token(),field("returnReading").get(activity))
            network128(activity,false)
        }
        settle(activity)
        assertEquals(0,attempts())
    }
}
