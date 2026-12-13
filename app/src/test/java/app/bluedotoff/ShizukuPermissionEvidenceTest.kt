package app.bluedotoff

import android.app.Application
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.provider.Settings
import app.bluedotoff.adb.ShizukuStart
import app.bluedotoff.adb.WatchClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import rikka.shizuku.Shizuku

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class,shadows=[ShizukuPermissionEvidenceTest.Api::class],instrumentedPackages=["rikka.shizuku"])
class ShizukuPermissionEvidenceTest {
    private val c get()=RuntimeEnvironment.getApplication()
    @Implements(value=Shizuku::class,isInAndroidSdk=false)
    class Api { companion object {
        var permission=PackageManager.PERMISSION_DENIED
        var fail=false
        var alive=true
        var serverUid=2000
        @JvmStatic @Implementation fun pingBinder()=alive
        @JvmStatic @Implementation fun isPreV11()=false
        @JvmStatic @Implementation fun getVersion()=12
        @JvmStatic @Implementation fun getUid()=serverUid
        @JvmStatic @Implementation fun checkSelfPermission():Int { if(fail)error("temporary remote failure");return permission }
        @JvmStatic @Implementation fun addRequestPermissionResultListener(listener:Shizuku.OnRequestPermissionResultListener) {}
        @JvmStatic @Implementation fun addBinderReceivedListenerSticky(listener:Shizuku.OnBinderReceivedListener) { listener.onBinderReceived() }
    } }
    @Before fun prepare() {
        Api.permission=PackageManager.PERMISSION_DENIED;Api.fail=false;Api.alive=true;Api.serverUid=2000
        BackgroundWatch.set(c,false);ShizukuStart.choose(c,true)
        Settings.Global.putInt(c.contentResolver,Settings.Global.ADB_ENABLED,0)
        Settings.Global.putInt(c.contentResolver,"adb_wifi_enabled",1)
    }
    @After fun cleanup() {
        BackgroundWatch.set(c,false);WatchClient.stopNow(c);ShizukuStart.permissionResult(c,true)
        ShizukuStart.choose(c,false);LifecycleEvents.listener=null;LifecycleEvents.widget=null
    }
    @Test fun initialDeniedPermissionCanBecomeGrantedInManagerWithoutNewBinder() {
        assertTrue(ShizukuStart.observe(c).isSuccess)
        assertTrue(ShizukuStart.accessBlocked(c))
        Api.permission=PackageManager.PERMISSION_GRANTED
        assertEquals(ShizukuStart.State.READY,ShizukuStart.state(c))
        assertFalse(ShizukuStart.accessBlocked(c))
    }
    @Test fun cachedGrantCannotOverrideExplicitDenialAndFreshGrantCallbackRestoresAccess() {
        Api.permission=PackageManager.PERMISSION_GRANTED
        ShizukuStart.observe(c)
        assertEquals(ShizukuStart.State.READY,ShizukuStart.state(c))
        ShizukuStart.permissionResult(c,false)
        assertEquals("the upstream API can still cache GRANTED",PackageManager.PERMISSION_GRANTED,Api.permission)
        assertEquals(ShizukuStart.State.NOT_ALLOWED,ShizukuStart.state(c))
        assertTrue(ShizukuStart.accessBlocked(c))
        ShizukuStart.permissionResult(c,true)
        assertEquals(ShizukuStart.State.READY,ShizukuStart.state(c))
    }
    @Test fun permissionReadFailureIsNotConfirmedDenial() {
        Api.fail=true
        assertTrue(ShizukuStart.observe(c).isSuccess)
        assertEquals(ShizukuStart.State.OFF,ShizukuStart.state(c))
        assertFalse(ShizukuStart.accessBlocked(c))
    }
    @Test fun unsupportedFreshServerBlocksButMissingStarterDoesNotRevokeAuthenticatedHelper() {
        Api.permission=PackageManager.PERMISSION_GRANTED;ShizukuStart.observe(c)
        BackgroundWatch.set(c,true)
        val binder=Binder()
        val owner=WatchClient.Connection(binder,JSONObject(),IBinder.DeathRecipient{},false)
        WatchClient::class.java.getDeclaredField("current").apply{isAccessible=true}.set(WatchClient,owner)
        Api.alive=false
        assertTrue("an authenticated owner can work over the wireless-only Shizuku route",WatchClient.available(c))
        assertTrue(WatchClient.owns(c,binder))
        Settings.Global.putInt(c.contentResolver,"adb_wifi_enabled",-1)
        assertFalse(WatchClient.available(c));assertFalse(WatchClient.owns(c,binder))
        Settings.Global.putInt(c.contentResolver,"adb_wifi_enabled",0)
        assertFalse(WatchClient.available(c));assertFalse(WatchClient.owns(c,binder))
        Settings.Global.putInt(c.contentResolver,"adb_wifi_enabled",1)
        Api.alive=true;Api.serverUid=0;ShizukuStart.observe(c)
        assertEquals(ShizukuStart.State.ROOT,ShizukuStart.state(c))
        assertTrue(ShizukuStart.accessBlocked(c))
        assertFalse(WatchClient.available(c));assertFalse(WatchClient.owns(c,binder))
    }
}
