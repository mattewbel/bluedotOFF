package app.bluedotoff

import android.app.Application
import android.content.AttributionSource
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.*
import androidx.test.core.app.ApplicationProvider
import app.bluedotoff.adb.ResidentWatchHelper
import app.bluedotoff.adb.WatchDelivery
import org.json.JSONArray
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
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** Permission callbacks are hints: they may speed delivery, but retain bounded follow-ups and target ownership. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class ResidentWatchPermissionSignalTest {
    class Holder(@JvmField val provider: Endpoint)
    class Manager(val holder: Holder) {
        fun getContentProviderExternal(name:String,user:Int,token:IBinder,tag:String)=holder
        fun removeContentProviderExternalAsUser(name:String,token:IBinder,user:Int) {}
    }
    class Endpoint(val uid:Int) {
        data class Call(val method:String,val packages:List<String>)
        val calls=mutableListOf<Call>()
        var offline=false
        var checked=true
        var targetList="[]"
        fun call(source:AttributionSource,authority:String,method:String,arg:String?,extras:Bundle):Bundle {
            calls+=Call(method,extras.getStringArrayList("packages").orEmpty())
            check(!offline) { "fixture provider temporarily unavailable" }
            return Bundle().apply {
                putInt("uid",uid);putBoolean("enabled",true);putString("targets",targetList)
                if(checked)putLongArray("checkedRevisions",extras.getLongArray("revisions"))
            }
        }
    }

    private fun field(name:String)=ResidentWatchHelper::class.java.getDeclaredField(name).apply{isAccessible=true}
    private fun invoke(name:String,types:Array<Class<*>>,vararg args:Any?) =
        ResidentWatchHelper::class.java.getDeclaredMethod(name,*types).apply{isAccessible=true}.invoke(ResidentWatchHelper,*args)
    private val app get()=ApplicationProvider.getApplicationContext<Application>()
    private lateinit var endpoint:Endpoint
    private lateinit var worker:ExecutorService

    private fun rows(targets:Map<String,Int>)=JSONArray().apply {
        targets.forEach{(name,uid)->put(JSONObject().put("package",name).put("uid",uid))}
    }
    private fun setup(targets:Map<String,Int>) {
        val pm=app.packageManager
        val membership=pm.getPackageInfo(app.packageName,PackageManager.GET_SIGNING_CERTIFICATES)
        val sig=Signature(byteArrayOf(5,4,3,2,1))
        val signed=SigningInfo().also{shadowOf(it).setSignatures(arrayOf(sig))}
        membership.signingInfo=signed;membership.signatures=arrayOf(sig)
        shadowOf(pm).installPackage(membership)
        val pi=pm.getPackageInfo(app.packageName,PackageManager.GET_SIGNING_CERTIFICATES)
        val appUid=pi.applicationInfo!!.uid
        shadowOf(pm).setPackagesForUid(appUid,app.packageName)
        check(pi.longVersionCode==BuildConfig.VERSION_CODE.toLong())

        field("context").set(null,app)
        field("apk").set(null,pi.applicationInfo!!.sourceDir)
        field("signer").set(null,listOf(BinderBackend.digest(sig.toByteArray())))
        field("appUid").setInt(null,appUid)
        field("appUpdatedAt").setLong(null,pi.lastUpdateTime)
        field("proof").set(null,JSONObject())
        field("main").set(null,Handler(Looper.getMainLooper()))
        field("stopping").setBoolean(null,false)
        field("targets").set(null,targets)
        field("targetVersion").setLong(null,0L)
        val delivery=field("delivery").get(ResidentWatchHelper)
        for(name in listOf("outstanding","failures")) {
            val state=delivery.javaClass.getDeclaredField(name).apply{isAccessible=true}.get(delivery) as MutableMap<*,*>
            state.clear()
        }
        delivery.javaClass.getDeclaredField("serial").apply{isAccessible=true}.setLong(delivery,0L)
        field("ends").get(ResidentWatchHelper).let { list ->
            (list as List<*>).forEach{field("main").get(ResidentWatchHelper).let{h->(h as Handler).removeCallbacks(it as Runnable)}}
        }
        field("permissionSignals").get(ResidentWatchHelper).let { signals ->
            signals.javaClass.getMethod("offer",Set::class.java,Set::class.java,Long::class.javaPrimitiveType)
                .invoke(signals,emptySet<String>(),emptySet<String>(),0L)
        }
        field("windows").get(ResidentWatchHelper).let { list ->
            (list as List<*>).forEach{window->window!!::class.java.getMethod("take").invoke(window)}
        }
        val json=rows(targets).toString()
        endpoint=Endpoint(appUid).also{it.targetList=json}
        field("am").set(null,Manager(Holder(endpoint)))
        worker=field("callbacks").get(ResidentWatchHelper) as ExecutorService
        invoke("validateInstall",emptyArray())
    }
    private fun flushMain()=shadowOf(Looper.getMainLooper()).idle()
    private fun tick(ms:Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        drainWorker()
    }
    private fun drainWorker() { worker.submit {}.get(6,TimeUnit.SECONDS) }
    private fun permission(uid:Int) { invoke("permissionChanged",arrayOf(Int::class.javaPrimitiveType!!),uid) }
    private fun configure(targets:Map<String,Int>) {
        endpoint.targetList=rows(targets).toString()
        invoke("configure",arrayOf(JSONArray::class.java),rows(targets))
    }
    @Before fun reset() { setup(mapOf("test.signal" to 10500)) }
    @After fun drain() { flushMain();drainWorker() }

    @Test fun permissionChangeDeliversImmediatelyAndKeepsBothTimedChecks() {
        val pkg="test.signal"
        permission(10500);flushMain();drainWorker()
        assertEquals(listOf(Endpoint.Call("event",listOf(pkg))),endpoint.calls)
        tick(749);assertEquals(1,endpoint.calls.size)
        tick(1);assertEquals(2,endpoint.calls.size)
        assertEquals(listOf(pkg),endpoint.calls.last().packages)
        tick(4_249);assertEquals(2,endpoint.calls.size)
        tick(1);assertEquals(3,endpoint.calls.size)
        assertEquals(listOf(pkg),endpoint.calls.last().packages)
    }

    @Test fun packageConfigurationDoesNotConsumePermissionFastPathOrRegisterImmediately() {
        val pkg="test.new"
        configure(mapOf(pkg to 10501));flushMain();drainWorker()
        assertTrue("configuration only schedules the normal trailing check",endpoint.calls.isEmpty())
        permission(10501);flushMain();drainWorker()
        assertEquals(listOf(Endpoint.Call("event",listOf(pkg))),endpoint.calls)
    }

    @Test fun configuring216TargetsDoesNotSendAnImmediatePermissionCheck() {
        val many=(0 until 216).associate{"test.target$it" to (10_000+it)}
        configure(many);flushMain();drainWorker()
        assertTrue("registration alone only queues normal event windows",endpoint.calls.isEmpty())
        permission(10_215);flushMain();drainWorker()
        assertEquals(listOf(Endpoint.Call("event",listOf("test.target215"))),endpoint.calls)
    }

    @Test fun selfWritePermissionBurstIsRateLimitedPerPackage() {
        permission(10500);flushMain();drainWorker()
        tick(100)
        val beforeBurst=endpoint.calls.size
        permission(10500);flushMain();drainWorker()
        assertEquals("callbacks within the 3s gate add no immediate send",beforeBurst,endpoint.calls.size)
        tick(2_900)
        val beforeGateOpens=endpoint.calls.size
        permission(10500);flushMain();drainWorker()
        assertEquals("the package can use its fast path again at 3s",beforeGateOpens+1,endpoint.calls.size)
        assertEquals(listOf("test.signal"),endpoint.calls.last().packages)
    }

    @Test fun oneUidPacketIncludesItsGroupAndOtherUidCanDeliverWithoutStarvation() {
        val a="test.shared.a";val b="test.shared.b";val c="test.other"
        configure(mapOf(a to 10510,b to 10510,c to 10511));flushMain();drainWorker()
        endpoint.calls.clear()
        permission(10510);flushMain();drainWorker()
        assertEquals(setOf(a,b),endpoint.calls.single().packages.toSet())
        permission(10511);flushMain();drainWorker()
        assertEquals(listOf(c),endpoint.calls.last().packages)
    }

    @Test fun queuedCallbackUsesCurrentUidMembershipAndDropsRemovedOrStoppedTargets() {
        val pkg="test.signal"
        permission(10500)
        configure(mapOf(pkg to 10501))
        flushMain();drainWorker()
        assertTrue("old UID no longer matches the current target",endpoint.calls.isEmpty())

        permission(10501)
        configure(emptyMap())
        flushMain();drainWorker()
        assertTrue("removed target is not sent when its callback dispatches",endpoint.calls.isEmpty())

        configure(mapOf(pkg to 10501));flushMain();drainWorker()
        permission(10501);field("stopping").setBoolean(null,true)
        flushMain();drainWorker()
        assertTrue("stopping helper drops queued callback",endpoint.calls.isEmpty())
        tick(5_000)
        assertTrue("stopping helper also drops pending window callbacks",endpoint.calls.isEmpty())
    }

    @Test fun failedImmediateDeliveryRemainsPendingForFollowupAndHeartbeatUntilAcknowledged() {
        val pkg="test.signal"
        endpoint.offline=true
        endpoint.checked=false
        permission(10500);flushMain();drainWorker()
        assertEquals(listOf(Endpoint.Call("event",listOf(pkg))),endpoint.calls)
        endpoint.offline=false
        tick(750)
        assertEquals("normal event-window follow-up retries the pending target",listOf(pkg),endpoint.calls.last().packages)
        invoke("send",arrayOf(String::class.java,Set::class.java),"state",emptySet<String>())
        drainWorker()
        assertEquals("heartbeat also reoffers an unacknowledged target",listOf(pkg),endpoint.calls.last().packages)
        endpoint.checked=true
        invoke("send",arrayOf(String::class.java,Set::class.java),"state",emptySet<String>())
        drainWorker()
        invoke("send",arrayOf(String::class.java,Set::class.java),"state",emptySet<String>())
        drainWorker()
        assertEquals("an acknowledged check stops replaying",emptyList<String>(),endpoint.calls.last().packages)
        assertEquals(listOf("event","event","state","state","state"),endpoint.calls.map{it.method})
    }
}
