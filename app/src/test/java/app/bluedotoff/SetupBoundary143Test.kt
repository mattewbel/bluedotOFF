package app.bluedotoff

import android.app.Application
import android.net.*
import android.os.Looper
import android.provider.Settings
import app.bluedotoff.adb.*
import app.bluedotoff.core.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class SetupBoundary143Test {
    private val app get()=RuntimeEnvironment.getApplication()
    private val env=FakeSetupRuntime()
    private val queue=SetupQueue()
    private val trace=mutableListOf<Boolean>()
    private var current:SetupSession?=null
    private fun newSession():SetupSession {
        val platform=AndroidSetupRuntime(app)
        val port=object:SetupRuntime by env {
            override fun keepPairingAlive(required:Boolean):Boolean {
                trace.add(required)
                return platform.keepPairingAlive(required)
            }
        }
        val s=SetupSession(app,port,SetupQueue())
        current=s
        ReflectionHelpers.setStaticField(SetupSession::class.java,"active",s)
        s.attach{}
        return s
    }
    @Before fun before(){
        app.getSharedPreferences("ui-state",0).edit().putBoolean("welcomed",true).commit()
        ScopePreferences(app).select(ApplicationScope.GROUPS)
    }
    @After fun after(){
        current?.close()
        while(ForegroundState.active)ForegroundState.stopped()
        shadowOf(Looper.getMainLooper()).idle()
    }
    @Test fun deniedAfterWirelessOn(){
        ForegroundState.started();env.broad=false
        val s=newSession()
        assertEquals(SetupStage.NEARBY_PERMISSION,SetupFlow.stage(s.facts))
        trace.clear()
        s.skipNearby()
        assertNull(shadowOf(app).nextStartedService)
        assertTrue(s.manualInput)
        assertFalse(PairingLifetimeService.isRequested)
        assertFalse("No request should have started",trace.contains(true))
    }
    @Test fun wirelessOffControl(){
        ForegroundState.started();env.broad=false;env.wireless=false
        val s=newSession();trace.clear();s.skipNearby()
        assertTrue(s.manualInput);assertFalse(trace.contains(true))
    }
    @Test fun deniedThenOpenAgain(){
        ForegroundState.started();env.broad=false;env.wireless=false
        val s=newSession();s.skipNearby();assertTrue(s.manualInput);s.close()
        env.wireless=true
        val later=newSession()
        assertTrue("Denial should still use direct input",later.manualInput)
    }
    @Test fun beforeStartThenResume(){
        assertFalse(ForegroundState.active)
        val s=newSession()
        ForegroundState.started()
        s.resume()
        assertFalse("Notification path should remain available",s.manualInput)
    }
    private fun directFixture():WirelessControls{
        val cm=app.getSystemService(ConnectivityManager::class.java)
        val wifi=checkNotNull(cm.activeNetwork)
        val caps=NetworkCapabilities()
        NetworkCapabilities::class.java.getMethod("addTransportType",Int::class.javaPrimitiveType).invoke(caps,NetworkCapabilities.TRANSPORT_WIFI)
        NetworkCapabilities::class.java.getMethod("addCapability",Int::class.javaPrimitiveType).invoke(caps,NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
        shadowOf(cm).setNetworkCapabilities(wifi,caps)
        shadowOf(cm).setLinkProperties(wifi,LinkProperties().apply{interfaceName="wlan0"})
        val controls=WirelessControls(app)
        app.getSharedPreferences("local-adb",0).edit().putString("pairedGuid","fixture").commit()
        File(app.noBackupFilesDir,"local-adb-identity.enc").writeText("Robolectric test marker")
        Settings.Global.putInt(app.contentResolver,Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,1)
        Settings.Global.putInt(app.contentResolver,"adb_wifi_enabled",0)
        shadowOf(app).grantPermissions(WirelessControls.PERMISSION)
        controls.setConsent(true)
        ForegroundState.started();assertTrue(controls.mayStart(true))
        return controls
    }
    @Test fun setupNeverClaimsAPreviouslyEnabledSwitch(){
        val controls=directFixture()
        Settings.Global.putInt(app.contentResolver,"adb_wifi_enabled",1)
        AndroidSetupRuntime(app).foregroundUse()
        assertFalse(WirelessWork.setupOwned(app))
        ForegroundState.stopped()
        WirelessWork.releaseIfHidden(app)
        assertTrue(controls.wireless)
    }
    @Test fun permissionLossLeavesReviewAndNoAuthorityAfterRegrant(){
        val controls=directFixture()
        AndroidSetupRuntime(app).foregroundUse()
        assertTrue(WirelessWork.setupOwned(app))
        shadowOf(app).denyPermissions(WirelessControls.PERMISSION)
        ForegroundState.stopped()
        WirelessWork.releaseIfHidden(app)
        assertTrue(controls.wireless)
        assertTrue(WirelessWork.needsReview(app))
        shadowOf(app).grantPermissions(WirelessControls.PERMISSION)
        WirelessWork.releaseIfHidden(app)
        assertTrue(controls.wireless)
    }
    @Test fun setupExitAfterConsentWithdrawalCannotDisable(){
        val controls=directFixture()
        AndroidSetupRuntime(app).foregroundUse()
        controls.setConsent(false)
        ForegroundState.stopped()
        WirelessWork.releaseIfHidden(app)
        assertFalse(WirelessWork.setupOwned(app))
        assertTrue(controls.wireless)
    }
    @Test fun directSettingsLeaveBeforeLookup(){
        val controls=directFixture()
        AndroidSetupRuntime(app).foregroundUse()
        assertTrue(controls.wireless)
        ForegroundState.stopped()
        WirelessWork.releaseIfHidden(app)
        assertFalse(controls.wireless)
        assertFalse(WirelessWork.needsReview(app))
    }
    @Test fun connectionRetryAfterCleanup(){
        env.finalCheckResolved=false;env.paired=true
        env.connectEndpoint=LocalAdbDiscovery.Endpoint("test",42000)
        var retries=0
        val port=object:SetupRuntime by env {
            override val mayResumeManagedCheck get()=env.intentionalExit&&!env.wireless
            override fun resumeManagedCheck():Boolean{
                retries++;env.intentionalExit=false;env.wireless=true
                return true
            }
            override fun verifyConnection(port:Int,started:()->Unit,current:()->Boolean){
                env.wireless=false;env.intentionalExit=true
                throw java.io.IOException("synthetic failed connection after cleanup")
            }
        }
        val s=SetupSession(app,port,queue);current=s;s.attach{}
        assertEquals(1,queue.tasks.size)
        queue.next()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2300))
        assertEquals(1,queue.tasks.size)
        assertEquals(1,retries)
        queue.next()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2300))
        assertEquals(SetupStage.CONNECTION_RECOVERY,SetupFlow.stage(s.facts))
        assertTrue(queue.tasks.isEmpty())
        assertEquals(1,retries)
        s.retryConnection()
        assertEquals(2,retries)
        assertTrue("A new attempt should be queued when the connection is automatically managed",queue.tasks.isNotEmpty())
    }
    private fun startRePairing():Pair<WirelessControls,SetupSession>{
        val controls=directFixture()
        AndroidSetupRuntime(app).foregroundUse()
        assertTrue(WirelessWork.setupOwned(app))
        env.paired=true;env.wireless=true
        val session=newSession()
        session.beginPairing()
        assertTrue(session.pairingNeeded)
        ForegroundState.stopped()
        return controls to session
    }
    private fun waitForOff(controls:WirelessControls){
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        val deadline=System.nanoTime()+3_000_000_000L
        // The radio can already be off just before the release thread clears its owner.
        while((controls.wireless || WirelessWork.setupOwned(app)) && System.nanoTime()<deadline)Thread.sleep(20)
        assertFalse(controls.wireless)
        assertFalse(WirelessWork.setupOwned(app))
    }
    @Test fun delayedHomeCleanupCannotInterruptRePairingInSettings(){
        val (controls,s)=startRePairing()
        WirelessWork.releaseIfHidden(app)
        assertTrue("Active pairing must retain its setup-owned switch",controls.wireless)
        s.close()
        waitForOff(controls)
    }
    @Test fun dismissWhileAwayAfterRePairingReleasesTheSwitch(){
        val (controls,s)=startRePairing()
        s.close()
        waitForOff(controls)
    }
    @Test fun expiredRePairingReleasesTheSwitch(){
        val (controls,s)=startRePairing()
        s.pairingLifetimeExpired()
        waitForOff(controls)
    }
}
