package app.bluedotoff

import android.app.Application
import android.os.Looper
import app.bluedotoff.adb.*
import app.bluedotoff.core.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class SetupContinuityTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private val main get()=shadowOf(Looper.getMainLooper())
    private val fake=FakeSetupRuntime()
    private val queue=SetupQueue()
    private var ambiguous=false
    private var discoveries=0
    private val radio=object:SetupRuntime by fake {
        var changed:(()->Unit)?=null
        override fun discover(changed:()->Unit):SetupDiscoveryAccess {
            discoveries++
            val delegate=fake.discover(changed)
            return object:SetupDiscoveryAccess by delegate {
                override fun candidates(type:String,guid:String?):List<LocalAdbDiscovery.Endpoint> {
                    val found=delegate.candidates(type,guid)
                    return if(ambiguous && type==LocalAdbDiscovery.CONNECT)
                        found+LocalAdbDiscovery.Endpoint("other",42001) else found
                }
                override fun choose(type:String){delegate.choose(type);ambiguous=false}
            }
        }
        override fun observeWifi(changed:()->Unit):AutoCloseable {
            this.changed=changed
            return AutoCloseable { this.changed=null }
        }
        fun wifi(on:Boolean){fake.wifiConnected=on;changed?.invoke();main.idle()}
    }
    private val session by lazy {SetupSession(app,radio,queue)}
    private fun stage()=SetupFlow.stage(session.facts)
    private fun advance(seconds:Long)=main.idleFor(seconds,TimeUnit.SECONDS)
    private fun drain(){queue.next();main.idle()}
    @Before fun init(){
        app.getSharedPreferences("ui-state",0).edit().putBoolean("welcomed",true).commit()
        app.getSharedPreferences("application-scope",0).edit().clear().commit()
        fake.finalCheckResolved=false
        fake.managementChoiceResolved=false
        fake.connectEndpoint=LocalAdbDiscovery.Endpoint("saved",42000)
        fake.pairEndpoint=LocalAdbDiscovery.Endpoint("own",37000)
    }
    @After fun close(){session.close();main.idle()}

    private fun reconnect(second:Boolean,delay:Long){
        fake.paired=true
        fake.connectFailure=second
        session.attach{};drain()
        if(second){fake.connectFailure=false;advance(1);drain()}
        assertEquals(SetupStage.AUTOMATIC_MANAGEMENT,stage())
        advance(delay)
        radio.wifi(false);advance(1);radio.wifi(true)
        advance(2)
        assertEquals(1,queue.tasks.size)
        drain()
        assertEquals(SetupStage.AUTOMATIC_MANAGEMENT,stage())
        assertEquals(if(second)3 else 2,fake.initialChecks)
        assertTrue(queue.tasks.isEmpty())
    }
    @Test fun earlyReturn()=reconnect(false,2)
    @Test fun lateReturn()=reconnect(false,17)
    @Test fun returnAfterSecondSuccess()=reconnect(true,2)
    @Test fun returningScreenAndWifiSignalShareOneDiscovery(){
        fake.paired=true
        session.attach{};drain()
        radio.wifi(false)
        fake.wifiConnected=true
        session.resume()
        repeat(4){radio.wifi(true)}
        assertEquals(2,discoveries)
        assertEquals(1,queue.tasks.size)
        drain()
        assertEquals(SetupStage.AUTOMATIC_MANAGEMENT,stage())
        assertEquals(2,fake.initialChecks)
        assertEquals(0,fake.fullScans)
    }

    @Test fun interruptedPairingAcceptsFreshInput(){
        session.attach{};session.openManual();session.submit("123456")
        radio.wifi(false);drain();radio.wifi(true)
        session.openManual();session.submit("654321")
        assertEquals(1,queue.tasks.size)
        drain();drain()
        assertEquals(SetupStage.AUTOMATIC_MANAGEMENT,stage())
        assertEquals(1,fake.pairCalls)
    }
    @Test fun interruptionDuringManagementRequiresFreshChoice(){
        fake.paired=true
        session.attach{};drain()
        session.enableManagement()
        radio.wifi(false);drain();radio.wifi(true);drain()
        assertEquals(SetupStage.AUTOMATIC_MANAGEMENT,stage())
        assertEquals(0,fake.managementCalls)
        session.skipManagement();session.chooseScope(ApplicationScope.ALL);drain()
        assertEquals(1,fake.fullScans)
        assertEquals(SetupStage.READY,stage())
    }
    @Test fun queuedFinalScanIsCancelledBeforeWorkAndOnlyFreshScanCompletes(){
        fake.paired=true
        session.attach{};drain();session.skipManagement();session.chooseScope(ApplicationScope.ALL)
        radio.wifi(false);drain();radio.wifi(true);drain();drain()
        assertEquals(1,fake.fullScans)
        assertEquals(SetupStage.READY,stage())
    }
    @Test fun finalCheckStartsAfterBusyClears(){
        fake.paired=true
        session.attach{};drain();session.skipManagement()
        fake.busy=true;session.chooseScope(ApplicationScope.ALL)
        assertEquals(SetupStage.FINAL_CHECK,stage())
        fake.busy=false;advance(3)
        assertEquals(1,queue.tasks.size)
        drain()
        assertEquals(SetupStage.READY,stage())
        assertEquals(1,fake.fullScans)
    }
    @Test fun expiredSessionRequiresExplicitRetry(){
        fake.wireless=false
        session.attach{};advance(305)
        fake.wireless=true;session.resume();main.idle()
        assertEquals(SetupStage.SESSION_EXPIRED,stage())
        session.retryConnection();main.idle()
        assertEquals(SetupStage.PAIRING_NOTIFICATION_READY,stage())
    }
    @Test fun serviceExpiryBeforeEnablingWirelessOffersResumeAndRejectsStaleCode(){
        fake.wireless=false
        session.attach{};session.prepareSettingsHandoff()
        session.pairingLifetimeExpired()
        assertEquals(SetupStage.SESSION_EXPIRED,stage())
        fake.wireless=true;session.resume()
        session.submit("123456",manualPort=40444)
        assertTrue(queue.tasks.isEmpty())
        session.retryConnection()
        assertEquals(SetupStage.PAIRING_NOTIFICATION_READY,stage())
    }
    @Test fun permanentBusyOffersOneExplicitRetry(){
        fake.paired=true
        session.attach{};drain();session.skipManagement()
        fake.busy=true;session.chooseScope(ApplicationScope.ALL)
        repeat(8){session.refresh()}
        advance(12)
        assertEquals(SetupStage.CONNECTION_RECOVERY,stage())
        fake.busy=false;advance(3)
        assertTrue(queue.tasks.isEmpty())
        session.retryConnection();drain();drain()
        assertEquals(SetupStage.READY,stage())
        assertEquals(1,fake.fullScans)
    }
    @Test fun authenticationFailureDoesNotLoopOnWifiChanges(){
        fake.paired=true;fake.connectFailure=true
        session.attach{};drain();advance(1);drain()
        assertEquals(SetupStage.CONNECTION_RECOVERY,stage())
        radio.wifi(false);advance(1);radio.wifi(true);advance(3)
        fake.wireless=false;session.refresh();fake.wireless=true;session.resume();advance(2)
        assertTrue(queue.tasks.isEmpty())
        assertEquals(2,fake.initialChecks)
    }
    @Test fun ambiguousDiscoveryOffersExplicitSelection(){
        fake.paired=true;ambiguous=true
        session.attach{};advance(16)
        assertEquals(SetupStage.DISCOVERY_RECOVERY,stage())
        assertTrue(queue.tasks.isEmpty())
        session.chooseConnection();main.idle()
        assertTrue(fake.chosen)
        advance(1)
        assertEquals(1,queue.tasks.size)
        drain()
        assertEquals(SetupStage.AUTOMATIC_MANAGEMENT,stage())
    }
}
