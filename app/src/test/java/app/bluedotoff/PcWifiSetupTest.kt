package app.bluedotoff

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.provider.Settings
import app.bluedotoff.adb.*
import app.bluedotoff.core.ApplicationScope
import app.bluedotoff.core.SetupFlow
import app.bluedotoff.core.SetupStage
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PcWifiSetupTest {
    private val c get()=RuntimeEnvironment.getApplication()
    @After fun closeSession(){SetupSession.current()?.close()}

    private class RoutingWatchBinder:Binder(){
        val operations=mutableListOf<String>()
        init{attachInterface(null,WatchProtocol.DESCRIPTOR)}
        override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean{
            if(code==IBinder.INTERFACE_TRANSACTION)return super.onTransact(code,data,reply,flags)
            val response=checkNotNull(reply)
            data.enforceInterface(WatchProtocol.DESCRIPTOR)
            val request=JSONObject(data.readString().orEmpty())
            val operation=request.optString("op")
            operations+=operation
            response.writeNoException()
            response.writeString(JSONObject().put("granted",true).toString())
            return true
        }
    }

    /** A live authenticated helper makes the resident route genuinely available to WirelessWork. */
    private fun withLiveRoutingFixture(block:(RoutingWatchBinder)->Unit){
        val app=c
        val oldUsb=Settings.Global.getInt(app.contentResolver,Settings.Global.ADB_ENABLED,0)
        val oldWireless=Settings.Global.getInt(app.contentResolver,"adb_wifi_enabled",0)
        val oldDeveloper=Settings.Global.getInt(app.contentResolver,Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,0)
        val oldSource=app.applicationInfo.sourceDir
        val localPrefs=app.getSharedPreferences("local-adb",0)
        val oldGuid=localPrefs.getString("pairedGuid",null)
        val identityFile=File(app.noBackupFilesDir,"local-adb-identity.enc")
        val createdDummyIdentity=!identityFile.exists()
        try{
            assertTrue("Robolectric fixture must not reuse any saved ADB identity",createdDummyIdentity)
            LocalAdbSession.closeHeld()
            ShizukuStart.choose(app,false)
            PcStart.choose(app,false)
            app.applicationInfo.sourceDir="/data/app/fixture/base.apk"
            Settings.Global.putInt(app.contentResolver,Settings.Global.ADB_ENABLED,1)
            Settings.Global.putInt(app.contentResolver,"adb_wifi_enabled",1)
            Settings.Global.putInt(app.contentResolver,Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,1)
            shadowOf(app).denyPermissions(WirelessControls.PERMISSION)
            ForegroundState.started()
            BackgroundWatch.set(app,true)
            shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
            val cm=app.getSystemService(ConnectivityManager::class.java)
            val network=checkNotNull(cm.activeNetwork)
            val caps=NetworkCapabilities()
            NetworkCapabilities::class.java.getMethod("addTransportType",Int::class.javaPrimitiveType).invoke(caps,NetworkCapabilities.TRANSPORT_WIFI)
            NetworkCapabilities::class.java.getMethod("addCapability",Int::class.javaPrimitiveType).invoke(caps,NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
            shadowOf(cm).setNetworkCapabilities(network,caps)
            shadowOf(cm).setLinkProperties(network,LinkProperties().apply{interfaceName="wlan0"})
            assertTrue("fixture must satisfy the real Wi-Fi setup gate",WifiConnection.connected(app))

            localPrefs.edit().putString("pairedGuid","synthetic-routing-fixture").commit()
            identityFile.parentFile?.mkdirs()
            identityFile.writeBytes(byteArrayOf(0))
            val binder=RoutingWatchBinder()
            val profile=JSONObject().put("pid",123).put("uid",2000).put("selinux","u:r:shell:s0")
                .put("abiVerified",true).put("historyAbiVerified",true).put("indicatorAbiVerified",true)
                .put("fingerprint",Build.FINGERPRINT).put("oneUi","90000").put("profileId","routing-fixture")
                .put("watchProtocol",1).put("watchId","routing-fixture")
                .put("appUpdatedAt",app.packageManager.getPackageInfo(app.packageName,0).lastUpdateTime)
            assertTrue("fixture helper must be accepted as the live watch owner",
                WatchClient.attach(app,binder,profile,app.applicationInfo.sourceDir,BuildConfig.VERSION_CODE.toLong()))
            assertTrue(WatchClient.available(app))
            block(binder)
        }finally{
            runCatching{WatchClient.stopNow(app)}
            runCatching{LocalAdbSession.closeHeld()}
            BackgroundWatch.set(app,false)
            ForegroundState.stopped()
            ShizukuStart.choose(app,false)
            PcStart.choose(app,false)
            WirelessControls(app).setConsent(false)
            if(oldGuid==null)localPrefs.edit().remove("pairedGuid").commit() else localPrefs.edit().putString("pairedGuid",oldGuid).commit()
            if(createdDummyIdentity)identityFile.delete()
            Settings.Global.putInt(app.contentResolver,Settings.Global.ADB_ENABLED,oldUsb)
            Settings.Global.putInt(app.contentResolver,"adb_wifi_enabled",oldWireless)
            Settings.Global.putInt(app.contentResolver,Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,oldDeveloper)
            app.applicationInfo.sourceDir=oldSource
        }
    }

    private fun invokeRealManagementRoute(wirelessSetup:Boolean,shizukuSelected:Boolean,binder:RoutingWatchBinder){
        if(shizukuSelected)ShizukuStart.choose(c,true)
        assertFalse("permission begins ungranted",WirelessControls(c).granted)
        val runtime=AndroidSetupRuntime(c,wirelessSetup)
        assertTrue("fixture must pass every real enableManagement precondition",
            ForegroundState.active&&runtime.developer&&runtime.wifiConnected&&runtime.paired&&runtime.wireless&&!runtime.busy)
        assertFalse("setup must permit the standalone route even while Shizuku is selected",runtime.pcStart)
        val error=runCatching{runtime.enableManagement(45678)}.exceptionOrNull()
        assertNotNull("the synthetic encrypted pairing identity intentionally cannot open a local ADB session",error)
        assertTrue("setup must not issue a self-grant request through the resident helper",binder.operations.none{it=="GRANT_SELF_WIRELESS_PERMISSION"})
        assertTrue("the existing helper remains live after routing",WatchClient.available(c))
        assertFalse("failed setup returns its consent",WirelessControls(c).consent)
    }

    @Test fun managementSwitchFromLiveShizukuHelperForcesWirelessSetupRoute(){
        withLiveRoutingFixture{binder->invokeRealManagementRoute(wirelessSetup=true,shizukuSelected=true,binder)}
    }

    @Test fun managementSetupWithLiveWirelessHelperAlsoForcesStandaloneRoute(){
        withLiveRoutingFixture{binder->invokeRealManagementRoute(wirelessSetup=false,shizukuSelected=false,binder)}
    }

    /** Demonstrates that this same live Binder fixture records the old unforced resident route's real self-grant call. */
    @Test fun liveResidentRouteWouldRecordTheSelfGrantWhenWirelessIsNotForced(){
        withLiveRoutingFixture{binder->
            WirelessControls(c).setConsent(true)
            WirelessWork.run(c,true,45678,standalone=true){backend->backend.grantSelfAutomaticPermission()}
            assertTrue("the unforced route actually sent the resident grant operation",binder.operations.contains("GRANT_SELF_WIRELESS_PERMISSION"))
        }
    }

    @Test fun openingWirelessSetupDoesNotDiscardTheWorkingPcChoice(){
        val c=RuntimeEnvironment.getApplication()
        PcStart.choose(c,true)
        val prefs=c.getSharedPreferences("ui-state",0)
        prefs.edit().putBoolean("pcStartWatchOn",true).commit()
        val controller=Robolectric.buildActivity(MainActivity::class.java).create()
        try{
            MainActivity::class.java.getDeclaredMethod("wifiSetup").apply{isAccessible=true}.invoke(controller.get())
            val intent=shadowOf(controller.get()).nextStartedActivity
            assertEquals(LocalAdbSetupActivity::class.java.name,intent.component!!.className)
            assertTrue(intent.getBooleanExtra(LocalAdbSetupActivity.WIRELESS_SETUP,false))
            assertTrue("Opening setup is not a successful switch to Wi-Fi",PcStart.chosen(c))
            assertTrue("The existing watch ownership must survive a cancelled setup",prefs.getBoolean("pcStartWatchOn",false))
        }finally{controller.destroy()}
    }
    @Test fun cancelledAndRecreatedWirelessSetupKeepsThePcRestartAdvice(){
        PcStart.choose(c,true)
        c.getSharedPreferences("ui-state",0).edit().putBoolean("pcStartWatchOn",true).commit()
        val intent=Intent(c,LocalAdbSetupActivity::class.java).putExtra(LocalAdbSetupActivity.WIRELESS_SETUP,true)
        val controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,intent).setup()
        try{
            assertFalse(SetupSession.current()!!.facts.pcStart)
            assertTrue(PcStart.chosen(c))
            controller.recreate()
            assertFalse(SetupSession.current()!!.facts.pcStart)
            controller.get().onBackPressedDispatcher.onBackPressed()
            assertTrue(controller.get().isFinishing)
            assertTrue(PcStart.chosen(c))
            assertTrue(c.getSharedPreferences("ui-state",0).getBoolean("pcStartWatchOn",false))
            assertTrue(WatchNotification.advice(true,false,PcStart.chosen(c)).contains("PC"))
        }finally{controller.pause().stop().destroy()}
        // A new process has only the saved PC choice, without the abandoned wireless session.
        assertTrue(AndroidSetupRuntime(c).pcStart)
    }
    @Test fun onlyTheSuccessfulWirelessSetupClearsThePcChoice()=verifyWirelessCompletion(false)
    @Test fun successfulWirelessCleanupMayTurnWirelessOffBeforeCommittingTheChoice()=verifyWirelessCompletion(true)
    private fun verifyWirelessCompletion(exitAfterVerify:Boolean){
        PcStart.choose(c,true)
        val prefs=c.getSharedPreferences("ui-state",0)
        prefs.edit().putBoolean("welcomed",true).putBoolean("pcStartWatchOn",true).commit()
        ScopePreferences(c).select(ApplicationScope.NORMAL)
        val runtime=FakeSetupRuntime().apply{paired=true;this.exitAfterVerify=exitAfterVerify;connectEndpoint=LocalAdbDiscovery.Endpoint("saved",42000)}
        val queue=SetupQueue()
        val session=SetupSession(c,runtime,queue)
        SetupSession::class.java.getDeclaredField("active").apply{isAccessible=true}.set(null,session)
        val intent=Intent(c,LocalAdbSetupActivity::class.java).putExtra(LocalAdbSetupActivity.WIRELESS_SETUP,true)
        val controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,intent).setup()
        try{
            assertTrue(PcStart.chosen(c))
            queue.next();shadowOf(Looper.getMainLooper()).idle()
            assertEquals(SetupStage.READY,SetupFlow.stage(session.facts))
            assertEquals(!exitAfterVerify,session.facts.wireless)
            assertTrue(controller.get().isFinishing)
            assertFalse(PcStart.chosen(c))
            assertFalse(prefs.contains("pcStartWatchOn"))
            assertEquals(1,runtime.connectCalls)
            assertNull(prefs.getString("setupNotice",null))
        }finally{controller.pause().stop().destroy();session.close()}
    }
    @Test fun explicitPcChoiceInWirelessSetupRemainsPcAfterReopening(){
        PcStart.choose(c,true)
        val runtime=AndroidSetupRuntime(c,true)
        assertFalse(runtime.pcStart)
        assertTrue(PcStart.chosen(c))
        runtime.choosePcStart(true)
        assertTrue(runtime.pcStart)
        assertTrue(AndroidSetupRuntime(c).pcStart)
    }
    @Test fun backAtDeveloperSettingsRestoresPreTrialWatch() = cancelAtDeveloperOptions(false)
    @Test fun backAtDeveloperSettingsCancelsNewShizukuChoice() = cancelAtDeveloperOptions(true)
    // Robolectric is not a Samsung device. Only replace the device check, keep real preference writes.
    private fun supportedSession(wireless:Boolean=false){
        val runtime=object:SetupRuntime by AndroidSetupRuntime(c,wireless){override val supported=true}
        SetupSession::class.java.getDeclaredField("active").apply{isAccessible=true}.set(null,SetupSession(c,runtime,SetupQueue()))
    }
    private fun cancelAtDeveloperOptions(shizuku:Boolean) {
        supportedSession()
        Settings.Global.putInt(c.contentResolver,Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,0)
        shadowOf(c).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val prefs=c.getSharedPreferences("ui-state",0)
        prefs.edit().putBoolean("welcomed",true).commit()
        BackgroundWatch.set(c,false)
        val controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java).setup()
        try {
            LocalAdbSetupActivity::class.java.getDeclaredMethod(if(shizuku)"chooseShizuku" else "startPc")
                .apply{isAccessible=true}.invoke(controller.get())
            controller.recreate()
            assertEquals(SetupStage.DEVELOPER_OPTIONS_OFF,SetupFlow.stage(SetupSession.current()!!.facts))
            assertTrue(PcStart.chosen(c)&&BackgroundWatch.enabled(c))
            controller.get().onBackPressedDispatcher.onBackPressed()
            assertFalse(PcStart.chosen(c)||ShizukuStart.chosen(c)||BackgroundWatch.enabled(c))
            assertFalse(prefs.getBoolean("pcStartWatchOn",false))
        } finally {controller.pause().stop().destroy()}
    }
    @Test fun cancellingPcTrialWhileHelperIsCheckingKeepsLiveShizuku() {
        withLiveRoutingFixture {
            ShizukuStart.choose(c,true)
            supportedSession(wireless=true)
            c.getSharedPreferences("ui-state",0).edit().putBoolean("welcomed",true).commit()
            val intent=Intent(c,LocalAdbSetupActivity::class.java).putExtra(LocalAdbSetupActivity.WIRELESS_SETUP,true)
            val controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,intent).setup()
            try {
                LocalAdbSetupActivity::class.java.getDeclaredMethod("startPc").apply{isAccessible=true}.invoke(controller.get())
                val facts=SetupSession.current()!!.facts
                assertTrue(facts.pcStart&&facts.pcHelper&&!facts.shizuku&&!facts.verified)
                assertEquals(SetupStage.VERIFYING,SetupFlow.stage(facts))
                controller.get().onBackPressedDispatcher.onBackPressed()
                assertTrue(PcStart.chosen(c)&&ShizukuStart.chosen(c))
                assertTrue(BackgroundWatch.enabled(c)&&WatchClient.available(c))
            } finally {controller.pause().stop().destroy()}
        }
    }
    @Test fun cancellingPcTrialAfterRecreationRestoresShizukuAndItsWatch() = cancelTrial(true)
    @Test fun cancellingPcTrialDoesNotTurnOnADisabledShizukuWatch() = cancelTrial(false)
    private fun cancelTrial(watch:Boolean) {
        ShizukuStart.choose(c,true)
        supportedSession(wireless=true)
        BackgroundWatch.set(c,watch)
        val ui=c.getSharedPreferences("ui-state",0)
        ui.edit().putBoolean("welcomed",true).putBoolean("pcStartWatchOn",watch).commit()
        val intent=Intent(c,LocalAdbSetupActivity::class.java).putExtra(LocalAdbSetupActivity.WIRELESS_SETUP,true)
        val controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,intent).setup()
        try {
            fun step(name:String){LocalAdbSetupActivity::class.java.getDeclaredMethod(name).apply{isAccessible=true}.invoke(controller.get())}
            step("startPc")
            assertTrue(PcStart.chosen(c)&&!ShizukuStart.chosen(c)&&BackgroundWatch.enabled(c))
            controller.recreate()
            controller.get().onBackPressedDispatcher.onBackPressed()
            assertTrue(PcStart.chosen(c)&&ShizukuStart.chosen(c))
            assertEquals(watch,BackgroundWatch.enabled(c))
            assertEquals(watch,ui.getBoolean("pcStartWatchOn",false))
            assertTrue(shadowOf(controller.get()).nextStartedActivity.getBooleanExtra(LocalAdbSetupActivity.WIRELESS_SETUP,false))
        } finally {controller.pause().stop().destroy()}
    }
    @Test fun confirmingExistingPcWhileExploringWifiDoesNotMakeBackUndoTheOriginalChoice(){
        PcStart.choose(c,true)
        BackgroundWatch.set(c,true)
        c.getSharedPreferences("ui-state",0).edit().putBoolean("welcomed",true).putBoolean("pcStartWatchOn",true).commit()
        val intent=Intent(c,LocalAdbSetupActivity::class.java).putExtra(LocalAdbSetupActivity.WIRELESS_SETUP,true)
        val controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,intent).setup()
        try {
            LocalAdbSetupActivity::class.java.getDeclaredMethod("startPc").apply{isAccessible=true}.invoke(controller.get())
            controller.recreate()
            assertFalse(controller.get().intent.getBooleanExtra("app.bluedotoff.PC_CHOSEN_HERE",false))
            controller.get().onBackPressedDispatcher.onBackPressed()
            assertTrue(PcStart.chosen(c))
            assertTrue(BackgroundWatch.enabled(c))
        } finally {controller.pause().stop().destroy()}
    }
    @Test fun choosingPcAgainSurvivesRestorationWithTheOriginalWirelessIntent(){
        PcStart.choose(c,true)
        val intent=Intent(c,LocalAdbSetupActivity::class.java).putExtra(LocalAdbSetupActivity.WIRELESS_SETUP,true)
        var controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,Intent(intent)).setup()
        try{
            LocalAdbSetupActivity::class.java.getDeclaredMethod("startPc").apply{isAccessible=true}.invoke(controller.get())
            assertFalse(controller.get().intent.hasExtra(LocalAdbSetupActivity.WIRELESS_SETUP))
            assertTrue(SetupSession.current()!!.facts.pcStart)
            val saved=Bundle()
            controller.pause().saveInstanceState(saved).stop().destroy()
            SetupSession.current()?.close()
            controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,Intent(intent)).create(saved).start().resume()
            assertTrue(SetupSession.current()!!.facts.pcStart)
            assertTrue(PcStart.chosen(c))
        }finally{controller.pause().stop().destroy()}
    }
    /** 1.3.7 review (Gemini, Codex): backing out of Settings' switch to Shizuku returns to PC start with its watch on. */
    /** 1.3.7 review (Gemini): in Shizuku mode, "백그라운드 감시 켜기" and then backing out keeps Shizuku mode, and a
     *  back-out note left by an older switch cannot send the user to PC start. */
    @Test fun turningTheWatchOnInShizukuModeIsNotANewChoice(){
        val prefs=c.getSharedPreferences("ui-state",0)
        ShizukuStart.choose(c,true);prefs.edit().putBoolean("shizukuFromPc",true).commit()
        val controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,Intent(c,LocalAdbSetupActivity::class.java)).setup()
        try{
            LocalAdbSetupActivity::class.java.getDeclaredMethod("chooseShizuku").apply{isAccessible=true}.invoke(controller.get())
            assertTrue(BackgroundWatch.enabled(c))
            assertFalse(controller.get().intent.hasExtra("app.bluedotoff.PC_CHOSEN_HERE"))
            LocalAdbSetupActivity::class.java.getDeclaredMethod("stopShizuku").apply{isAccessible=true}.invoke(controller.get())
            assertTrue("The mode stays until a wireless setup passes; an older switch's note is not read",ShizukuStart.chosen(c))
            assertTrue(shadowOf(controller.get()).nextStartedActivity.getBooleanExtra(LocalAdbSetupActivity.WIRELESS_SETUP,false))
        }finally{controller.pause().stop().destroy();BackgroundWatch.set(c,false);prefs.edit().clear().commit()}
    }
    @Test fun backingOutOfTheShizukuSwitchKeepsThePcWatch()=verifyShizukuBackOut(fromPc=true,watchOn=true)
    @Test fun backingOutOfTheShizukuSwitchKeepsAPcWatchTheUserTurnedOff()=verifyShizukuBackOut(fromPc=true,watchOn=false)
    @Test fun backingOutOfTheShizukuSwitchFromDirectTurnsItsWatchOffAgain()=verifyShizukuBackOut(fromPc=false,watchOn=false)
    private fun verifyShizukuBackOut(fromPc:Boolean,watchOn:Boolean){
        val prefs=c.getSharedPreferences("ui-state",0)
        if(fromPc){PcStart.choose(c,true);prefs.edit().putBoolean("pcStartWatchOn",true).commit()}
        BackgroundWatch.set(c,watchOn)
        LocalAdbSetupActivity.beginShizukuSwitch(c)
        assertTrue(BackgroundWatch.enabled(c));assertTrue(prefs.getBoolean("pcStartWatchOn",false))
        val intent=Intent(c,LocalAdbSetupActivity::class.java).putExtra(LocalAdbSetupActivity.SHIZUKU_SWITCH,true)
        val controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,intent).setup()
        try{
            LocalAdbSetupActivity::class.java.getDeclaredMethod("stopShizuku").apply{isAccessible=true}.invoke(controller.get())
            assertFalse(ShizukuStart.chosen(c))
            assertEquals(fromPc,PcStart.chosen(c))
            assertEquals("The watch is back as it was before the switch",watchOn,BackgroundWatch.enabled(c))
            assertEquals("PC start keeps its own note",fromPc,prefs.getBoolean("pcStartWatchOn",false))
            assertFalse(prefs.contains("shizukuFromPc")||prefs.contains("shizukuWatchWasOff")||prefs.contains("shizukuNoteWas"))
        }finally{controller.pause().stop().destroy();BackgroundWatch.set(c,false);prefs.edit().clear().commit()}
    }
    @Test fun failedWirelessVerificationKeepsThePcChoiceAndWatch(){
        PcStart.choose(c,true)
        val prefs=c.getSharedPreferences("ui-state",0)
        prefs.edit().putBoolean("welcomed",true).putBoolean("pcStartWatchOn",true).putBoolean("backgroundWatch",true).commit()
        ScopePreferences(c).select(ApplicationScope.NORMAL)
        val runtime=FakeSetupRuntime().apply{paired=true;connectFailure=true;connectEndpoint=LocalAdbDiscovery.Endpoint("saved",42000)}
        val queue=SetupQueue()
        val session=SetupSession(c,runtime,queue)
        SetupSession::class.java.getDeclaredField("active").apply{isAccessible=true}.set(null,session)
        val intent=Intent(c,LocalAdbSetupActivity::class.java).putExtra(LocalAdbSetupActivity.WIRELESS_SETUP,true)
        val controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,intent).setup()
        try{
            queue.next();shadowOf(Looper.getMainLooper()).idle()
            assertFalse(session.facts.verified)
            assertFalse(controller.get().isFinishing)
            assertTrue(PcStart.chosen(c))
            assertTrue(prefs.getBoolean("pcStartWatchOn",false))
            assertTrue(BackgroundWatch.enabled(c))
        }finally{controller.pause().stop().destroy();session.close()}
    }
    @Test fun wirelessRetryReplacesAnOldPcSessionButSurvivesRecreation(){
        PcStart.choose(c,true)
        val old=SetupSession.acquire(c)
        old.refresh();assertTrue(old.facts.pcStart)
        val wireless=SetupSession.acquire(c,wirelessSetup=true)
        wireless.refresh()
        assertNotSame(old,wireless)
        assertFalse(wireless.facts.pcStart)
        assertSame(wireless,SetupSession.acquire(c,wirelessSetup=true))
        assertTrue(PcStart.chosen(c))
    }
}
