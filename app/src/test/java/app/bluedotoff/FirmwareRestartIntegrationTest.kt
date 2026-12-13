package app.bluedotoff

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Parcel
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.bluedotoff.adb.WatchClient
import app.bluedotoff.adb.WatchProtocol
import app.bluedotoff.adb.WirelessControls
import app.bluedotoff.core.*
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
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Android-restart/firmware-profile simulation through the real receiver, durable journal, recovery job and local backend. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class FirmwareRestartIntegrationTest {
    private val c get()=ApplicationProvider.getApplicationContext<Application>().also{it.applicationInfo.sourceDir="/data/app/fixture/base.apk"}
    private val pkg="test.firmware.restart"
    private val signer=Signature(byteArrayOf(7,3,1,9))
    private val signerHash get()=BinderBackend.digest(signer.toByteArray())
    private val firstInstall=1_700_000_000_000L
    private val uid=10_552
    private val oldSdk=Build.VERSION.SDK_INT
    private val oldManufacturer=Build.MANUFACTURER
    private val store get()=JournalStore(c)
    private val journalFile get()=File(c.noBackupFilesDir,"original-bit-journal.json")
    private val identity get()=Identity(pkg,0,uid,listOf(signerHash),firstInstall,7,firstInstall+10)

    /** Authenticated watch protocol peer whose PackageManager/permission-manager replies are observable. */
    private inner class Peer(var fine:Int=0x300,private val profileName:String="ota-profile",var firmwareSupported:Boolean=true,
                             private val installed:Identity=identity):Binder(){
        var reads=0;var writes=0;var starts=0;var requests=mutableListOf<String>()
        init{attachInterface(null,WatchProtocol.DESCRIPTOR)}
        private fun parcel(block:Parcel.()->Unit):String{val p=Parcel.obtain();return try{p.writeNoException();p.block();android.util.Base64.encodeToString(p.marshall(),android.util.Base64.NO_WRAP)}finally{p.recycle()}}
        private fun packageInfo():PackageInfo {
            val signing=SigningInfo().also{shadowOf(it).setSignatures(arrayOf(signer))}
            return PackageInfo().apply {
                packageName=pkg;versionCode=installed.versionCode.toInt();firstInstallTime=installed.firstInstallTime;lastUpdateTime=installed.lastUpdateTime
                applicationInfo=ApplicationInfo().apply{packageName=this@FirmwareRestartIntegrationTest.pkg;uid=installed.uid;flags=ApplicationInfo.FLAG_INSTALLED}
                requestedPermissions=arrayOf(BinderBackend.FINE,BinderBackend.COARSE)
                requestedPermissionsFlags=intArrayOf(PackageInfo.REQUESTED_PERMISSION_GRANTED,PackageInfo.REQUESTED_PERMISSION_GRANTED)
                signingInfo=signing;signatures=arrayOf(signer)
            }
        }
        private fun exchange(q:JSONObject):JSONObject {
            val op=q.getString("op");requests+=op
            return when(op){
                "PROFILE"->JSONObject().put("pid",123).put("uid",2000).put("selinux","u:r:shell:s0")
                    .put("abiVerified",true).put("historyAbiVerified",true).put("indicatorAbiVerified",true)
                    .put("fingerprint",Build.FINGERPRINT).put("oneUi",if(firmwareSupported)"90000" else "00000")
                    .put("profileId",profileName).put("watchProtocol",1).put("watchId","fixture-$profileName")
                    .put("ownerLock","abstract-v1")
                    .put("appUpdatedAt",c.packageManager.getPackageInfo(c.packageName,0).lastUpdateTime)
                "GET_PACKAGE_INFO"->{reads++;JSONObject().put("method","getPackageInfo").put("descriptor","android.content.pm.IPackageManager")
                    .put("parcel",parcel{writeTypedObject(packageInfo(),0)})}
                "GET_UID_PEERS"->JSONObject().put("method","getPackagesForUid").put("descriptor","android.content.pm.IPackageManager").put("parcel",parcel{writeStringArray(arrayOf(pkg))})
                "GET_PERMISSION_FLAGS"->JSONObject().put("method","getPermissionFlags").put("descriptor","android.permission.IPermissionManager").put("parcel",parcel{writeInt(if(q.getString("permission")=="FINE")fine else 0x300)})
                "GET_RAW_APP_OPS"->JSONObject().put("method","checkOperationRaw").put("descriptor","com.android.internal.app.IAppOpsService").put("parcel",parcel{writeInt(4)})
                "UPDATE_FINE_SENSITIVITY_BIT"->{writes++;val previous=fine;fine=(fine and SENSITIVITY_BIT.inv()) or q.getInt("value")
                    JSONObject().put("method","updatePermissionFlags").put("descriptor","android.permission.IPermissionManager").put("mask",SENSITIVITY_BIT)
                        .put("value",q.getInt("value")).put("user",0).put("package",pkg).put("beforeFineFlags",previous)}
                "CONFIGURE"->JSONObject().put("configured",true)
                "STOP"->JSONObject().put("stopped",true)
                else->error("Unexpected fixture request $op")
            }
        }
        override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean {
            data.enforceInterface(WatchProtocol.DESCRIPTOR)
            val request=JSONObject(data.readString()!!)
            val result=when(code){WatchProtocol.REQUEST->exchange(request);WatchProtocol.CONFIGURE->JSONObject().put("configured",true);else->JSONObject().put("stopped",true)}
            reply!!.writeNoException();reply.writeString(result.toString());return true
        }
    }

    private fun baseEntry(state:TargetState=TargetState.APPLIED,original:Int=0x100,boot:String="count:1")=Entry(
        identity,"OTA fixture",original,true,state,1,"old-fingerprint|old-build|90000|34|fixture|old-profile",boot,true,
        invariantDigest="prior-profile-record",settlingVerified=true)
    private fun installTarget(id:Identity=identity){
        val signing=SigningInfo().also{shadowOf(it).setSignatures(arrayOf(signer))}
        shadowOf(c.packageManager).installPackage(PackageInfo().apply{
            packageName=pkg;versionCode=id.versionCode.toInt();firstInstallTime=id.firstInstallTime;lastUpdateTime=id.lastUpdateTime
            applicationInfo=ApplicationInfo().apply{packageName=pkg;uid=id.uid;flags=ApplicationInfo.FLAG_INSTALLED}
            signingInfo=signing;signatures=arrayOf(signer)
        })
    }
    private fun receiverBoot(){
        val receiver=LifecycleReceiver();val filter=IntentFilter(Intent.ACTION_BOOT_COMPLETED)
        c.registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED)
        try{
            c.sendBroadcast(Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(c.packageName));shadowOf(c.mainLooper).idle()
            val executor=LifecycleReceiver::class.java.getDeclaredField("executor").apply{isAccessible=true}.get(null) as ExecutorService
            executor.submit{}.get(5,TimeUnit.SECONDS);shadowOf(c.mainLooper).idle()
        }finally{c.unregisterReceiver(receiver)}
    }
    private fun service()=Robolectric.buildService(RestartRecoveryJob::class.java).create().get()
    private fun recover()=RestartRecoveryJob::class.java.declaredMethods.single{it.name=="recover"}.apply{isAccessible=true}.invoke(service(),c,null,{true}) as Boolean
    private fun connect(peer:Peer){
        Settings.Global.putInt(c.contentResolver,Settings.Global.ADB_ENABLED,1)
        BackgroundWatch.set(c,true)
        shadowOf(c).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // Model a returning, previously authenticated watch owner: no initial target scan races the restart job.
        c.getSharedPreferences("ui-state",0).edit().putString("watchId","fixture-${peer.hashCode()}").commit()
        val p=JSONObject().put("pid",peer.hashCode()).put("uid",2000).put("selinux","u:r:shell:s0")
            .put("abiVerified",true).put("historyAbiVerified",true).put("indicatorAbiVerified",true)
            .put("fingerprint",Build.FINGERPRINT).put("oneUi",if(peer.firmwareSupported)"90000" else "00000")
            .put("profileId",if(peer.firmwareSupported)"ota-profile" else "unsupported-profile").put("watchProtocol",1)
            .put("ownerLock","abstract-v1")
            .put("watchId","fixture-${peer.hashCode()}").put("appUpdatedAt",c.packageManager.getPackageInfo(c.packageName,0).lastUpdateTime)
        assertTrue(WatchClient.attach(c,peer,p,c.applicationInfo.sourceDir,BuildConfig.VERSION_CODE.toLong()))
    }
    @Before fun prepare(){
        org.robolectric.util.ReflectionHelpers.setStaticField(Build.VERSION::class.java,"SDK_INT",37)
        org.robolectric.shadows.ShadowBuild.setManufacturer("samsung")
        JournalTestFiles.clear(c)
        Settings.Global.putInt(c.contentResolver,Settings.Global.BOOT_COUNT,2)
        Settings.Global.putInt(c.contentResolver,Settings.Global.ADB_ENABLED,1)
        BackgroundWatch.set(c,true);c.getSharedPreferences("ui-state",0).edit().putBoolean("autoReapply",true).commit()
        WirelessControls(c).setConsent(true);shadowOf(c).grantPermissions(WirelessControls.PERMISSION)
        c.getSharedPreferences("application-scope",0).edit().putInt("level",ApplicationScope.ALL.level).commit()
        installTarget();assertTrue(store.commit(baseEntry()))
    }
    @After fun cleanup(){
        WatchClient.stopNow(c);BackgroundWatch.set(c,false);ForegroundState.stopped()
        org.robolectric.util.ReflectionHelpers.setStaticField(Build.VERSION::class.java,"SDK_INT",oldSdk)
        org.robolectric.shadows.ShadowBuild.setManufacturer(oldManufacturer)
        JournalTestFiles.clear(c)
    }

    @Test fun bootOnNewFirmwareProfileRehidesReturnedBitAndKeepsRecordedOriginal(){
        val peer=Peer(fine=0x300)
        connect(peer);receiverBoot()
        val afterBoot=store.entries().single()
        assertEquals(TargetState.NEEDS_REAPPLY_BOOT,afterBoot.state)
        assertEquals(0x100,afterBoot.originalBit)
        // Boot reconciliation marks work but leaves its evidence session unchanged until verification.
        assertEquals("count:1",afterBoot.bootSession)
        assertFalse(recover())
        assertTrue("the real backend must read current target metadata",peer.reads>0)
        assertEquals("one checked backend mutation is required for a returned ON bit",1,peer.writes)
        assertEquals("The returned ON bit must be cleared by the checked write",0,peer.fine and SENSITIVITY_BIT)
        assertEquals(0x200,peer.fine)
        val final=store.entries().single()
        assertEquals(0x100,final.originalBit)
        assertTrue(final.enabled)
        assertEquals(TargetState.APPLIED,final.state)
        assertTrue(final.settlingVerified)
        assertEquals("count:2",final.bootSession)
        assertEquals("ota-profile",final.firmware.substringAfterLast('|'))
    }

    @Test fun bootOnNewFirmwareWhenBitAlreadyOffDoesNotWriteOrLoseOriginal(){
        val peer=Peer(fine=0x200)
        connect(peer);receiverBoot()
        assertFalse(recover())
        assertTrue(peer.reads>0)
        assertEquals(0,peer.writes)
        assertEquals(0x100,store.entries().single().originalBit)
        assertEquals(TargetState.APPLIED,store.entries().single().state)
        assertEquals(0,peer.fine and SENSITIVITY_BIT)
        assertEquals(0x200,peer.fine)
    }

    @Test fun bootReapplyPreservesOriginallyOffBitWhenOsTurnsItOn(){
        assertTrue(store.commit(baseEntry(original=0)))
        val peer=Peer(fine=0x300)
        connect(peer);receiverBoot()
        assertFalse(recover())
        assertTrue(peer.reads>0)
        assertEquals(1,peer.writes)
        assertEquals(0,peer.fine and SENSITIVITY_BIT)
        assertEquals(0x200,peer.fine)
        assertEquals(0,store.entries().single().originalBit)
        assertEquals(TargetState.APPLIED,store.entries().single().state)
    }

    @Test fun shortForegroundVisitDefersButDoesNotConsumeTheBootCheck(){
        val peer=Peer(fine=0x300)
        connect(peer);receiverBoot()
        val active=checkNotNull(BootFollowUp.active(c))
        ForegroundState.started()
        try{
            assertTrue(recover())
            assertEquals(0,peer.writes)
            assertEquals(active,BootFollowUp.active(c))
        }finally{ForegroundState.stopped()}
        assertFalse(recover())
        assertEquals(1,peer.writes)
    }

    @Test fun unsupportedFirmwareProfileReadsButNeverCallsSetter(){
        val peer=Peer(fine=0x300,profileName="unsupported-profile",firmwareSupported=false)
        connect(peer);receiverBoot()
        assertFalse(recover())
        assertEquals(0,peer.writes)
        assertEquals(0x300,peer.fine)
        assertEquals(0x100,store.entries().single().originalBit)
        assertTrue(store.entries().single().state in setOf(TargetState.NEEDS_REAPPLY_BOOT,TargetState.FAILED_SAFE))
    }

    @Test fun replacementInstallCannotInheritOldRecordOrWrite(){
        val replacement=identity.copy(uid=uid+1,firstInstallTime=firstInstall+100,lastUpdateTime=firstInstall+110)
        installTarget(replacement)
        val peer=Peer(fine=0x300,installed=replacement)
        connect(peer);receiverBoot()
        assertFalse(recover())
        assertTrue(peer.reads>0)
        assertEquals(0,peer.writes)
        assertEquals(0x300,peer.fine)
        assertEquals(TargetState.INACTIVE_INSTALL,store.entries().single().state)
        assertFalse(store.entries().single().enabled)
        assertEquals(0x100,store.entries().single().originalBit)
    }

    @Test fun pendingRestoreIntentIsNotOverriddenByBootReapply(){
        assertTrue(store.commit(baseEntry(TargetState.NEEDS_REAPPLY_BOOT).copy(restoreRequested=true)))
        val peer=Peer(fine=0x300)
        connect(peer);receiverBoot()
        assertFalse(recover())
        assertEquals(0,peer.writes)
        assertEquals(0x300,peer.fine)
        assertTrue(store.entries().single().restoreRequested)
        assertEquals(0x100,store.entries().single().originalBit)
    }

    @Test fun rollbackLockIsNotRewrittenOnBoot(){
        assertTrue(store.commit(baseEntry(TargetState.FAILED_ROLLBACK)))
        val peer=Peer(fine=0x300)
        connect(peer);receiverBoot()
        assertFalse(recover())
        assertEquals(0,peer.writes)
        assertEquals(0x300,peer.fine)
        assertEquals(TargetState.FAILED_ROLLBACK,store.entries().single().state)
        assertEquals(0x100,store.entries().single().originalBit)
    }

    @Test fun excludedEntryStaysExcludedAcrossBootAndIsNotWritten(){
        val before=store.entries().single().copy(state=TargetState.FAILED_ROLLBACK,restoreRequested=true)
        assertTrue("the exclusion control must be an eligible readable failure",store.commit(before))
        assertTrue(store.changeManagement(listOf(before),true))
        val peer=Peer(fine=0x300)
        connect(peer);receiverBoot()
        assertFalse(recover())
        assertEquals(0,peer.writes)
        assertEquals(0x300,peer.fine)
        assertTrue(store.entries().single().managementExcluded)
        assertEquals(TargetState.FAILED_ROLLBACK,store.entries().single().state)
        assertTrue(store.entries().single().restoreRequested)
        assertEquals(0x100,store.entries().single().originalBit)
    }
}
