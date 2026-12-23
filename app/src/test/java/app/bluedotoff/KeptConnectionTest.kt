package app.bluedotoff

import android.app.Application
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.bluedotoff.adb.*
import app.bluedotoff.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Kept-connection lifecycle on a fake transport (from the GPT release review 2026-10-11): no native ADB, device or metadata writes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class KeptConnectionTest {
    private class Wire:AdbWire {
        val incoming=java.util.ArrayDeque<Byte>()
        val sent=mutableListOf<AdbPacket>()
        @Volatile var closes=0
        fun packet(p:AdbPacket){p.encode().forEach{incoming.add(it)}}
        var onGrant:()->Unit={}
        var grantRequests=0
        override fun write(bytes:ByteArray){
            val packet=AdbPacket.decode(bytes.copyOfRange(0,24),bytes.copyOfRange(24,bytes.size))
            sent+=packet
            if(packet.command==AdbPacket.WRTE && "GRANT_SELF_WIRELESS_PERMISSION" in packet.payload.decodeToString()){
                grantRequests++
                onGrant()
            }
        }
        override fun read(length:Int):ByteArray{if(incoming.size<length)throw IOException("fixture EOF");return ByteArray(length){incoming.removeFirst()}}
        override fun startTls(){}
        override fun close(){closes++}
        fun helper(local:Int,grantReply:Boolean?=null){
            val remote=local+100
            packet(AdbPacket(AdbPacket.OKAY,remote,local))
            packet(AdbPacket(AdbPacket.OKAY,remote,local))
            val profile=JSONObject().put("pid",local+1000).put("uid",2000).put("selinux","u:r:shell:s0")
                .put("profileId","fixture").put("oneUi","9.0").put("fingerprint",Build.FINGERPRINT)
                .put("abiVerified",true).put("historyAbiVerified",true).put("indicatorAbiVerified",true)
            val reply=HelperFrames.request(JSONObject().put("ok",true).put("result",profile).toString().toByteArray())
            val shell=ByteBuffer.allocate(5+reply.size).order(ByteOrder.LITTLE_ENDIAN).put(1).putInt(reply.size).put(reply).array()
            packet(AdbPacket(AdbPacket.WRTE,remote,local,shell))
            if(grantReply!=null){
                packet(AdbPacket(AdbPacket.OKAY,remote,local))
                val result=JSONObject().put("granted",grantReply)
                val grant=HelperFrames.request(JSONObject().put("ok",true).put("result",result).toString().toByteArray())
                packet(AdbPacket(AdbPacket.WRTE,remote,local,ByteBuffer.allocate(5+grant.size)
                    .order(ByteOrder.LITTLE_ENDIAN).put(1).putInt(grant.size).put(grant).array()))
            }
            packet(AdbPacket(AdbPacket.OKAY,remote,local))
            packet(AdbPacket(AdbPacket.WRTE,remote,local,byteArrayOf(3,1,0,0,0,0)))
            packet(AdbPacket(AdbPacket.CLSE,remote,local))
        }
        fun connect():LocalAdbConnection {
            packet(AdbPacket(AdbPacket.STLS,0x01000000));packet(AdbPacket(AdbPacket.CNXN,0x01000001,4096))
            return LocalAdbConnection(this).apply{authenticate()}
        }
    }
    private val context get()=ApplicationProvider.getApplicationContext<Application>().also{
        it.applicationInfo.sourceDir="/data/app/~~fixture/app-test/base.apk"
    }
    private fun keep(w:Wire):LocalAdbConnection {
        val c=w.connect();w.helper(1)
        val r=LocalAdbSession.CloseReceipt()
        LocalAdbSession.exclusive{LocalAdbSession.useAuthenticated(context,c,r,"review",keep=true,port=45678){
            it.run(LocalAdbSession.CloseReceipt()){b->b.verify()}
        }}
        assertTrue(r.kept);assertFalse(r.socketClosed);assertTrue(LocalAdbSession.holdsConnection)
        return c
    }
    private fun cleanup(){
        LocalAdbSession.closeHeld()
        context.getSharedPreferences("wireless-management",0).edit().clear().commit()
        while(ForegroundState.active)ForegroundState.stopped()
    }
    private fun seedPairingPresence(){
        Settings.Global.putInt(context.contentResolver,Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,1)
        Settings.Global.putInt(context.contentResolver,"adb_wifi_enabled",1)
        context.getSharedPreferences("local-adb",0).edit().putString("pairedGuid","fixture-not-a-key").commit()
        File(context.noBackupFilesDir,"local-adb-identity.enc").writeBytes(byteArrayOf())
    }
    // Exercise the real setup, wireless lease and permission gate. Only the wire and OS grant are simulated.
    private fun management(reply:Boolean?,test:(AndroidSetupRuntime,WirelessControls,Wire)->Unit){
        cleanup()
        val app=context
        val wire=Wire()
        try{
            seedPairingPresence()
            shadowOf(app).denyPermissions(WirelessControls.PERMISSION)
            val cm=app.getSystemService(ConnectivityManager::class.java)
            val network=checkNotNull(cm.activeNetwork)
            val caps=NetworkCapabilities()
            NetworkCapabilities::class.java.getMethod("addTransportType",Int::class.javaPrimitiveType).invoke(caps,NetworkCapabilities.TRANSPORT_WIFI)
            NetworkCapabilities::class.java.getMethod("addCapability",Int::class.javaPrimitiveType).invoke(caps,NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
            shadowOf(cm).setNetworkCapabilities(network,caps)
            shadowOf(cm).setLinkProperties(network,LinkProperties().apply{interfaceName="wlan0"})
            ForegroundState.started()
            keep(wire)
            wire.helper(2,reply)
            val runtime=AndroidSetupRuntime(app)
            runtime.initializeOnboarding()
            val controls=WirelessControls(app)
            assertTrue(runtime.developer && runtime.wifiConnected && runtime.paired && runtime.wireless && !runtime.busy)
            assertFalse(controls.granted || controls.consent || runtime.managementChoiceResolved)
            test(runtime,controls,wire)
        }finally{cleanup()}
    }
    @Test fun freshAutomaticSetupReachesGrantOnceAndOnlyFinishesAfterVerification()=management(true){runtime,controls,wire->
        val ui=context.getSharedPreferences("ui-state",0)
        wire.onGrant={
            assertTrue("explicit consent required before grant",controls.consent)
            assertFalse(runtime.managementChoiceResolved)
            assertFalse(ui.getBoolean("managementChoiceResolved",false))
            shadowOf(context).grantPermissions(WirelessControls.PERMISSION)
        }
        runtime.enableManagement(45678)
        assertEquals(1,wire.grantRequests)
        assertTrue(controls.consent && controls.granted && ui.getBoolean("managementChoiceResolved",false))
        assertTrue(ui.getBoolean("autoReapply",false))
        assertFalse(LocalAdbSession.holdsConnection)
    }
    @Test fun rejectedGrantRestoresFreshChoice()=management(false){runtime,controls,wire->
        assertTrue(runCatching{runtime.enableManagement(45678)}.isFailure)
        assertEquals(1,wire.grantRequests)
        assertFalse(controls.consent || controls.granted || runtime.managementChoiceResolved)
        assertFalse(context.getSharedPreferences("ui-state",0).contains("autoReapply"))
    }
    @Test fun positiveReplyWithoutSystemPermissionDoesNotResolveSetup()=management(true){runtime,controls,wire->
        assertTrue(runCatching{runtime.enableManagement(45678)}.isFailure)
        assertEquals(1,wire.grantRequests)
        assertFalse(controls.consent || controls.granted || runtime.managementChoiceResolved)
    }
    @Test fun interruptedFreshConsentStillAllowsRetryAfterRestart()=management(true){_,controls,wire->
        controls.setConsent(true)
        val restarted=AndroidSetupRuntime(context)
        restarted.initializeOnboarding()
        assertFalse(restarted.managementChoiceResolved)
        wire.onGrant={shadowOf(context).grantPermissions(WirelessControls.PERMISSION)}
        restarted.enableManagement(45678)
        assertEquals(1,wire.grantRequests)
        assertTrue(controls.granted && controls.consent && restarted.managementChoiceResolved)
    }
    @Test fun interruptedSetupThenFailedRetryCanStillSwitchToManual()=management(false){_,controls,wire->
        controls.setConsent(true)
        val restarted=AndroidSetupRuntime(context)
        restarted.initializeOnboarding()
        assertFalse(restarted.managementChoiceResolved)
        assertTrue(runCatching{restarted.enableManagement(45678)}.isFailure)
        assertEquals(1,wire.grantRequests)
        assertFalse(restarted.managementChoiceResolved)
        restarted.skipManagement()
        assertFalse(controls.consent || controls.granted)
        assertTrue(restarted.managementChoiceResolved)
        assertFalse(context.getSharedPreferences("ui-state",0).getBoolean("autoReapply",true))
    }
    @Test fun interruptedSetupThenManualChoiceClearsIncompleteConsent()=management(null){_,controls,wire->
        controls.setConsent(true)
        val restarted=AndroidSetupRuntime(context)
        restarted.initializeOnboarding()
        assertFalse(restarted.managementChoiceResolved)
        restarted.skipManagement()
        assertFalse(controls.consent || controls.granted)
        assertTrue(restarted.managementChoiceResolved)
        assertEquals(0,wire.grantRequests)
    }
    @Test fun completedSetupDoesNotLoseExistingConsentWhenPermissionIsMissing()=management(null){_,controls,wire->
        val ui=context.getSharedPreferences("ui-state",0)
        ui.edit().putBoolean("managementChoiceResolved",true).putBoolean("autoReapply",true).commit()
        controls.setConsent(true)
        val existing=AndroidSetupRuntime(context)
        existing.initializeOnboarding()
        assertTrue(existing.managementChoiceResolved)
        existing.skipManagement()
        assertTrue(controls.consent && ui.getBoolean("autoReapply",false))
        assertEquals(0,wire.grantRequests)
    }
    @Test fun existingConsentSurvivesFailedPermissionRenewal()=management(false){runtime,controls,wire->
        controls.setConsent(true)
        assertTrue(runCatching{runtime.enableManagement(45678)}.isFailure)
        assertEquals(1,wire.grantRequests)
        assertTrue(controls.consent)
        assertFalse(controls.granted)
    }
    @Test fun existingPermissionSkipsGrantAndPreservesReapplyOptOut()=management(null){runtime,controls,wire->
        val ui=context.getSharedPreferences("ui-state",0)
        ui.edit().putBoolean("autoReapply",false).commit()
        shadowOf(context).grantPermissions(WirelessControls.PERMISSION)
        runtime.enableManagement(45678)
        assertEquals(0,wire.grantRequests)
        assertTrue(controls.consent && controls.granted && ui.getBoolean("managementChoiceResolved",false))
        assertFalse(ui.getBoolean("autoReapply",true))
    }
    @Test fun manualSetupDoesNotRequestAutomaticPermission()=management(null){runtime,controls,wire->
        runtime.skipManagement()
        assertEquals(0,wire.grantRequests)
        assertTrue(runtime.managementChoiceResolved)
        assertFalse(controls.consent || controls.granted)
        assertFalse(context.getSharedPreferences("ui-state",0).getBoolean("autoReapply",true))
    }
    @Test fun backgroundSetupCannotRequestAutomaticPermission()=management(null){runtime,controls,wire->
        ForegroundState.stopped()
        assertTrue(runCatching{runtime.enableManagement(45678)}.isFailure)
        assertEquals(0,wire.grantRequests)
        assertFalse(controls.consent || controls.granted || runtime.managementChoiceResolved)
    }
    @Test fun lostSetupDuringGrantDoesNotCommitAutomaticManagement()=management(true){runtime,controls,wire->
        var current=true
        wire.onGrant={shadowOf(context).grantPermissions(WirelessControls.PERMISSION);current=false}
        assertTrue(runCatching{runtime.enableManagement(45678){current}}.isFailure)
        assertEquals(1,wire.grantRequests)
        assertFalse(controls.consent)
        assertFalse(runtime.managementChoiceResolved)
        assertFalse(BackgroundWatch.enabled(context))
    }
    @Test fun supersededCleanupDoesNotRetireNewDirectLease()=management(true){runtime,controls,wire->
        wire.onGrant={
            shadowOf(context).grantPermissions(WirelessControls.PERMISSION)
            ShizukuStart.choose(context,true)
            WirelessWork.changeRoute(context,confirmedDirect=true){
                context.getSharedPreferences("ui-state",0).edit().putBoolean("pcStart",false).putBoolean("shizukuStart",false).commit()
            }
        }
        runtime.enableManagement(45678)
        assertTrue(controls.wireless)
        assertTrue(WirelessWork.held(context))
        assertFalse(WirelessWork.needsReview(context))
    }
    @Test fun directProofPreservesExistingShizukuTransportUntilSwitchCommits()=management(null){_,controls,_->
        shadowOf(context).grantPermissions(WirelessControls.PERMISSION)
        controls.setConsent(true)
        ShizukuStart.choose(context,true)
        try{
            val proof=AndroidSetupRuntime(context,wirelessSetup=true)
            proof.verifyConnection(45678,{},{true})
            assertTrue(ShizukuStart.chosen(context))
            assertTrue(controls.wireless)
            assertFalse(WirelessWork.needsReview(context))
            assertFalse(LocalAdbSession.holdsConnection)
        }finally{ShizukuStart.choose(context,false)}
    }
    @Test fun abandonedStandaloneProofOnlyFlagsWirelessEnabledByThisSetup()=management(null){_,controls,_->
        shadowOf(context).grantPermissions(WirelessControls.PERMISSION)
        controls.setConsent(true)
        ShizukuStart.choose(context,true)
        try{
            val proof=AndroidSetupRuntime(context,wirelessSetup=true)
            proof.foregroundUse()
            assertFalse(WirelessWork.needsReview(context))
            Settings.Global.putInt(context.contentResolver,"adb_wifi_enabled",0)
            proof.foregroundUse()
            assertTrue(controls.wireless)
            assertTrue(WirelessWork.needsReview(context))
            assertFalse(WirelessWork.held(context))
        }finally{ShizukuStart.choose(context,false)}
    }
    /** A socket close precedes the held-marker commit. Wait for the whole release before Robolectric
     * tears down the app and its preference queue, even when the next test runs in the same JVM. */
    private fun releaseAndWait() {
        val app=context
        val done=java.util.concurrent.FutureTask { WirelessWork.releaseIfHidden(app) }
        Thread(done,"kept-connection-test-release").apply { isDaemon=true;start() }
        done.get(10,java.util.concurrent.TimeUnit.SECONDS)
        assertFalse(WirelessWork.held(app))
    }
    @Test fun manualManagementStillClosesTheIdleConnectionWhenLeaving(){
        cleanup();val w=Wire()
        try{
            // MainActivity always passes hold=true, including when automatic management is off.
            context.getSharedPreferences("wireless-management",0).edit().putBoolean("enabled",false).putBoolean("heldOn",false).commit()
            seedPairingPresence();keep(w);w.helper(2)
            ForegroundState.started()
            WirelessWork.run(context,true,45678,hold=true){it.verify()}
            assertFalse(WirelessWork.held(context))
            ForegroundState.stopped()
            releaseAndWait()
            assertEquals("An idle authenticated socket must close on exit even without automatic management consent",1,w.closes)
            assertFalse(LocalAdbSession.holdsConnection)
        }finally{cleanup()}
    }
    @Test fun automaticHeldMarkerAllowsClosingTheIdleConnection(){
        cleanup();val w=Wire()
        try{
            keep(w)
            context.getSharedPreferences("wireless-management",0).edit().putBoolean("heldOn",true).commit()
            releaseAndWait()
            assertEquals(1,w.closes);assertFalse(LocalAdbSession.holdsConnection)
        }finally{cleanup()}
    }
    @Test fun matchingIdleBatchUsesOneTransportAndNeverReplaysAfterEntry(){
        cleanup();val w=Wire()
        try{
            seedPairingPresence()
            shadowOf(context).grantPermissions(WirelessControls.PERMISSION)
            context.getSharedPreferences("wireless-management",0).edit().putBoolean("enabled",true).commit()
            ForegroundState.started();ForegroundState.resumed()
            keep(w);w.helper(2);w.helper(3)
            val epoch=LocalAdbSession.generation
            assertTrue(LocalAdbSession.heldAt(45678,epoch))
            assertFalse(LocalAdbSession.heldAt(45679,epoch))
            var visits=0
            WirelessWork.runBatch(context,true,hold=true,idlePort={45678}) { session ->
                session.run{visits++;it.verify()}
            }
            assertFalse(LocalAdbSession.heldAt(45678,epoch))
            assertTrue(LocalAdbSession.holdsConnection)
            val result=runCatching {
                WirelessWork.runBatch(context,true,hold=true,idlePort={45678}){session->
                    session.run<Unit>{visits++;it.verify();throw IllegalStateException("after entry")}
                }
            }
            assertTrue(result.isFailure);assertEquals(2,visits)
            assertEquals(1,w.sent.count{it.command==AdbPacket.CNXN})
            assertEquals(3,w.sent.count{it.command==AdbPacket.OPEN})
            assertFalse(LocalAdbSession.holdsConnection)
        }finally{ForegroundState.paused();cleanup()}
    }
    @Test fun idleHintCannotBecomeANewConnectionOrRunAJobWhenGone(){
        cleanup()
        try{
            seedPairingPresence()
            var entered=false
            fun stale()=runCatching{
                LocalAdbSession.withConnection(context,45678,LocalAdbSession.CloseReceipt(),idleOnly=true){entered=true}
            }.exceptionOrNull()
            assertTrue(stale() is LocalAdbSession.IdleExpired)
            val wire=Wire()
            keep(wire)
            val dead=runCatching {
                LocalAdbSession.withConnection(context,45678,LocalAdbSession.CloseReceipt(),idleOnly=true){
                    it.run(LocalAdbSession.CloseReceipt()){entered=true}
                }
            }.exceptionOrNull()
            assertTrue(dead.toString(),dead is LocalAdbSession.IdleExpired)
            assertFalse(entered);assertEquals(1,wire.closes);assertFalse(LocalAdbSession.holdsConnection)
        }finally{cleanup()}
    }
    @Test fun successiveForegroundTasksReuseTheSameAuthenticatedSocketAndInvalidateOldBackend(){
        cleanup();val w=Wire()
        try{
            seedPairingPresence()
            keep(w);w.helper(2);w.helper(3)
            var previous:LocalAdbBackend?=null
            val second=LocalAdbSession.CloseReceipt()
            LocalAdbSession.withConnection(context,45678,second,keep=true){it.run(LocalAdbSession.CloseReceipt()){b->previous=b;b.verify()}}
            assertTrue(second.kept);assertEquals(0,w.closes)
            assertTrue(runCatching{previous!!.verify()}.isFailure)
            val third=LocalAdbSession.CloseReceipt()
            LocalAdbSession.withConnection(context,45678,third){it.run(LocalAdbSession.CloseReceipt()){b->b.verify()}}
            assertTrue(third.socketClosed);assertEquals(1,w.closes);assertFalse(LocalAdbSession.holdsConnection)
            assertEquals(3,w.sent.count{it.command==AdbPacket.OPEN})
            assertEquals(1,w.sent.count{it.command==AdbPacket.CNXN})
        }finally{cleanup()}
    }
}
