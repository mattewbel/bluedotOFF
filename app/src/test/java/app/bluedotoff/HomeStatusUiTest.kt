package app.bluedotoff

import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import android.os.Looper
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.*
import app.bluedotoff.core.Entry
import app.bluedotoff.core.Identity
import app.bluedotoff.core.TargetState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w390dp-h932dp-night-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeStatusUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var controller: ActivityController<ComponentActivity>

    @Before fun create() {
        controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
    }

    @After fun destroy() {
        val content = controller.get().findViewById<ViewGroup>(android.R.id.content)
        for (i in 0 until content.childCount) (content.getChildAt(i) as? ComposeView)?.disposeComposition()
        content.removeAllViews()
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val row=Entry(Identity("fixture.one",0,10101,listOf("fixture"),1,1,1),
        "Fixture",256,true,TargetState.APPLIED,1,"os","boot",true,settlingVerified=true)
    private val source=UiModel(gate=Gate.READY,page=Page.HOME,entries=listOf(row),connected=false,
        paired=true,autoPermission=true,autoManagement=true,scopeResolved=true,usbDebugging=true,
        wifiConnected=false,compatibility="Wi-Fi에 연결해주세요.",lastCheckedAt=System.currentTimeMillis()-5*3600_000L)
    private val state=mutableStateOf(source)
    private var wifi=0
    private var review=0
    private fun present():Appearance {
        val appearance=Appearance(controller.get())
        appearance.choose(HomeStyle.CAT)
        controller.get().setContent {
            CompositionLocalProvider(LocalAppearance provides appearance) {
                BlueDotApp(state.value, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
                    clearNotice = {}, openReviewWifi = { review++ }, openHomeWifi = { wifi++ })
            }
        }
        compose.waitForIdle()
        return appearance
    }
    @Test fun lastFullTimeOpensDetailsWithoutDoingWork(){
        present()
        compose.onNodeWithText("지난번엔 모두 숨겨졌어요").assertIsDisplayed()
        compose.onNodeWithText("5시간 전",substring=true).assertIsDisplayed()
        compose.onNodeWithText("마지막 전체 확인").performClick()
        compose.onNodeWithText("확인").performClick()
        compose.onNodeWithText("마지막 전체 확인").assertIsDisplayed()
        assertEquals(0,wifi)
        assertEquals(0,review)
    }
    @Test fun wifiActionIsForHomeAndDisappearsWhenTheConnectionIsBack(){
        val appearance=present()
        for(style in HomeStyle.entries) {
            compose.runOnIdle { appearance.choose(style); state.value=source }
            compose.mainClock.advanceTimeBy(600)
            compose.onNodeWithText("Wi-Fi 설정 열기").performClick()
            compose.runOnIdle { state.value=source.copy(connected=true,watchRunning=true,
                freshPackages=setOf(row.identity.packageName)) }
            compose.onNodeWithText("Wi-Fi 설정 열기").assertDoesNotExist()
            compose.onNodeWithText("모두 숨겨졌어요").assertExists()
        }
        assertEquals(HomeStyle.entries.size,wifi)
        assertEquals(0,review)
    }
    @Test fun sameHeightAndEqualWidthsOnEveryTheme(){
        val appearance=present()
        fun size(label:String)=compose.onNode(hasClickAction() and hasText(label)).fetchSemanticsNode().size
        for(style in HomeStyle.entries) {
            compose.runOnIdle { appearance.choose(style) }
            compose.mainClock.advanceTimeBy(800)
            val add=size("앱 추가")
            val restore=size("앱 복원")
            val connect=size("Wi-Fi 설정 열기")
            assertEquals(104,add.height)
            assertEquals(add,restore)
            assertEquals(add.height,connect.height)
            assertEquals(2*add.width+20,connect.width)
        }
    }
    @Test fun anIncompleteReadDoesNotAdvanceTheDisplayedTime(){
        present()
        compose.runOnIdle { state.value=source.copy(connected=true,wifiConnected=true,
            freshPackages=setOf("other"),compatibility="앱 확인 완료") }
        compose.onNodeWithText("모두 숨겨졌어요").assertDoesNotExist()
        compose.onNodeWithText("지난번엔 모두 숨겨졌어요").assertExists()
        compose.onNodeWithText("5시간 전",substring=true).assertExists()
        compose.onNodeWithText("Wi-Fi 설정 열기").assertDoesNotExist()
    }

    @Test fun monitorStaysAccessibleDuringChecksAndStopsWithItsOwnNotice(){
        val home=source.copy(connected=true,wifiConnected=true,compatibility="앱 확인 완료",
            backgroundWatch=true,watchRunning=true,watchAcknowledged=true,
            freshPackages=setOf(row.identity.packageName),lastCheckedAt=System.currentTimeMillis())
        state.value=home
        val appearance=present()
        for(style in HomeStyle.entries){
            compose.runOnIdle{appearance.choose(style);state.value=home}
            compose.onNodeWithText("작동 중").performScrollTo().assertIsDisplayed()
            compose.runOnIdle{state.value=home.copy(rechecking=true,scanProgress=app.bluedotoff.core.ScanProgress(9,12))}
            compose.mainClock.advanceTimeBy(700)
            compose.onNodeWithText("9 / 12",substring=true).assertExists()
            compose.onNodeWithText("작동 중").performScrollTo().performClick()
            compose.onNodeWithText("감시가 연결됐어요.").assertExists()
            compose.onNodeWithText("확인").performClick()
            compose.runOnIdle{state.value=home.copy(watchRunning=false)}
            compose.onNodeWithText("작동 중").assertDoesNotExist()
            compose.onNodeWithText("백그라운드 감시가 멈춰 있어요").assertExists()
            compose.runOnIdle{state.value=home.copy(backgroundWatch=false,watchRunning=false)}
            compose.onNodeWithText("백그라운드 감시가 멈춰 있어요").assertDoesNotExist()
            compose.onNodeWithText("작동 중").assertDoesNotExist()
        }
        assertEquals(0,wifi)
        assertEquals(0,review)
    }

    @Test @Config(qualifiers="de-rDE-w360dp-h740dp-night-xhdpi",fontScale=2f)
    fun narrowGermanNavigationAndCompletedTimeAreActionable(){
        val ctx=controller.get()
        state.value=source.copy(connected=true,backgroundWatch=true,watchRunning=true,watchAcknowledged=true,
            lastCheckedAt=System.currentTimeMillis(),compatibility="앱 확인 완료",freshPackages=setOf(row.identity.packageName))
        present()
        compose.onNodeWithText("Optionen").assertHasClickAction().assertIsDisplayed()
        compose.onNodeWithText(UiText.text(ctx,"작동 중")).performScrollTo().assertHasClickAction()
        compose.runOnIdle{state.value=state.value.copy(lastCheckFailed=true)}
        compose.onNodeWithText(UiText.text(ctx,"최근 확인 실패")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("백그라운드 감시 중").assertDoesNotExist()
        compose.runOnIdle{state.value=state.value.copy(lastCheckedAt=0L)}
        compose.onNodeWithText(UiText.text(ctx,"최근 확인 실패")).assertExists()
        compose.onNodeWithText(UiText.text(ctx,"백그라운드 감시 중")).assertHasClickAction()
    }

    @Test @Config(qualifiers="pt-rBR-w320dp-h640dp-night-xhdpi",fontScale=2f)
    fun arrowOpensHistoryWhenHideMovesBelow(){
        val ctx=controller.get()
        val recent=app.bluedotoff.core.DiscoveredApp("demo.needle","Maps",11010,launcher=true,
            access=app.bluedotoff.core.LocationAccess(fine=System.currentTimeMillis()-480000L))
        val model=source.copy(connected=true,wifiConnected=true,historyAvailable=true,
            discovered=listOf(recent),compatibility="앱 확인 완료")
        var visits=0
        val hidden=mutableListOf<String>()
        ctx.setContent {
            androidx.compose.material3.MaterialTheme {
                Box(Modifier.fillMaxWidth().padding(horizontal=24.dp).testTag("area")){
                    RecentUse(HomeStyle.YARD,model,{visits++},{hidden+=it})
                }
            }
        }
        val name=compose.onNodeWithText("Maps").fetchSemanticsNode().boundsInRoot
        val hide=compose.onNodeWithText(UiText.text(ctx,"숨기기")).assertIsEnabled()
        val area=compose.onNodeWithTag("area")
        val y=name.center.y-area.fetchSemanticsNode().boundsInRoot.top
        check(hide.fetchSemanticsNode().boundsInRoot.top>=name.bottom)
        area.performTouchInput { click(Offset(width-8.dp.toPx(),y)) }
        compose.runOnIdle { assertEquals(1,visits);assertEquals(emptyList<String>(),hidden) }
        hide.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1,visits);assertEquals(listOf("demo.needle"),hidden) }
    }
}
