package app.bluedotoff

import android.Manifest
import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Binder
import android.os.Build
import android.os.Parcel
import android.provider.Settings
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import app.bluedotoff.adb.WatchClient
import app.bluedotoff.adb.WatchDelivery
import app.bluedotoff.adb.WatchProtocol
import app.bluedotoff.core.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Authenticated event through the real watch worker and LocalAdbBackend's PackageInfo Parcel reader. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class CurrentReadWatchTest {
    private val app get()=ApplicationProvider.getApplicationContext<Application>().also{it.applicationInfo.sourceDir="/data/app/fixture/base.apk"}
    @get:Rule val testName=TestName()
    private val packageName get()="test.currentread."+testName.methodName
    private val uid=10551
    private val signature=Signature(byteArrayOf(9,8,7,6,5))
    private val signer get()=BinderBackend.digest(signature.toByteArray())
    private var oldSdk=Build.VERSION.SDK_INT
    private var oldManufacturer=Build.MANUFACTURER

    private fun parcel(block:Parcel.()->Unit):String {
        val p=Parcel.obtain()
        return try { p.writeNoException();p.block();Base64.encodeToString(p.marshall(),Base64.NO_WRAP) }
        finally { p.recycle() }
    }
    private fun exceptionParcel(error:Exception):String {
        val p=Parcel.obtain()
        return try { p.writeException(error);Base64.encodeToString(p.marshall(),Base64.NO_WRAP) }
        finally { p.recycle() }
    }

    private inner class Helper(private val targets:List<String>):Binder() {
        val packageReads=mutableMapOf<String,Int>()
        var incompleteInfoReplies=0
        var normalInfoReplies=0
        var incompleteReplies=0
        var ordinaryFailureAt:Int?=null
        var reportedFine=0x200
        var writeRequests=0
        init { attachInterface(null,WatchProtocol.DESCRIPTOR) }
        private fun targetUid(target:String)=uid+targets.indexOf(target)
        private fun packageInfo(target:String,incomplete:Boolean):PackageInfo {
            val signed=SigningInfo().also{shadowOf(it).setSignatures(arrayOf(signature))}
            return PackageInfo().apply {
                packageName=target;versionCode=7;firstInstallTime=1_700_000_000_000L;lastUpdateTime=1_700_000_100_000L
                applicationInfo=if(incomplete)null else ApplicationInfo().apply {
                    this.packageName=target;uid=targetUid(target);flags=ApplicationInfo.FLAG_INSTALLED
                    sourceDir="/data/app/$target/base.apk"
                }
                requestedPermissions=arrayOf(BinderBackend.FINE,BinderBackend.COARSE)
                requestedPermissionsFlags=intArrayOf(PackageInfo.REQUESTED_PERMISSION_GRANTED,PackageInfo.REQUESTED_PERMISSION_GRANTED)
                signingInfo=signed;signatures=arrayOf(signature)
            }
        }
        private fun response(q:JSONObject):JSONObject {
            val op=q.getString("op")
            val method:String
            val descriptor:String
            val bytes:String
            when(op) {
                "GET_PACKAGE_INFO" -> {
                    val target=q.getString("package")
                    val count=(packageReads[target]?:0)+1;packageReads[target]=count
                    method="getPackageInfo";descriptor="android.content.pm.IPackageManager"
                    bytes=when {
                        ordinaryFailureAt==count -> exceptionParcel(IllegalStateException("permanent fixture read error"))
                        count<=incompleteReplies -> {
                            incompleteInfoReplies++
                            parcel { writeTypedObject(packageInfo(target,true),0) }
                        }
                        else -> {
                            normalInfoReplies++
                            parcel { writeTypedObject(packageInfo(target,false),0) }
                        }
                    }
                }
                "GET_UID_PEERS" -> {
                    val index=q.getInt("uid")-uid
                    require(index in targets.indices)
                    method="getPackagesForUid";descriptor="android.content.pm.IPackageManager"
                    bytes=parcel { writeStringArray(arrayOf(targets[index])) }
                }
                "GET_PERMISSION_FLAGS" -> {
                    method="getPermissionFlags";descriptor="android.permission.IPermissionManager"
                    // The resident wire protocol uses short names, not Android permission strings.
                    val permission=q.getString("permission")
                    require(permission in setOf("FINE","COARSE","BACKGROUND"))
                    bytes=parcel { writeInt(if(permission=="FINE")reportedFine else 0x300) }
                }
                "GET_RAW_APP_OPS" -> {
                    method="checkOperationRaw";descriptor="com.android.internal.app.IAppOpsService"
                    bytes=parcel { writeInt(4) }
                }
                "UPDATE_FINE_SENSITIVITY_BIT","UPDATE_SHARED_FINE_SENSITIVITY_BIT" -> {
                    writeRequests++
                    error("this read-only integration fixture rejects a setter")
                }
                else -> error("unexpected helper request $op")
            }
            return JSONObject().put("method",method).put("descriptor",descriptor).put("parcel",bytes)
        }
        override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean {
            data.enforceInterface(WatchProtocol.DESCRIPTOR)
            val request=JSONObject(data.readString()!!)
            check(data.dataAvail()==0)
            val result=when(code) {
                WatchProtocol.REQUEST -> response(request)
                WatchProtocol.CONFIGURE -> JSONObject().put("configured",true)
                WatchProtocol.STOP -> JSONObject().put("stopped",true)
                else -> error("unexpected watch protocol code $code")
            }
            reply!!.writeNoException();reply.writeString(result.toString());return true
        }
    }

    private fun profile(id:String)=JSONObject().put("pid",100).put("uid",2000).put("selinux","u:r:shell:s0")
        .put("abiVerified",true).put("historyAbiVerified",true).put("indicatorAbiVerified",true)
        .put("fingerprint",Build.FINGERPRINT).put("oneUi","90000").put("profileId","fixture")
        .put("watchProtocol",1).put("watchId",id)
        .put("appUpdatedAt",app.packageManager.getPackageInfo(app.packageName,0).lastUpdateTime)

    private fun worker()=WatchClient::class.java.getDeclaredField("worker").apply{isAccessible=true}.get(WatchClient) as ExecutorService
    private fun drain()=worker().submit{}.get(8,TimeUnit.SECONDS)
    private fun journalFile()=File(app.noBackupFilesDir,"original-bit-journal.json")
    private fun addEntry()=assertTrue(JournalStore(app).commit(entry()))
    private fun entry():Entry {
        val id=Identity(packageName,0,uid,listOf(signer),1_700_000_000_000L,7,1_700_000_100_000L)
        val snapshot=Snapshot(id,"Fixture",listOf(packageName),true,true,true,false,0x200,0x300,0,4,4,false)
        val fw=Firmware(Build.MANUFACTURER,Build.VERSION.SDK_INT,"90000",Build.FINGERPRINT,Build.ID,Build.MODEL,"fixture")
        return Entry(id,"Fixture",SENSITIVITY_BIT,true,TargetState.NEEDS_REAPPLY_UPDATE,System.currentTimeMillis(),fw.key,
            BootSession.current(app),true,invariantDigest=snapshot.invariantDigest(),settlingVerified=true)
    }
    private fun start(helper:Helper) {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Settings.Global.putInt(app.contentResolver,Settings.Global.ADB_ENABLED,1)
        ScopePreferences(app).select(ApplicationScope.GROUPS)
        BackgroundWatch.set(app,true)
        assertTrue(WatchClient.attach(app,helper,profile("current-read-owner"),app.applicationInfo.sourceDir,BuildConfig.VERSION_CODE.toLong()))
        drain()
    }
    private fun event(helper:Helper,delivery:WatchDelivery,revision:Long):app.bluedotoff.adb.WatchReceipt {
        val packet=delivery.offer(setOf(packageName),setOf(packageName))
        assertEquals(revision,packet[packageName])
        val receipt=WatchClient.receiveEvents(app,helper,packet,setOf(packageName))
        delivery.acknowledge(packet,receipt)
        drain()
        return receipt
    }
    @Before fun setUp() {
        oldSdk=Build.VERSION.SDK_INT;oldManufacturer=Build.MANUFACTURER
        org.robolectric.util.ReflectionHelpers.setStaticField(Build.VERSION::class.java,"SDK_INT",37)
        org.robolectric.shadows.ShadowBuild.setManufacturer("samsung")
        // Advancing the test uptime must not look like a reboot through the wall-clock fallback.
        Settings.Global.putInt(app.contentResolver,Settings.Global.BOOT_COUNT,17)
        WatchClient.stopNow(app);BackgroundWatch.set(app,false)
        CurrentReadRecovery.cancelOwner(this)
        app.getSharedPreferences("current-read-recovery",0).edit().clear().commit()
        app.getSharedPreferences("watch-retry",0).edit().clear().commit()
        journalFile().delete();File(journalFile().path+".new").delete()
    }

    @After fun tearDown() {
        drain()
        WatchClient.stopNow(app);BackgroundWatch.set(app,false)
        CurrentReadRecovery.cancelOwner(this)
        app.getSharedPreferences("current-read-recovery",0).edit().clear().commit()
        journalFile().delete();File(journalFile().path+".new").delete()
        org.robolectric.util.ReflectionHelpers.setStaticField(Build.VERSION::class.java,"SDK_INT",oldSdk)
        org.robolectric.shadows.ShadowBuild.setManufacturer(oldManufacturer)
    }

    @Test fun threeIncompletePackageInfoRepliesRetryAtFiveFifteenAndThirtyThenFinishReadOnly() {
        val helper=Helper(listOf(packageName)).apply{incompleteReplies=3}
        start(helper)
        addEntry()
        val original=journalFile().readBytes()
        val delivery=WatchDelivery()
        val initial=event(helper,delivery,1L)
        assertTrue(initial.checked.isEmpty()&&initial.failed.isEmpty())
        assertEquals(1,helper.packageReads[packageName])
        assertTrue(packageName in CurrentReadRecovery.pendingNames())
        assertTrue(CurrentReadRecovery.unconfirmedNames(app).isEmpty())
        assertEquals(0,helper.writeRequests)

        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5));drain()
        assertEquals(2,helper.packageReads[packageName])
        assertArrayEquals(original,journalFile().readBytes())
        assertEquals(0,helper.writeRequests)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(15));drain()
        assertEquals(3,helper.packageReads[packageName])
        assertArrayEquals(original,journalFile().readBytes())
        assertEquals(0,helper.writeRequests)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(30));drain()
        assertTrue("three retries follow the original incomplete read",(helper.packageReads[packageName]?:0)>=4)
        assertEquals(3,helper.incompleteInfoReplies)
        assertTrue("the fourth PackageInfo reply is complete",helper.normalInfoReplies>0)
        assertTrue(CurrentReadRecovery.pendingNames().isEmpty())
        assertTrue(CurrentReadRecovery.unconfirmedNames(app).isEmpty())
        val settled=JournalStore(app).entries().single()
        assertEquals("the entry keeps its original value",SENSITIVITY_BIT,settled.originalBit)
        assertEquals(org.robolectric.shadows.ShadowLog.getLogsForTag("bluedotOFF").joinToString("\n"){it.msg},TargetState.APPLIED,settled.state)
        assertTrue("the complete read verifies the already-hidden target",settled.settlingVerified)
        assertEquals("no Android setter was attempted",0,helper.writeRequests)

        val packet=delivery.offer(emptySet(),setOf(packageName))
        val receipt=WatchClient.receiveEvents(app,helper,packet,setOf(packageName))
        assertArrayEquals(longArrayOf(1L),receipt.checked)
        assertTrue(receipt.failed.isEmpty())
        delivery.acknowledge(packet,receipt)
    }

    @Test fun ordinarySecondPacketEndsThePendingEpisodeAndDuplicateFailureDoesNotRestartIt() {
        val helper=Helper(listOf(packageName)).apply { incompleteReplies=1;ordinaryFailureAt=2 }
        start(helper)
        addEntry()
        val delivery=WatchDelivery()
        val first=event(helper,delivery,1L)
        assertTrue(first.checked.isEmpty()&&first.failed.isEmpty())
        assertEquals(1,helper.packageReads[packageName])
        assertTrue(packageName in CurrentReadRecovery.pendingNames())

        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5));drain()
        assertEquals(2,helper.packageReads[packageName])
        assertTrue("non-transient read error ends retry suppression immediately",CurrentReadRecovery.pendingNames().isEmpty())
        assertEquals(setOf(packageName),CurrentReadRecovery.unconfirmedNames(app))
        assertEquals(0,helper.writeRequests)

        val packet=delivery.offer(emptySet(),setOf(packageName))
        val failed=WatchClient.receiveEvents(app,helper,packet,setOf(packageName))
        assertArrayEquals(longArrayOf(1L),failed.failed)
        val reads=helper.packageReads[packageName]
        val duplicate=WatchClient.receiveEvents(app,helper,packet,setOf(packageName))
        assertArrayEquals(longArrayOf(1L),duplicate.failed)
        delivery.acknowledge(packet,duplicate)
        assertEquals("the same failed event does not start another retry",reads,helper.packageReads[packageName])
    }
}
