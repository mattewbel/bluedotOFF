package app.bluedotoff

import android.app.Application
import android.net.*
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import app.bluedotoff.adb.*
import app.bluedotoff.core.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class,shadows=[RefusedWirelessSettings::class])
@LooperMode(LooperMode.Mode.PAUSED)
class AutoBlockerHomeTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private val activityType=MainActivity::class.java
    private val sdk=Build.VERSION.SDK_INT
    private val maker=Build.MANUFACTURER
    private val abis=Build.SUPPORTED_ABIS
    private val fixtureKey get()=File(app.noBackupFilesDir,"local-adb-identity.enc")
    private val entry get()=Entry(Identity("fixture.maps",0,10689,listOf("fixture"),1,1,1),"Maps",256,true,
        TargetState.APPLIED,1,Build.FINGERPRINT+"|fixture",BootSession.current(app),true,settlingVerified=true)
    private fun call(a:MainActivity,name:String):Any?=activityType.getDeclaredMethod(name).apply{isAccessible=true}.invoke(a)
    private fun model(a:MainActivity)=call(a,"getModel") as UiModel
    private fun seed(a:MainActivity,m:UiModel){
        activityType.getDeclaredMethod("setModel",UiModel::class.java).apply{isAccessible=true}.invoke(a,m)
    }
    @Before fun start(){
        Settings.Global.putInt(app.contentResolver,Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,1)
        Settings.Global.putInt(app.contentResolver,"adb_wifi_enabled",0)
        WirelessControls(app).setConsent(true);shadowOf(app).grantPermissions(WirelessControls.PERMISSION)
        app.getSharedPreferences("ui-state",0).edit().putBoolean("welcomed",true).commit()
        app.getSharedPreferences("local-adb",0).edit().putString("pairedGuid","test").commit()
        fixtureKey.writeText("test existence marker")
        ScopePreferences(app).select(ApplicationScope.ALL)
        val cm=app.getSystemService(ConnectivityManager::class.java)
        val n=checkNotNull(cm.activeNetwork);val caps=NetworkCapabilities()
        NetworkCapabilities::class.java.getMethod("addTransportType",Int::class.javaPrimitiveType).invoke(caps,NetworkCapabilities.TRANSPORT_WIFI)
        NetworkCapabilities::class.java.getMethod("addCapability",Int::class.javaPrimitiveType).invoke(caps,NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
        shadowOf(cm).setNetworkCapabilities(n,caps);shadowOf(cm).setLinkProperties(n,LinkProperties().apply{interfaceName="wlan0"})
        ForegroundState.started();ForegroundState.resumed()
        RefusedWirelessSettings.enableAttempts=0;RefusedWirelessSettings.rejectWrite=false;RefusedWirelessSettings.missingRead=false;RefusedWirelessSettings.acceptEnable=false
        StartupScanHandoff.cache.invalidate()
    }
    @After fun stop(){
        ReflectionHelpers.setStaticField(Build.VERSION::class.java,"SDK_INT",sdk)
        ReflectionHelpers.setStaticField(Build::class.java,"MANUFACTURER",maker)
        ReflectionHelpers.setStaticField(Build::class.java,"SUPPORTED_ABIS",abis)
        ForegroundState.paused();ForegroundState.stopped();fixtureKey.delete()
        AutoBlocker.suspected=false;StartupScanHandoff.cache.invalidate()
    }
    private fun checkRegistered(a:MainActivity,seconds:Long=6){
        ReflectionHelpers.setStaticField(Build.VERSION::class.java,"SDK_INT",37)
        ReflectionHelpers.setStaticField(Build::class.java,"MANUFACTURER","samsung")
        ReflectionHelpers.setStaticField(Build::class.java,"SUPPORTED_ABIS",arrayOf("arm64-v8a"))
        call(a,"recheck")
        val until=System.nanoTime()+seconds*1_000_000_000L
        while(!model(a).lastCheckFailed&&System.nanoTime()<until){shadowOf(Looper.getMainLooper()).idle();Thread.sleep(10)}
        assertTrue(model(a).lastCheckFailed)
    }
    private fun withHomeReview(test:(MainActivity,HomeSignals,String)->Unit){
        val controller=Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val a=controller.get()
            val visit=activityType.getDeclaredField("watchVisit").apply{isAccessible=true}
            visit.set(a,visit.type.getDeclaredConstructor().apply{isAccessible=true}.newInstance())
            val pending=entry.copy(state=TargetState.NEEDS_REAPPLY_UPDATE)
            val other=entry.copy(identity=entry.identity.copy(packageName="fixture.other",uid=10722),invariantDigest="fixture",bootSession="count:1")
            listOf(pending,other).forEach{assertTrue(JournalStore(app).commit(it))}
            app.getSharedPreferences("ui-state",0).edit().putBoolean("autoReapply",true).putBoolean("backgroundWatch",false).commit()
            seed(a,UiModel(gate=Gate.READY,entries=listOf(pending,other),paired=true,connected=true,
                automaticReady=true,autoManagement=true,autoPermission=true,autoReapply=true,scopeResolved=true,wifiConnected=true))
            RefusedWirelessSettings.rejectWrite=true
            val signals=activityType.getDeclaredField("homeSignals").apply{isAccessible=true}.get(a) as HomeSignals
            test(a,signals,other.identity.packageName)
            assertFalse(BatchRuntime.state.value.busy)
        }finally{controller.destroy()}
    }
    @Test fun reviewingNeverDropsAnUnrelatedHintOrReusesItsInFlightRead()=withHomeReview { a,signals,pkg ->
        val blocker=kotlinx.coroutines.Job()
        try{
            activityType.getDeclaredField("refreshJob").apply{isAccessible=true}.set(a,blocker)
            assertTrue(signals.offer(model(a),pkg))
            val prior=checkNotNull(signals.take(model(a)){true})
            call(a,"openReapplyReview")
            assertFalse(prior.current())
            assertEquals(setOf(pkg),signals.pending())
            call(a,"drainHomeSignals")
            call(a,"closeReapplyReview")
            assertEquals(setOf(pkg),signals.pending())
            activityType.getDeclaredMethod("autoReapplyChanged",Boolean::class.javaPrimitiveType)
                .apply{isAccessible=true}.invoke(a,false)
            assertTrue(signals.pending().isEmpty())
        }finally{blocker.cancel()}
    }
    @Test fun unrelatedHintsDuringReviewResumeOnlyAfterDismissal()=withHomeReview { a,signals,pkg ->
        val hint=activityType.getDeclaredMethod("onHomePackageChanged",String::class.java).apply{isAccessible=true}
        call(a,"openReapplyReview")
        repeat(4){hint.invoke(a,pkg);hint.invoke(a,entry.identity.packageName)}
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(2500))
        assertEquals(setOf(pkg),signals.pending())
        assertNull(activityType.getDeclaredField("refreshJob").apply{isAccessible=true}.get(a))
        call(a,"closeReapplyReview")
        assertEquals(setOf(pkg),signals.pending())
        assertTrue((activityType.getDeclaredField("signalJob").apply{isAccessible=true}.get(a) as kotlinx.coroutines.Job).isActive)
    }
    @Test fun dismissalDoesNotPreventALaterIndependentChangeOfAVerifiedApp()=withHomeReview { a,signals,_ ->
        val hint=activityType.getDeclaredMethod("onHomePackageChanged",String::class.java).apply{isAccessible=true}
        call(a,"openReapplyReview")
        val applied=entry.copy(invariantDigest="fixture",bootSession="count:1")
        seed(a,model(a).copy(entries=listOf(applied)))
        hint.invoke(a,entry.identity.packageName)
        assertTrue(signals.pending().isEmpty())
        call(a,"closeReapplyReview")
        assertTrue(signals.pending().isEmpty())
        hint.invoke(a,entry.identity.packageName)
        assertEquals(setOf(entry.identity.packageName),signals.pending())
    }
    @Test fun wifiReturnWaitsForReviewInsteadOfSpendingAdmissionRetry()=withHomeReview { a,_,_ ->
        val cm=app.getSystemService(ConnectivityManager::class.java)
        val network=checkNotNull(cm.activeNetwork)
        val caps=checkNotNull(cm.getNetworkCapabilities(network))
        for(cap in NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build().capabilities)
            NetworkCapabilities::class.java.getMethod("addCapability",Int::class.javaPrimitiveType).invoke(caps,cap)
        val wifi=activityType.getDeclaredField("wifiReturn").apply{isAccessible=true}.get(a) as WifiReturnCheck
        val read=activityType.getDeclaredField("refreshJob").apply{isAccessible=true}
        shadowOf(cm).setNetworkCapabilities(network,NetworkCapabilities())
        wifi.linkLost(true)
        call(a,"openReapplyReview")
        assertTrue(model(a).reapplyReview!!.waitingForWifi)
        shadowOf(cm).setNetworkCapabilities(network,caps)
        assertTrue(HomeWifiObserver.connected(a,true))
        activityType.getDeclaredMethod("homeWifiChanged",HomeWifiObserver.Change::class.java)
            .apply{isAccessible=true}.invoke(a,HomeWifiObserver.Change.READY)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4))
        assertTrue(wifi.waiting);assertNull(read.get(a))
        assertNull(activityType.getDeclaredField("admissionRetry").apply{isAccessible=true}.get(a))
        call(a,"closeReapplyReview")
        settle{read.get(a)!=null}
    }
    private fun offlineReview(block:(MainActivity,()->Unit)->Unit) {
        val cm=app.getSystemService(ConnectivityManager::class.java)
        val network=checkNotNull(cm.activeNetwork)
        val caps=checkNotNull(cm.getNetworkCapabilities(network))
        shadowOf(cm).setNetworkCapabilities(network,NetworkCapabilities())
        val controller=Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val a=controller.get()
            val visit=activityType.getDeclaredField("watchVisit").apply{isAccessible=true}
            visit.set(a,visit.type.getDeclaredConstructor().apply{isAccessible=true}.newInstance())
            val pending=entry.copy(state=TargetState.NEEDS_REAPPLY_UPDATE)
            assertTrue(JournalStore(app).commit(pending))
            seed(a,UiModel(gate=Gate.READY,entries=listOf(pending),lastCheckedAt=123L,paired=true,
                autoManagement=true,autoPermission=true,autoReapply=false,scopeResolved=true))
            app.getSharedPreferences("ui-state",0).edit().putBoolean("autoReapply",false).commit()
            assertFalse(WifiConnection.connected(app))
            assertFalse(WatchClient.available(app))
            RefusedWirelessSettings.rejectWrite=true
            block(a){shadowOf(cm).setNetworkCapabilities(network,caps)}
            assertFalse(BatchRuntime.state.value.busy)
            assertFalse(model(a).autoReapply)
            assertEquals(123L,model(a).lastCheckedAt)
            assertEquals(listOf(pending),model(a).entries)
        }finally{controller.destroy()}
    }
    private fun settle(predicate:()->Boolean){
        val until=System.nanoTime()+6_000_000_000L
        while(!predicate()&&System.nanoTime()<until){
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            Thread.sleep(4)
        }
        assertTrue(predicate())
    }
    @Test fun offlineReviewSurvivesWifiPanelAndRetriesOnlyOnceEvenWithAutoOff()=offlineReview { a,online ->
        call(a,"openReapplyReview")
        val waiting=checkNotNull(model(a).reapplyReview)
        assertTrue(waiting.waitingForWifi);assertFalse(waiting.loading);assertTrue(waiting.error.isEmpty())
        assertEquals(0,RefusedWirelessSettings.enableAttempts)
        call(a,"openReviewWifi")
        assertEquals(Settings.Panel.ACTION_WIFI,shadowOf(a).nextStartedActivity.action)
        online()
        repeat(3){call(a,"resumeWaitingReview")}
        val checking=checkNotNull(model(a).reapplyReview)
        assertTrue(checking.loading);assertFalse(checking.waitingForWifi)
        assertEquals(waiting.generation+1,checking.generation)
        settle{model(a).reapplyReview?.error?.isNotBlank()==true}
        val failed=checkNotNull(model(a).reapplyReview)
        assertFalse(failed.waitingForWifi);assertFalse(failed.loading)
        assertNotEquals(WirelessWork.WirelessRequired().message,failed.error)
        call(a,"resumeWaitingReview")
        assertEquals(failed,model(a).reapplyReview)
        assertEquals(1,RefusedWirelessSettings.enableAttempts)
        call(a,"openReapplyReview")
        assertTrue(model(a).reapplyReview!!.loading)
        settle{model(a).reapplyReview?.error?.isNotBlank()==true}
        assertEquals(2,RefusedWirelessSettings.enableAttempts)
    }
    @Test fun dismissCancelsWifiWaitAndAnyLateCompletion()=offlineReview { a,online ->
        call(a,"openReapplyReview");call(a,"closeReapplyReview")
        online();call(a,"resumeWaitingReview")
        assertNull(model(a).reapplyReview);assertEquals(0,RefusedWirelessSettings.enableAttempts)
        call(a,"openReapplyReview");call(a,"closeReapplyReview")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertNull(model(a).reapplyReview)
    }
    @Test fun waitingReviewUsesRealWifiCallbackAndWaitsForTheGetter()=offlineReview { a,online ->
        call(a,"openReapplyReview")
        val edge=activityType.getDeclaredMethod("homeWifiChanged",HomeWifiObserver.Change::class.java).apply{isAccessible=true}
        edge.invoke(a,HomeWifiObserver.Change.READY)
        assertTrue(model(a).reapplyReview!!.waitingForWifi)
        online()
        settle{model(a).reapplyReview?.error?.isNotBlank()==true}
        assertEquals(1,RefusedWirelessSettings.enableAttempts)
    }
    @Test fun fullSettingsRoundTripWaitsForResumeWhenNetworkComesBackEarly(){
        val cm=app.getSystemService(ConnectivityManager::class.java)
        val network=checkNotNull(cm.activeNetwork)
        val caps=checkNotNull(cm.getNetworkCapabilities(network))
        shadowOf(cm).setNetworkCapabilities(network,NetworkCapabilities())
        // This case uses real activity callbacks instead of the synthetic foreground in start().
        ForegroundState.paused();ForegroundState.stopped()
        val controller=Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        try{
            val a=controller.get()
            // Finish the SDK 34 test environment's unsupported-device startup before seeding the Home visit.
            settle{model(a).gate==Gate.UNSUPPORTED}
            val pending=entry.copy(state=TargetState.NEEDS_REAPPLY_UPDATE)
            assertTrue(JournalStore(app).commit(pending))
            seed(a,UiModel(gate=Gate.READY,entries=listOf(pending),lastCheckedAt=123L,paired=true,
                autoManagement=true,autoPermission=true,autoReapply=false,scopeResolved=true))
            RefusedWirelessSettings.rejectWrite=true
            call(a,"openReapplyReview");call(a,"openReviewWifi")
            controller.pause().stop()
            assertFalse(ForegroundState.active)
            assertTrue(model(a).reapplyReview!!.waitingForWifi)
            val edge=activityType.getDeclaredMethod("homeWifiChanged",HomeWifiObserver.Change::class.java).apply{isAccessible=true}
            edge.invoke(a,HomeWifiObserver.Change.READY)
            assertEquals(0,RefusedWirelessSettings.enableAttempts)
            controller.restart().start().resume()
            shadowOf(cm).setNetworkCapabilities(network,caps)
            settle{model(a).reapplyReview?.error?.isNotBlank()==true}
            assertEquals(1,RefusedWirelessSettings.enableAttempts)
            assertNull(activityType.getDeclaredField("reviewPlan").apply{isAccessible=true}.get(a))
        }finally{controller.pause().stop().destroy()}
    }
    @Test fun otherConnectionModesNeverPromoteReviewToWifiWait()=offlineReview { a,_ ->
        val prefs=app.getSharedPreferences("ui-state",0)
        for(key in listOf("pcStart","shizukuStart")){
            prefs.edit().putBoolean(key,true).commit()
            assertEquals(false,call(a,"reviewNeedsWifi"))
            prefs.edit().remove(key).commit()
        }
    }
    @Test fun theRefusedHomeAttemptShowsItsReasonWithoutOpeningSettingsOrRetrying(){
        val controller=Robolectric.buildActivity(MainActivity::class.java).create()
        try{
            val a=controller.get()
            val pending=entry.copy(state=TargetState.NEEDS_REAPPLY_UPDATE)
            assertTrue(JournalStore(app).commit(pending))
            seed(a,UiModel(gate=Gate.READY,entries=listOf(pending),lastCheckedAt=123))
            activityType.getDeclaredField("autoReapplyArmed").apply{isAccessible=true}.setBoolean(a,true)
            checkRegistered(a)
            assertEquals(AutoBlocker.MESSAGE,model(a).compatibility)
            assertFalse(model(a).notice.contains("잠시"));assertFalse(model(a).blockerReminder)
            assertNull(shadowOf(a).nextStartedActivity)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(activityType.getDeclaredField("autoReapplyTried").apply{isAccessible=true}.getBoolean(a))
            assertEquals(1,RefusedWirelessSettings.enableAttempts)
            assertEquals(123L,model(a).lastCheckedAt);assertEquals(256,JournalStore(app).entries().single().originalBit)
        }finally{controller.destroy()}
    }
    @Test fun anOldSuspicionNeverOverridesANewFailedWrite(){
        val controller=Robolectric.buildActivity(MainActivity::class.java).create()
        try{
            AutoBlocker.suspected=true;RefusedWirelessSettings.rejectWrite=true
            val a=controller.get();seed(a,UiModel(gate=Gate.READY,automaticReady=true))
            checkRegistered(a)
            assertEquals(AutoBlocker.CONNECTION_HINT,model(a).compatibility);assertFalse(AutoBlocker.suspected)
        }finally{controller.destroy()}
    }
    @Test fun reopeningAfterARefusalChecksAgainEvenWithinTheUsualTenMinuteWindow(){
        val controller=Robolectric.buildActivity(MainActivity::class.java).create()
        try{
            val a=controller.get();assertTrue(JournalStore(app).commit(entry))
            seed(a,UiModel(gate=Gate.READY,entries=listOf(entry),lastCheckedAt=123))
            val clock=activityType.getDeclaredField("clock").apply{isAccessible=true}.get(a) as RecheckClock
            clock.fullChecked(android.os.SystemClock.elapsedRealtime())
            checkRegistered(a);assertEquals(AutoBlocker.MESSAGE,model(a).compatibility)
            // The user went to Samsung settings independently. The earlier refusal is now stale.
            RefusedWirelessSettings.rejectWrite=true
            call(a,"resumeCheck")
            val until=System.nanoTime()+4_000_000_000L
            while(model(a).compatibility==AutoBlocker.MESSAGE&&System.nanoTime()<until){
                shadowOf(Looper.getMainLooper()).idle();Thread.sleep(10)
            }
            assertEquals(2,RefusedWirelessSettings.enableAttempts)
            assertNotEquals(AutoBlocker.MESSAGE,model(a).compatibility)
        }finally{controller.destroy()}
    }
    @Test fun anUnreadableReadbackIsNotEvidenceThatTheSwitchStayedOff(){
        RefusedWirelessSettings.missingRead=true
        assertEquals(WirelessControls.EnableResult.FAILED,WirelessControls(app).requestWirelessDebugging(false))
        assertFalse(AutoBlocker.suspected)
    }
    @Test fun aSwitchThatTurnsOnButOffersNoAdbServiceGetsNeutralConnectionHelp(){
        val controller=Robolectric.buildActivity(MainActivity::class.java).create()
        try{
            RefusedWirelessSettings.acceptEnable=true
            val a=controller.get();assertTrue(JournalStore(app).commit(entry))
            // This SDK 34 test runtime has no Android 17 NSD builder. Model zero advertised services.
            shadowOf(a).removeSystemService(android.content.Context.NSD_SERVICE)
            assertNull(a.getSystemService(android.net.nsd.NsdManager::class.java))
            seed(a,UiModel(gate=Gate.READY,entries=listOf(entry),lastCheckedAt=123))
            checkRegistered(a,25)
            val messages=org.robolectric.shadows.ShadowLog.getLogsForTag("bluedotOFF").map{it.msg}
            assertEquals(messages.joinToString(),AutoBlocker.CONNECTION_HINT,model(a).compatibility)
            assertFalse(AutoBlocker.suspected);assertEquals(123L,model(a).lastCheckedAt)
            assertEquals(1,RefusedWirelessSettings.enableAttempts)
            assertNull(AutoBlocker.connectionGuide(LocalAdbStageException(LocalAdbState.ADB_AUTHENTICATION_FAILED)))
            assertNull(AutoBlocker.connectionGuide(SecurityException()))
        }finally{controller.destroy()}
    }
    @Test fun theSetupHandoffIsConsumedOnceAndAnExternalExtraDoesNotArmIt(){
        val intent=android.content.Intent(app,MainActivity::class.java).putExtra(AutoBlocker.SETUP_VISIT,true)
        val controller=Robolectric.buildActivity(MainActivity::class.java,intent).create()
        try{
            val a=controller.get();val ready=UiModel(gate=Gate.READY,entries=listOf(entry))
            seed(a,ready);call(a,"takeSetupSecurityVisit");call(a,"securityCheckCompleted")
            assertFalse(model(a).blockerReminder)
            val prefs=app.getSharedPreferences("ui-state",0)
            prefs.edit().putBoolean(AutoBlocker.SETUP_VISIT,true).commit()
            call(a,"takeSetupSecurityVisit")
            assertFalse(prefs.contains(AutoBlocker.SETUP_VISIT));assertFalse(model(a).blockerReminder)
            call(a,"securityCheckCompleted");assertTrue(model(a).blockerReminder)
            call(a,"clearNotice");call(a,"takeSetupSecurityVisit");call(a,"securityCheckCompleted")
            assertFalse(model(a).blockerReminder)
        }finally{controller.destroy()}
    }
    @Test fun onlyAnExplicitSettingsVisitAndSuccessfulCheckCanOfferProtectionAgain(){
        val controller=Robolectric.buildActivity(MainActivity::class.java).create()
        try{
            val a=controller.get();val ready=UiModel(gate=Gate.READY,entries=listOf(entry))
            seed(a,ready);call(a,"securityCheckCompleted");assertFalse(model(a).blockerReminder)
            call(a,"openSecuritySettings")
            assertNotNull(shadowOf(a).nextStartedActivity);assertFalse(model(a).blockerReminder)
            val saved=Bundle();controller.saveInstanceState(saved)
            assertEquals("NEEDS_CHECK",saved.getString("securityVisit"))
            assertTrue(saved.getBoolean("securityReturnPending"))
            activityType.getDeclaredField("checkOnResume").apply{isAccessible=true}.setBoolean(a,false)
            val alreadyReturned=Bundle();controller.saveInstanceState(alreadyReturned)
            assertFalse(alreadyReturned.getBoolean("securityReturnPending"))
            seed(a,ready.copy(entries=listOf(entry.copy(state=TargetState.NEEDS_REAPPLY_UPDATE))))
            call(a,"securityCheckCompleted");assertFalse(model(a).blockerReminder)
            seed(a,ready.copy(wirelessWarning="cleanup"));call(a,"finishSecurityVisit");assertFalse(model(a).blockerReminder)
            seed(a,ready);call(a,"finishSecurityVisit");assertTrue(model(a).blockerReminder)
            call(a,"clearNotice");call(a,"finishSecurityVisit");assertFalse(model(a).blockerReminder)
            call(a,"openSecuritySettings");BackgroundWatch.set(app,true)
            call(a,"securityCheckCompleted");assertFalse(model(a).blockerReminder)
        }finally{BackgroundWatch.set(app,false);controller.destroy()}
    }
}
