package app.bluedotoff

import android.app.Application
import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Parcel
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.bluedotoff.adb.ShizukuStart
import app.bluedotoff.adb.WatchClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import rikka.shizuku.Shizuku
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Keep ensureStarted and ShizukuStart.launch real. Only the external Shizuku API is substituted:
 * it returns a service Binder, then the user changes modes before launch consumes that Binder. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class,
    shadows = [WatchShizukuCancellationTest.ReadyShizuku::class], instrumentedPackages = ["rikka.shizuku"])
@LooperMode(LooperMode.Mode.PAUSED)
class WatchShizukuCancellationTest {
    private val c get() = ApplicationProvider.getApplicationContext<Application>().also {
        it.applicationInfo.sourceDir = "/data/app/fixture/base.apk"
    }

    @Implements(value = Shizuku::class, isInAndroidSdk = false)
    class ReadyShizuku {
        companion object {
            var onBind: ((ServiceConnection) -> Unit)? = null
            val binds = AtomicInteger()
            val unbinds = AtomicInteger()
            @JvmStatic @Implementation fun pingBinder() = true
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

    @Before fun prepare() {
        ReadyShizuku.binds.set(0)
        ReadyShizuku.unbinds.set(0)
        ReadyShizuku.onBind = null
        LifecycleEvents.widget = null
        LifecycleEvents.listener = null
        ForegroundState.stopped()
        Settings.Global.putInt(c.contentResolver, Settings.Global.BOOT_COUNT, 7)
        Settings.Global.putInt(c.contentResolver, Settings.Global.ADB_ENABLED, 1)
        BackgroundWatch.set(c, true)
        ShizukuStart.choose(c, true)
        c.getSharedPreferences("watch-evidence", 0).edit().clear().commit()
    }

    @After fun cleanup() {
        ReadyShizuku.onBind = null
        BackgroundWatch.set(c, false)
        WatchClient.stopNow(c)
        ForegroundState.stopped()
        LifecycleEvents.widget = null
        LifecycleEvents.listener = null
    }

    @Test fun modeChangeAfterServiceBindingIsWithdrawalWithoutStartTransactionOrCooldown() {
        assertEquals("the external API shadow must be active", ShizukuStart.State.READY, ShizukuStart.state(c))
        val transactions = AtomicInteger()
        val service = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                transactions.incrementAndGet()
                reply!!.writeInt(0)
                return true
            }
        }
        ReadyShizuku.onBind = { connection ->
            connection.onServiceConnected(ComponentName(c.packageName, "FixtureStarter"), service)
            // This occurs inside the real launch(), after its initial wanted() check.
            ShizukuStart.choose(c, false)
        }
        val result = FutureTask { WatchClient.ensureStarted(c, afterRestart = true) }
        val thread = Thread(result, "test-shizuku-cancellation")
        thread.start()
        try {
            assertFalse(result.get(8, TimeUnit.SECONDS))
        } finally {
            if (!result.isDone) { result.cancel(true); thread.interrupt() }
            thread.join(1_000)
        }
        assertFalse("the real start worker must finish", thread.isAlive)
        assertEquals(1, ReadyShizuku.binds.get())
        assertEquals("the bound service is always removed", 1, ReadyShizuku.unbinds.get())
        assertEquals("a cancelled start must not run the helper script", 0, transactions.get())
        assertFalse(WatchClient.available(c))
        assertFalse(ShizukuStart.chosen(c))
        val lastStart = WatchClient::class.java.getDeclaredField("lastStart").apply { isAccessible = true }
        assertEquals("cancellation must allow the next intentional start immediately", 0L, lastStart.getLong(WatchClient))
        val report = WatchEvidence.report(c)
        assertTrue(report, report.contains(" | app: VISIT_ENDED"))
        assertFalse(report, report.contains(" | app: RESIDENT_LAUNCH"))
        assertFalse(report, report.contains("HANDSHAKE_TIMEOUT"))
        assertEquals("switching modes must not open a wireless fallback", 0,
            Settings.Global.getInt(c.contentResolver, "adb_wifi_enabled", 0))
    }
}
