package app.bluedotoff

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.bluedotoff.adb.*
import app.bluedotoff.core.ApplicationScope
import app.bluedotoff.core.SetupFlow
import app.bluedotoff.core.SetupStage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

// Simulate transport and use the real activity,
// session, click and Back handlers and persistent route/watch preferences.
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class,qualifiers="ko-rKR-w412dp-h915dp-xxhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class Release149SetupRoutesTest {
    private val c get()=RuntimeEnvironment.getApplication()
    private val ui get()=c.getSharedPreferences("ui-state",0)
    private val queue=SetupQueue()
    private val fake=FakeSetupRuntime()
    private fun established(pc:Boolean) {
        SetupSession.current()?.close()
        PcStart.choose(c,pc)
        BackgroundWatch.set(c,pc)
        ScopePreferences(c).select(ApplicationScope.NORMAL)
        ui.edit().putBoolean("welcomed",true).putBoolean("finalCheckResolved",true)
            .putBoolean("pcStartWatchOn",pc).putBoolean("managementChoiceResolved",!pc).commit()
    }
    private fun label(activity:LocalAdbSetupActivity,name:String):TextView {
        fun all(v:View):List<View> = listOf(v)+if(v is ViewGroup)
            (0 until v.childCount).flatMap{all(v.getChildAt(it))} else emptyList()
        val views=all(activity.findViewById<ViewGroup>(android.R.id.content)).filterIsInstance<TextView>()
        return views.single{it.text.toString()==name}
    }
    private fun advance(){
        assertEquals(1,queue.tasks.size)
        queue.next()
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun visit(wifi:Boolean,body:(LocalAdbSetupActivity,SetupSession)->Unit){
        val runtime=object:SetupRuntime by fake {
            override fun choosePcStart(on:Boolean){PcStart.choose(c,on);fake.choosePcStart(on)}
            override fun chooseShizuku(on:Boolean){ShizukuStart.choose(c,on);fake.chooseShizuku(on)}
        }
        val session=SetupSession(c,runtime,queue)
        SetupSession::class.java.getDeclaredField("active").apply{isAccessible=true}.set(null,session)
        val intent=Intent(c,LocalAdbSetupActivity::class.java)
            .putExtra(LocalAdbSetupActivity.WIRELESS_SETUP,wifi)
            .putExtra(LocalAdbSetupActivity.SHIZUKU_SWITCH,!wifi)
        val controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,intent).setup().visible()
        try{body(controller.get(),session)}
        finally{controller.pause().stop().destroy();session.close()}
    }
    private fun switched(advanced:Boolean,back:Boolean){
        established(false)
        LocalAdbSetupActivity.beginShizukuSwitch(c)
        assertTrue(ShizukuStart.chosen(c)&&BackgroundWatch.enabled(c))
        fake.shizuku=true;fake.pcStart=true;fake.pcHelper=true;fake.paired=true
        fake.batteryChoiceRequired=true
        fake.batteryChoiceResolved=AndroidSetupRuntime(c).batteryChoiceResolved
        visit(false){activity,session->
            assertEquals(SetupStage.VERIFYING,SetupFlow.stage(session.facts))
            if(advanced)assertTrue(label(activity,"문제가 있나요? 고급 옵션").performClick())
            advance()
            assertTrue(session.facts.verified)
            assertEquals(SetupStage.READY,SetupFlow.stage(session.facts))
            if(advanced){
                assertFalse(activity.isFinishing)
                val home=label(activity,"홈으로 돌아가기")
                if(back)activity.onBackPressedDispatcher.onBackPressed() else assertTrue(home.performClick())
            }
            assertTrue(activity.isFinishing)
            assertTrue("Completed Shizuku choice lost. watch="+BackgroundWatch.enabled(c),ShizukuStart.chosen(c))
            assertTrue(BackgroundWatch.enabled(c))
        }
    }
    @Test fun normalSuccessLeavesImmediately()=switched(false,false)
    @Test fun advancedHomeKeepsVerifiedSwitch()=switched(true,false)
    @Test fun advancedBackKeepsVerifiedSwitch()=switched(true,true)

    private fun pcSwitch(click:Boolean,fail:Boolean){
        established(true)
        fake.paired=true
        fake.managementChoiceResolved=AndroidSetupRuntime(c,true).managementChoiceResolved
        fake.connectEndpoint=LocalAdbDiscovery.Endpoint("phone",42000)
        fake.managementFailure=fail
        visit(true){activity,session->
            advance()
            assertEquals(SetupStage.AUTOMATIC_MANAGEMENT,SetupFlow.stage(session.facts))
            assertTrue(PcStart.chosen(c)&&BackgroundWatch.enabled(c))
            if(click){
                assertTrue((label(activity,"앱을 열 때만 관리").parent.parent as View).performClick())
                advance()
                assertEquals(1,fake.managementCalls)
                if(!fail){
                    assertTrue(activity.isFinishing)
                    assertFalse(PcStart.chosen(c))
                    assertFalse(BackgroundWatch.enabled(c))
                    return@visit
                }
                assertTrue(session.managementError.isNotBlank())
            }
            activity.onBackPressedDispatcher.onBackPressed()
            assertTrue(activity.isFinishing)
            assertTrue(PcStart.chosen(c))
            assertTrue("PC route retained but watch disabled after cancelled setup",BackgroundWatch.enabled(c))
        }
    }
    @Test fun pcBackBeforeChoicePreservesWatch()=pcSwitch(false,false)
    @Test fun pcSuccessfulOnOpenChoiceTurnsWatchOff()=pcSwitch(true,false)
    @Test fun pcFailedOnOpenChoiceThenBackPreservesWatch()=pcSwitch(true,true)
    @Test fun pcToWirelessReadyBackCommitsChoice(){
        established(true)
        fake.paired=true
        fake.managementChoiceResolved=AndroidSetupRuntime(c,true).managementChoiceResolved
        fake.connectEndpoint=LocalAdbDiscovery.Endpoint("phone",42000)
        visit(true){activity,session->
            advance()
            assertTrue(label(activity,"문제가 있나요? 고급 옵션").performClick())
            assertTrue((label(activity,"앱을 열 때만 관리").parent.parent as View).performClick())
            advance()
            assertEquals(SetupStage.READY,SetupFlow.stage(session.facts))
            assertFalse(activity.isFinishing)
            activity.onBackPressedDispatcher.onBackPressed()
            assertTrue(activity.isFinishing)
            assertFalse("Verified direct connection must replace PC",PcStart.chosen(c))
            assertFalse(BackgroundWatch.enabled(c))
            assertFalse(ui.contains("pcStartWatchOn"))
        }
    }
}
