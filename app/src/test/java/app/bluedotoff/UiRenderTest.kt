package app.bluedotoff

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import org.robolectric.Shadows.shadowOf
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.bluedotoff.core.*
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit
import androidx.test.espresso.IdlingPolicies

/** Real Compose renderer with simulated data on the JVM. No phone, Shizuku or metadata writes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="ko-rKR-w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiRenderTest {
    @Test fun lastCheckClockChangesAtTheMinuteAndOnResumeWithoutANewCheck(){
        var now=60_950L
        controller.get().setContent{androidx.compose.material3.Text(lastCheckAge(1_000L){now})}
        compose.onNodeWithText("방금 전").assertExists()
        now=61_010L
        compose.mainClock.advanceTimeBy(100L)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
        compose.onNodeWithText("1분 전").assertExists()
        controller.pause().stop()
        now=481_020L
        controller.restart().resume().visible()
        compose.onNodeWithText("8분 전").assertExists()
    }

    @Test fun retiredLocationExplanationRemainsInHistoryWithoutAReapplyAction(){
        val m=model(applied=true,page=Page.HISTORY)
        val retired=m.entries.single().copy(label="Bose",enabled=false,state=TargetState.NOT_APPLIED,locationRetired=true)
        render("130-location-retired-history",m.copy(entries=listOf(retired),historyView=HistoryView.REAPPLY))
        compose.onNodeWithText("관리 목록에서 제외한 앱").assertExists()
        compose.onNodeWithText("Bose").assertExists()
        compose.onNodeWithText("업데이트 후 위치 권한 요청이 없어졌어요.").assertExists()
    }
    @Test fun batterySettingIsAvailableForWirelessUsers(){batterySetting(false)}
    @Test fun batterySettingIsAvailableForUsbUsers(){batterySetting(true)}
    private fun batterySetting(watching:Boolean){
        var requested:Boolean?=null
        val current=androidx.compose.runtime.mutableStateOf(model(page=Page.SETTINGS).copy(backgroundWatch=watching,batteryUnrestricted=watching))
        controller.get().setContent{BlueDotApp(current.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},openBattery={requested=it})}
        val row=compose.onNode(isToggleable() and hasText(BatteryOptimization.TITLE)).performScrollTo()
        if(watching)row.assertIsOn()else row.assertIsOff()
        // How to turn it off only while it is on (DeepSeek review 2026-10-22).
        val hint=compose.onNodeWithText("끄려면 앱 정보 → 배터리에서 ‘최적화’를 선택해주세요.")
        if(watching)hint.assertExists()else hint.assertDoesNotExist()
        row.performClick();org.junit.Assert.assertEquals(!watching,requested)
        // Opening a system screen is not consent; keep the previous real state until it is read back.
        if(watching)row.assertIsOn()else row.assertIsOff()
        compose.runOnIdle{current.value=current.value.copy(batteryUnrestricted=!watching)}
        if(watching)row.assertIsOff()else row.assertIsOn()
    }
    @Test fun unknownBatteryStateCannotPretendToToggleButCanOpenSettings(){
        var requested:Boolean?=null
        controller.get().setContent{BlueDotApp(model(page=Page.SETTINGS).copy(batteryUnrestricted=null),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},openBattery={requested=it})}
        compose.onNode(isToggleable() and hasText(BatteryOptimization.TITLE)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("배터리 설정 상태를 확인할 수 없어요. 설정 열기").performScrollTo().performClick()
        org.junit.Assert.assertEquals(false,requested)
    }
    @Test fun rejectedGroupsAreListedWithReasonsUntilConfirmed(){
        controller.get().setContent { BlueDotApp(model(page=Page.PICK).copy(rejectedGroupList=listOf(RejectedGroup("삼성 계정",6,"묶음 앱끼리 표시 설정이 서로 달라서 바꾸지 않았어요."))),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}) }
        compose.waitForIdle()
        compose.onNodeWithText("선택하지 않은 앱 묶음").assertExists();compose.onNodeWithText("삼성 계정 외 5개 앱").assertExists()
        compose.onNodeWithText("묶음 앱끼리 표시 설정이 서로 달라서 바꾸지 않았어요.").assertExists();compose.onNodeWithText("확인").assertExists()
    }
    @Test fun largeGroupAsksBeforeSelecting(){
        controller.get().setContent { BlueDotApp(model(page=Page.PICK).copy(bigGroups=listOf(BigGroup("디바이스 찾기",(1..93).map{"demo.sys$it"},true))),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}) }
        compose.waitForIdle()
        compose.onNodeWithText("큰 앱 묶음을 함께 선택할까요?").assertExists();compose.onNodeWithText("디바이스 찾기 외 92개 앱").assertExists()
        compose.onNodeWithText("Android 시스템 앱 포함").assertExists();compose.onNodeWithText("함께 선택").assertExists();compose.onNodeWithText("선택 안 함").assertExists()
    }
    @Test fun updateQuestionIsAskedWithOffAsTheSafeAnswer(){
        var answer:Boolean?=null
        controller.get().setContent{BlueDotApp(model(applied=true).copy(updateOffer=true),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},updateOfferAnswer={answer=it})}
        compose.onNodeWithText("새 버전이 나오면 알려드릴까요?").assertExists()
        compose.onNodeWithText("끄면 bluedotOFF는 인터넷을 쓰지 않아요",substring=true).assertExists()
        compose.onNodeWithText("끄기").performClick();org.junit.Assert.assertEquals(false,answer)
    }
    @Test fun updateQuestionWaitsForTheNotificationQuestion(){
        controller.get().setContent{BlueDotApp(model(applied=true).copy(updateOffer=true,notificationOffer=true),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("새 버전이 나오면 알려드릴까요?").assertDoesNotExist()
    }
    @Test fun newVersionCardOpensThePageOrSkips(){
        var opened:String?=null;var skipped:String?=null
        controller.get().setContent{BlueDotApp(model(applied=true).copy(updateCard="9.9.9"),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},openUpdate={opened=it},skipUpdate={skipped=it})}
        compose.onNodeWithText("새 버전 받기").assertExists()
        compose.onNodeWithText("bluedotOFF 9.9.9이 나왔어요. GitHub 출시 페이지에서 받을 수 있어요.").assertExists()
        compose.onNodeWithText("출시 페이지 열기").performClick();org.junit.Assert.assertNull(opened)
        compose.onNodeWithText("업데이트 전에 확인해 주세요").assertExists()
        compose.onNodeWithText("GitHub에서 보기").performClick();org.junit.Assert.assertEquals("9.9.9",opened)
        compose.onNodeWithText("이 버전 건너뛰기").performClick();org.junit.Assert.assertEquals("9.9.9",skipped)
    }
    @Test fun updateSwitchIsOffByDefaultAndShowsVersionsWhenOn(){
        var changed:Boolean?=null;var checked=false;var opened:String?=null
        val current=androidx.compose.runtime.mutableStateOf(model(page=Page.SETTINGS))
        controller.get().setContent{BlueDotApp(current.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},updateCheckChanged={changed=it},checkUpdateNow={checked=true},openUpdate={opened=it})}
        val row=compose.onNode(isToggleable() and hasText("업데이트 확인")).performScrollTo()
        row.assertIsOff();compose.onNodeWithContentDescription("지금 확인").assertDoesNotExist()
        row.performClick();org.junit.Assert.assertEquals(true,changed)
        compose.runOnIdle{current.value=current.value.copy(updateCheck=true)}
        compose.onNodeWithText("GitHub 공개 버전은 아직 확인 전").assertExists()
        // The refresh icon next to the title checks now; it does not flip the switch around it.
        changed=null;compose.onNodeWithContentDescription("지금 확인").performScrollTo().performClick();assertTrue(checked);org.junit.Assert.assertNull(changed)
        compose.onNodeWithText("지금 확인").assertDoesNotExist()
        compose.onNodeWithText("출시 페이지 열기").assertDoesNotExist()
        compose.runOnIdle{current.value=current.value.copy(latestVersion="9.9.9",updateStatus="새 버전 9.9.9이 있어요.")}
        compose.onNodeWithText("GitHub 공개 버전 9.9.9").assertExists()
        compose.onNodeWithText("새 버전 9.9.9이 있어요.").assertExists()
        compose.onNodeWithText("출시 페이지 열기").performScrollTo().performClick();org.junit.Assert.assertNull(opened)
        compose.onNodeWithText("업데이트 전에 확인해 주세요").assertExists()
        compose.onNodeWithText("GitHub에서 보기").performClick();org.junit.Assert.assertEquals("9.9.9",opened)
        compose.runOnIdle{current.value=current.value.copy(updateChecking=true)}
        compose.onNodeWithContentDescription("지금 확인").assertIsNotEnabled()
    }
    @Test fun homeShowsLastCheckAndRefreshWithoutTakingOverTheScreen(){
        val base=model(applied=true).copy(lastCheckedAt=System.currentTimeMillis()-3*60_000L)
        render("90-home-last-checked",base)
        compose.onNodeWithText("마지막 전체 확인").assertExists()
        compose.onNodeWithText("3분 전",substring=true).assertExists();compose.onNodeWithContentDescription("다시 확인").assertExists()
        // A recheck for a set-up user keeps Home and shows a small progress line instead of the setup-style screen.
        render("90-home-rechecking",base.copy(rechecking=true,scanProgress=ScanProgress(12,40)))
        compose.onNodeWithText("앱 상태 확인 중").assertExists();compose.onNodeWithText(" · 12 / 40").assertExists();compose.onNodeWithText("앱 추가").assertExists()
    }
    /** Owner 2026-10-22: a check must not push Home down. The line keeps its place and height, the count keeps its
     *  width (9 -> 10 of 100), a check that ends within 0.3 s shows nothing, and settings pages get a bar that takes no space. */
    @Test fun checkingKeepsEveryRowInPlace(){
        val base=model(applied=true).copy(lastCheckedAt=System.currentTimeMillis()-3*60_000L)
        val current=androidx.compose.runtime.mutableStateOf(base)
        controller.get().setContent{BlueDotApp(current.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        fun top(text:String)=compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
        val before=top("앱 추가")
        compose.mainClock.autoAdvance=false
        // The effect resumes through the paused Robolectric main looper: let it run after each frame.
        fun step(ms:Long){repeat((ms/16).toInt()){compose.mainClock.advanceTimeByFrame();org.robolectric.shadows.ShadowLooper.idleMainLooper()}}
        compose.runOnIdle{current.value=base.copy(rechecking=true,scanProgress=ScanProgress(9,100))}
        step(200);compose.onNodeWithText("앱 상태 확인 중").assertDoesNotExist()
        step(200);compose.onNodeWithText("앱 상태 확인 중").assertExists()
        org.junit.Assert.assertEquals(before,top("앱 추가"),0.5f)
        val nine=compose.onNodeWithText(" · \u2007\u20079 / 100").fetchSemanticsNode().boundsInRoot.width
        compose.runOnIdle{current.value=current.value.copy(scanProgress=ScanProgress(10,100))};compose.mainClock.advanceTimeBy(50)
        org.junit.Assert.assertEquals(nine,compose.onNodeWithText(" · \u200710 / 100").fetchSemanticsNode().boundsInRoot.width,0.5f)
        compose.runOnIdle{current.value=base.copy(rechecking=false,lastCheckedAt=System.currentTimeMillis())};compose.mainClock.advanceTimeBy(50)
        compose.onNodeWithText("방금 전",substring=true).assertExists();org.junit.Assert.assertEquals(before,top("앱 추가"),0.5f)
        compose.mainClock.autoAdvance=true
        val settings=model(page=Page.SETTINGS)
        current.value=settings;val title=top("선택할 수 있는 앱")
        current.value=settings.copy(rechecking=true);compose.mainClock.advanceTimeBy(400)
        org.junit.Assert.assertEquals(title,top("선택할 수 있는 앱"),0.5f);compose.onNodeWithText("앱 상태 확인 중…").assertDoesNotExist()
    }
    /** Largest text on a narrow screen, Korean and English: the count stays whole and on screen, and the page does not move. */
    @Test @Config(qualifiers="ko-rKR-w320dp-h780dp-xxhdpi",fontScale=2.0f) fun checkingCountFitsLargestTextKorean()=checkingCountFits("ko")
    @Test @Config(qualifiers="en-rUS-w320dp-h780dp-night-xxhdpi",fontScale=2.0f) fun checkingCountFitsLargestTextEnglish()=checkingCountFits("en")
    private fun checkingCountFits(name:String){
        val base=model(applied=true).copy(lastCheckedAt=System.currentTimeMillis()-3*60_000L)
        val current=androidx.compose.runtime.mutableStateOf(base)
        controller.get().setContent{BlueDotApp(current.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        val add=if(name=="en")"Add apps" else "앱 추가"
        fun top()=compose.onNodeWithText(add).fetchSemanticsNode().boundsInRoot.top
        val before=top()
        current.value=base.copy(rechecking=true,scanProgress=ScanProgress(291,780));compose.waitForIdle()
        val count=compose.onNodeWithText("291 / 780",substring=true).assertIsDisplayed().fetchSemanticsNode()
        val width=compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        assertTrue("$name count cut off",count.boundsInRoot.right<=width+0.5f)
        // No cut label such as "앱 상태…": a short word, or none beside the count (DeepSeek review 2026-10-22).
        compose.onAllNodes(hasText(if(name=="en")"Checking" else "확인 중",substring=true) and !hasText("291",substring=true)).fetchSemanticsNodes().forEach{label->
            val layout=mutableListOf<androidx.compose.ui.text.TextLayoutResult>();label.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(layout)
            assertFalse("$name label cut off · ${layout.single().layoutInput.text.text} ${layout.single().size} ${label.boundsInRoot}",layout.single().hasVisualOverflow)
        }
        org.junit.Assert.assertEquals(before,top(),0.5f)
        render("98-checking-$name-x2",current.value)
    }
    /** Owner 2026-10-22: with USB debugging off the watch switch explains first and stays off; only "켜러 가기" leaves. */
    @Test fun watchSwitchWithUsbOffExplainsFirstAndStaysOff(){
        val changes=mutableListOf<Boolean>();var went=0
        controller.get().setContent{BlueDotApp(model(page=Page.SETTINGS).copy(usbDebugging=false,watchAcknowledged=true),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},backgroundWatchChanged={changes+=it},watchAfterUsb={went++})}
        val row=compose.onNode(isToggleable() and hasText("백그라운드 감시")).performScrollTo()
        row.performClick();compose.onNodeWithText("USB 디버깅이 필요해요").assertIsDisplayed();row.assertIsOff()
        compose.onNodeWithText("취소").performClick();org.junit.Assert.assertEquals(0,went)
        row.performClick();compose.onNodeWithText("USB 디버깅 켜러 가기").performClick()
        org.junit.Assert.assertEquals(1,went);assertTrue(changes.isEmpty());row.assertIsOff()
    }
    /** Owner 2026-10-22: a check without the watch says it is connecting first, and a failed check says so afterwards. */
    @Test fun wirelessCheckSaysConnectingAndAFailedCheckIsShown(){
        val base=model(applied=true).copy(lastCheckedAt=System.currentTimeMillis()-3*60_000L)
        val current=androidx.compose.runtime.mutableStateOf(base)
        controller.get().setContent{BlueDotApp(current.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        current.value=base.copy(rechecking=true,wirelessConnecting=true);compose.waitForIdle()
        compose.onNodeWithText("무선 디버깅에 연결하는 중…").assertIsDisplayed()
        current.value=base.copy(rechecking=true,wirelessConnecting=false,scanProgress=ScanProgress(12,260));compose.waitForIdle()
        compose.onNodeWithText("무선 디버깅에 연결하는 중…").assertDoesNotExist();compose.onNodeWithText("앱 상태 확인 중").assertIsDisplayed()
        current.value=base.copy(lastCheckFailed=true);compose.waitForIdle()
        compose.onNodeWithText("3분 전",substring=true).assertIsDisplayed()
        compose.onNodeWithText("최근 확인 실패").assertIsDisplayed()
        current.value=base.copy(lastCheckedAt=0L,lastCheckFailed=true);compose.waitForIdle()
        compose.onNodeWithText("최근 확인 실패").assertIsDisplayed()
    }
    /** App review 2026-10-22: picking apps is the main restore choice, restoring all still asks, and "취소" only closes. */
    @Test fun restoreMenuPicksFirstAndCanBeCancelled(){
        var editing=0
        controller.get().setContent{BlueDotApp(model(applied=true).copy(connected=true),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},editHome={editing++})}
        compose.onNodeWithText("앱 복원").assertIsDisplayed().performClick()
        compose.onNodeWithText("취소").performClick();compose.onNodeWithText("골라서 복원").assertDoesNotExist();org.junit.Assert.assertEquals(0,editing)
        compose.onNodeWithText("앱 복원").performClick();compose.onNodeWithText("골라서 복원").performClick();org.junit.Assert.assertEquals(1,editing)
        compose.onNodeWithText("앱 복원").performClick();compose.onNodeWithText("모두 복원").performClick()
        compose.onNodeWithText("모두 복원",substring=true).assertExists()
    }
    /** Detail and Help have a visible way back (app review 2026-10-22). */
    @Test fun detailAndHelpHaveABackLink(){
        val pages=mutableListOf<Page>()
        val m=model(applied=true,page=Page.DETAIL).let{it.copy(selected=it.entries.single().identity.packageName,detailBack=Page.HOME)}
        controller.get().setContent{BlueDotApp(m,{pages+=it},{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("뒤로").performClick();org.junit.Assert.assertEquals(listOf(Page.HOME),pages)
        controller.get().setContent{BlueDotApp(model(applied=true,page=Page.HELP).copy(pageBack=Page.SETTINGS),{pages+=it},{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("뒤로").performClick();org.junit.Assert.assertEquals(Page.SETTINGS,pages.last())
    }
    /** Help puts common problems first for a set-up user and the connection steps first while setting up. */
    @Test fun helpOrderFollowsSetupState(){
        // Unclipped position: the lower group is below the screen.
        fun top(t:String)=compose.onNodeWithText(t).fetchSemanticsNode().positionInRoot.y
        controller.get().setContent{BlueDotApp(model(applied=true,page=Page.HELP),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        assertTrue(top("자주 겪는 문제")<top("처음 연결하는 순서"))
        controller.get().setContent{BlueDotApp(model(gate=Gate.NOT_RUNNING,page=Page.HELP),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        assertTrue(top("처음 연결하는 순서")<top("자주 겪는 문제"))
    }
    /** Registered list scroll bar: a tap near its bottom moves the list to the end (owner 2026-10-22). */
    @Test fun registeredListScrollbarMovesTheList(){
        val base=model(applied=true);val e=base.entries.single()
        val many=(0 until 40).map{i->e.copy(identity=e.identity.copy(packageName="demo.app$i"),label="데모 $i")}
        controller.get().setContent{BlueDotApp(base.copy(entries=many),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("총 40개 앱 등록").performScrollTo()
        compose.onNodeWithText("데모 39").assertDoesNotExist()
        val total=compose.onNodeWithText("총 40개 앱 등록").fetchSemanticsNode().boundsInRoot
        val dp=controller.get().resources.displayMetrics.density
        // The bar runs along the list box's right edge (page gutter 24 dp); its bottom end is just above the "총 …개" line.
        compose.onRoot().performTouchInput{click(androidx.compose.ui.geometry.Offset(width-(24+10)*dp,total.top-24*dp))}
        // The scroll runs in a coroutine on the paused Robolectric main looper.
        org.robolectric.shadows.ShadowLooper.idleMainLooper();compose.waitForIdle()
        compose.onNodeWithText("데모 39").assertExists()
        // Codex review 2026-10-22: the bar's end is the list's real end, not a partly shown last row.
        val list=compose.onNode(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.ScrollToIndex)).fetchSemanticsNode()
        val range=list.config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("scrollable after the bar's end: ${range.value()} / ${range.maxValue()}",range.value()>=range.maxValue())
    }
    /** Largest text, narrow screen: the Add-apps choices wrap instead of being cut off. */
    @Test @Config(qualifiers="ko-rKR-w320dp-h780dp-xxhdpi",fontScale=2.0f) fun addAppsFilterChipsWrapInsteadOfBeingCut(){
        val width=controller.get().resources.displayMetrics.widthPixels.toFloat()
        // History keeps one sliding row (owner 2026-10-22).
        for((page,labels) in listOf(Page.PICK to AppFilter.entries.map{it.label})){
            controller.get().setContent{BlueDotApp(history(applied=true).copy(page=page),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
            for(l in labels){val b=compose.onNode(hasText(l) and hasClickAction()).fetchSemanticsNode().boundsInRoot;assertTrue("$l cut",b.left>=0f&&b.right<=width+0.5f)}
        }
    }
    /** The saved recent-location card shows until this run reads the history; a read with no recent app hides it. */
    @Test fun savedRecentCardIsDisplayOnlyAndClearedByAnEmptyRead(){
        val saved=SavedRecent("com.example.map","Map",System.currentTimeMillis()-5*60_000L)
        render("97-saved-recent",model(applied=true).copy(savedRecent=saved))
        compose.onNodeWithText("Map").assertExists();compose.onNodeWithText("5분 전 위치 사용 · 마지막 확인 기준").assertExists()
        compose.onNodeWithText("숨기기").assertDoesNotExist()
        render("97-saved-recent-read",model(applied=true).copy(savedRecent=saved,historyAvailable=true,discovered=listOf(app.bluedotoff.core.DiscoveredApp("com.example.other","Other",10500))))
        compose.onNodeWithText("Map").assertDoesNotExist()
    }
    /** The card opens History; its "숨기기" only hides and does not also open History (owner + Codex 2026-10-22). */
    @Test fun recentCardOpensHistoryAndHideOnlyHides(){
        val time=System.currentTimeMillis()-3*60_000L
        val app=app.bluedotoff.core.DiscoveredApp("com.example.map","Map",10500,launcher=true,access=LocationAccess(fine=time))
        val m=model(applied=true).copy(historyAvailable=true,discovered=listOf(app),connected=true)
        val pages=mutableListOf<Page>();val hidden=mutableListOf<String>()
        controller.get().setContent{BlueDotApp(m,{pages+=it},{},{hidden+=it},{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("3분 전 위치 사용").assertExists()
        compose.onNodeWithText("숨기기").performClick()
        org.junit.Assert.assertEquals(listOf("com.example.map"),hidden);org.junit.Assert.assertTrue(pages.isEmpty())
        compose.onNodeWithText("Map").performClick()
        org.junit.Assert.assertEquals(listOf(Page.HISTORY),pages);org.junit.Assert.assertEquals(1,hidden.size)
        render("97-recent-hide",m)
    }
    /** The compact history row must leave room for both the translated age and the separate action. */
    @Test @Config(qualifiers="de-rDE-w360dp-h780dp-xxhdpi",fontScale=1.3f) fun germanRecentAppAndHideRemainSeparate(){
        val app=app.bluedotoff.core.DiscoveredApp("com.example.map","Map",10500,launcher=true,access=LocationAccess(fine=System.currentTimeMillis()-60_000L))
        render("97-recent-de-large",model(applied=true).copy(historyAvailable=true,discovered=listOf(app),connected=true))
        val history=compose.onNodeWithText("Map").assertHasClickAction().fetchSemanticsNode().boundsInRoot
        val hide=compose.onNodeWithText(UiText.text(controller.get(),"숨기기")).assertHasClickAction().fetchSemanticsNode().boundsInRoot
        assertTrue("$history / $hide",!history.overlaps(hide))
        val age=compose.onNodeWithText("Standort",substring=true,useUnmergedTree=true).fetchSemanticsNode()
        val layout=mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        age.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(layout)
        val result=layout.single()
        assertTrue(result.lineCount in 1..2 && result.multiParagraph.height<=result.size.height+1)
        for(line in 0 until result.lineCount){
            assertFalse(result.isLineEllipsized(line))
            assertTrue(result.getLineRight(line)-result.getLineLeft(line)<=result.size.width+1f)
        }
    }
    @Test fun failedBatchShowsTheSameErrorOnCardAndSnackbar(){
        // Screenshot for the owner: a partly failed apply shows its error on the result card and as a snackbar.
        val base=model(applied=true);val error="화면을 떠나서 남은 앱은 바꾸지 않았어요. 이미 끝난 적용과 등록 기록은 그대로예요."
        val results=listOf(BatchResult("demo.weather",base.entries.single()),BatchResult("demo.other",error=error))
        render("91-duplicate-error",base.copy(completion=BatchOutcome(true,results,base.entries,emptyList(),error=error),notice=error))
    }
    @Test fun interruptedBatchKeepsTopSummaryWithoutRepeatedAppErrorLists(){
        val base=model(applied=true)
        val error="화면을 떠나서 남은 앱은 바꾸지 않았어요. 이미 끝난 적용과 등록 기록은 그대로예요."
        val results=listOf(BatchResult("demo.weather",base.entries.single()),BatchResult("demo.other",error="앞선 작업의 복원이나 연결을 먼저 확인해야 해서 바꾸지 않았어요."))
        val outcome=BatchOutcome(true,results,base.entries,emptyList(),error=error)
        for(page in listOf(Page.HOME,Page.PICK,Page.HISTORY,Page.REAPPLY)){
            render("26-interrupted-${page.name.lowercase()}",base.copy(page=page,batchResults=results,completion=outcome))
            compose.onNodeWithText(outcome.summary()).assertExists()
            compose.onNodeWithText(error).assertExists()
            compose.onNodeWithText("demo.other: 앞선 작업의 복원이나 연결을 먼저 확인해야 해서 바꾸지 않았어요.").assertDoesNotExist()
        }
    }
    @Test fun applyingExplainsIndicatorMayReturnButRestoreKeepsItsOwnInstructions(){
        val hint="일부 앱은 Android가 파란 위치 표시를 다시 켤 수 있어요. 적용 직후에도 풀릴 수 있으니, 필요하면 홈에서 다시 적용해주세요."
        render("26-apply-note",model().copy(busy=true,progress=BatchProgress(1,3,BatchPhase.CHECKING)))
        compose.onNodeWithText(hint).assertExists()
        render("26-restore-note",model(applied=true).copy(busy=true,operationHide=false,progress=BatchProgress(1,3,BatchPhase.CHECKING)))
        compose.onNodeWithText(hint).assertDoesNotExist()
    }
    @Test fun homeCountOpensOnlyNeededAppsAndExplicitActionUsesOnlyThoseTargets(){
        val base=model(applied=true).entries.single()
        val needed=base.copy(identity=base.identity.copy(packageName="demo.needs"),label="재적용 대상",state=TargetState.NEEDS_REAPPLY_POLICY)
        var called:List<String>?=null;var allCalled=false
        val m=model(applied=true).copy(entries=listOf(base,needed),freshPackages=setOf(base.identity.packageName,needed.identity.packageName))
        controller.get().setContent{BlueDotApp(m,{}, {}, {}, {}, {allCalled=true}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},reapplyNeeded={called=it})}
        compose.onNodeWithText("다시 적용할 앱 1개").performClick()
        compose.onNodeWithText("재적용이 필요한 앱").assertExists()
        compose.onNode(hasText("재적용 대상") and hasAnyAncestor(isDialog())).assertExists()
        compose.onNode(hasText("날씨") and hasAnyAncestor(isDialog())).assertDoesNotExist()
        captureDialog("25-reapply-needed")
        org.junit.Assert.assertNull(called);org.junit.Assert.assertFalse(allCalled)
        compose.onNode(hasText("1개 앱 재적용") and hasAnyAncestor(isDialog())).performClick()
        org.junit.Assert.assertEquals(listOf("demo.needs"),called)
        org.junit.Assert.assertFalse(allCalled)
        compose.onNodeWithText("재적용이 필요한 앱").assertDoesNotExist()
    }
    @Test fun reapplyDialogShowsSharedPeersAndCancelDoesNotApply(){
        val base=model(applied=true).entries.single();val identities=sharedMembers().map{it.identity}
        val entries=identities.mapIndexed{i,id->base.copy(identity=id,label=if(i==0)"전화" else "114 서비스",groupIdentities=identities,state=if(i==0)TargetState.NEEDS_REAPPLY_UPDATE else TargetState.APPLIED)}
        val m=model(applied=true).copy(entries=listOf(base)+entries,freshPackages=(listOf(base)+entries).map{it.identity.packageName}.toSet())
        var called=false
        controller.get().setContent{BlueDotApp(m,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},reapplyNeeded={called=true})}
        compose.onNodeWithText("다시 적용할 앱 1개").performClick()
        compose.onNode(hasText("전화") and hasAnyAncestor(isDialog())).assertExists();compose.onNode(hasText("114 서비스") and hasAnyAncestor(isDialog())).assertExists()
        compose.onNode(hasText("날씨") and hasAnyAncestor(isDialog())).assertDoesNotExist()
        compose.onNodeWithText("2개 앱 재적용").assertExists()
        compose.onNodeWithText("위치 표시 설정을 공유하는 앱은 묶음 전체를 함께 재적용해요.").assertExists()
        compose.onNodeWithText("취소").performClick();org.junit.Assert.assertFalse(called)
    }
    @Test @Config(qualifiers="en-rUS-w412dp-h915dp-night-xxhdpi") fun offlineReapplyDialogUsesConnectionActionAndSimpleEnglish(){
        var opened=false;var applied=false
        val m=model().copy(connected=false,automaticReady=false)
        controller.get().setContent{BlueDotApp(m,{}, {}, {}, {}, {}, {}, {opened=true}, {}, {}, {}, {}, {}, {}, {}, {},reapplyNeeded={applied=true})}
        compose.onNodeWithText("Apps to reapply: 1").assertDoesNotExist()
        compose.onNodeWithText("Apps to recheck · 1").performClick()
        compose.onNodeWithText("Apps that need reapplying").assertExists()
        captureDialog("25-reapply-offline-en")
        compose.onNode(hasText("Reapply to 1 app") and hasAnyAncestor(isDialog())).assertDoesNotExist()
        compose.onNode(hasText(UiText.text(controller.get(),"연결 설정 열기")) and hasAnyAncestor(isDialog())).performClick()
        org.junit.Assert.assertTrue(opened);org.junit.Assert.assertFalse(applied)
    }
    @Test fun reapplyPageShowsNeededAppsAboveAlreadyAppliedApps(){
        val base=model(applied=true).entries.single()
        val needed=base.copy(identity=base.identity.copy(packageName="demo.needs"),label="다시 적용할 앱",state=TargetState.NEEDS_REAPPLY_BOOT)
        render("25-reapply-order",model(page=Page.REAPPLY,applied=true).copy(entries=listOf(base,needed)))
        val first=compose.onNodeWithText("다시 적용할 앱").fetchSemanticsNode().boundsInRoot
        val applied=compose.onNodeWithText("날씨").fetchSemanticsNode().boundsInRoot
        assertTrue(first.bottom<=applied.top)
    }
    @Test fun finalPhaseShowsActualAppProgressAndClosingIsNotSuccess(){
        render("84-final-scan-progress",model(gate=Gate.CHECKING).copy(scopeResolved=true,scanProgress=ScanProgress(389,778)))
        compose.onNodeWithText("앱 선택   3 / 3").assertExists()
        compose.onNodeWithText("389 / 778개 앱 확인 · 50%").assertExists()
        render("84-final-scan-closing",model(gate=Gate.CHECKING).copy(scopeResolved=true,scanProgress=ScanProgress(778,778)))
        compose.onNodeWithText("778개 앱 확인 완료 · 마무리 중…").assertExists()
        compose.onNodeWithText("앱 확인을 마쳤어요. 기록과 연결 종료를 확인하고 있어요.").assertExists()
        compose.onNodeWithText("준비 완료").assertDoesNotExist()
    }
    @Test fun readOnlyScopePreviewKeepsHomeVisibleWithoutApplyAnimation(){
        render("84-scope-home",model(applied=true).copy(busy=true,scopePreview=true))
        compose.onNodeWithText("등록한 앱 · 1개").assertExists()
        compose.onNodeWithText("적용하고 안전하게 확인하고 있어요").assertDoesNotExist()
        compose.onNodeWithText("복원하고 안전하게 확인하고 있어요").assertDoesNotExist()
    }
    @Test fun restoreAllUsesCountedSharedStyleConfirmationAndExplicitAction(){
        // Restore moved from Settings to the Home "앱 복원" button.
        render("84-restore-settings",model(applied=true))
        compose.onNodeWithText("앱 복원").assertIsDisplayed().performClick()
        compose.onNodeWithText("골라서 복원").assertExists()
        compose.onNodeWithText("모두 복원").performClick()
        compose.onNodeWithText("등록한 1개 앱을 원래 표시 상태로 복원할까요?").assertExists()
        compose.waitForIdle()
        val view=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog().window).decorView
        val bmp=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        compose.runOnIdle{view.draw(Canvas(bmp))}
        File(checkNotNull(System.getProperty("screenshotDir")),"84-restore-all.png").outputStream().use{bmp.compress(Bitmap.CompressFormat.PNG,100,it)}
        bmp.recycle()
        compose.onNodeWithText("취소").performClick()
        compose.onNodeWithText("등록한 1개 앱을 원래 표시 상태로 복원할까요?").assertDoesNotExist()
    }
    @Test fun homeSeparatesReapplyAndUnknownFromVerifiedApps(){
        val base=model(applied=true).entries.single()
        val entries=(0 until 3).map{base.copy(identity=base.identity.copy(packageName="demo.app$it"),label="앱 $it")}
        render("83-home-attention",model(applied=true).copy(entries=listOf(entries[0],entries[1].copy(state=TargetState.NEEDS_REAPPLY_POLICY),entries[2].copy(state=TargetState.SHIZUKU_REQUIRED))))
        compose.onNodeWithText("앱 1개를 확인해 주세요").assertExists()
        compose.onNodeWithText("마지막 확인 때 1개 숨김").assertExists()
        compose.onNodeWithText("다시 확인할 앱 1개").assertExists()
        compose.onNodeWithText("다시 적용할 앱 1개").assertDoesNotExist()
        compose.onNodeWithText("직접 확인할 앱 1개").assertExists()
    }
    private fun p3Entries():Map<String,List<Entry>>{
        val base=model(applied=true).entries.single()
        val reapply=base.copy(identity=base.identity.copy(packageName="demo.re"),label="재적용앱",state=TargetState.NEEDS_REAPPLY_POLICY)
        val check=base.copy(identity=base.identity.copy(packageName="demo.ck"),label="확인앱",state=TargetState.SHIZUKU_REQUIRED)
        return mapOf("reapply" to listOf(base,reapply),"check" to listOf(base,check),"both" to listOf(base,reapply,check),"none" to listOf(base))
    }
    /** P-3: each Home attention row shows alone or together in the same style; with neither, no row is left. */
    @Test fun homeAttentionRowsForEveryCombination(){
        for((name,entries) in p3Entries()){
            render("95-home-p3-$name",model(applied=true).copy(entries=entries,freshPackages=entries.map{it.identity.packageName}.toSet()))
            val reapply=name=="reapply"||name=="both";val check=name=="check"||name=="both"
            if(reapply){compose.onNodeWithText("다시 적용할 앱 1개").assertExists();compose.onNodeWithText("재적용").assertExists()}
            else compose.onNodeWithText("다시 적용할 앱",substring=true).assertDoesNotExist()
            if(check){compose.onNodeWithText("직접 확인할 앱 1개").assertExists();compose.onNodeWithText("이유 보기").assertExists()}
            else compose.onNodeWithText("직접 확인할 앱",substring=true).assertDoesNotExist()
        }
    }
    /** P-3: the links only open the existing dialogs; nothing is applied by the tap itself. */
    @Test fun homeAttentionLinksOnlyOpenDialogs(){
        var acted=false
        val entries=p3Entries().getValue("both")
        val m=model(applied=true).copy(entries=entries,freshPackages=entries.map{it.identity.packageName}.toSet())
        controller.get().setContent{BlueDotApp(m,{}, {acted=true}, {acted=true}, {acted=true}, {acted=true}, {acted=true}, {}, {}, {}, {}, {}, {}, {}, {}, {},reapplyNeeded={acted=true})}
        compose.onNodeWithText("재적용").performClick()
        compose.onNodeWithText("재적용이 필요한 앱").assertExists()
        compose.onNode(hasText("취소") and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText("이유 보기").performClick()
        compose.onNodeWithText("상태 확인이 필요한 앱").assertExists()
        org.junit.Assert.assertFalse(acted)
    }
    @Test @Config(qualifiers="de-rDE-w360dp-h780dp-xxhdpi",fontScale=1.3f) fun homeAttentionRowsGermanLargeNarrow(){
        val entries=p3Entries().getValue("both")
        render("95-home-p3-both-de-large",model(applied=true).copy(entries=entries,freshPackages=entries.map{it.identity.packageName}.toSet()))
        compose.onNodeWithText("Apps zum erneuten Anwenden: 1").assertExists();compose.onNodeWithText("Grund ansehen").assertExists()
    }
    @Test @Config(qualifiers="en-rUS-w360dp-h780dp-xxhdpi",fontScale=2.0f) fun homeAttentionRowsEnglishLargestText(){
        render("95-home-p3-both-en-x2",model(applied=true).copy(entries=p3Entries().getValue("both")))
        compose.onNodeWithText("Apps to check yourself: 1").assertExists();compose.onNodeWithText("See why").assertExists()
    }
    /** Picker: an already applied app shows "숨김 적용됨" with a plain check mark, never a checked box next to "0개 선택됨". */
    @Test fun appliedAppInPickerIsNotShownAsASelection(){
        val applied=DiscoveredApp("demo.weather","날씨",10792,launcher=true,hasLocationDeclaration=true,indicator=IndicatorAssessment(IndicatorEligibility.STRONG_CANDIDATE))
        val other=DiscoveredApp("demo.map","지도",10793,launcher=true,hasLocationDeclaration=true,indicator=IndicatorAssessment(IndicatorEligibility.STRONG_CANDIDATE))
        val m=model(applied=true,page=Page.PICK).copy(discovered=listOf(applied,other),historyAvailable=true)
        render("92-picker-applied-check",m)
        compose.onNodeWithText("0개 선택됨").assertExists();compose.onNodeWithText("숨김 적용됨").assertExists()
        compose.onAllNodes(isToggleable() and isOn()).assertCountEquals(0)
    }
    /** Home: "상태 확인 필요" lists exactly those apps, and a row opens that app. */
    @Test fun checkNeededCountOpensTheAppsBehindIt(){
        var opened:String?=null
        val base=model(applied=true).entries.single()
        val failed=base.copy(identity=base.identity.copy(packageName="demo.map"),label="지도",state=TargetState.FAILED_SAFE,error="확인 실패")
        val reapply=base.copy(identity=base.identity.copy(packageName="demo.bus"),label="버스",state=TargetState.NEEDS_REAPPLY_POLICY)
        controller.get().setContent{BlueDotApp(model(applied=true).copy(entries=listOf(base,failed,reapply)),{}, {pkg->opened=pkg}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("직접 확인할 앱 1개").performClick()
        compose.onNodeWithText("상태 확인이 필요한 앱").assertExists()
        compose.onNode(hasText("확인 실패") and hasAnyAncestor(isDialog())).assertExists()
        compose.onNode(hasText("버스") and hasAnyAncestor(isDialog())).assertDoesNotExist()
        compose.onNode(hasText("지도") and hasAnyAncestor(isDialog())).performClick()
        compose.waitForIdle();org.junit.Assert.assertEquals("demo.map",opened)
    }
    /** Owner (1.1.2): no watch state line in Settings; Home's card and the notification report a stopped watch. */
    @Test fun watchStateIsOnHomeNotInSettings(){
        val current=androidx.compose.runtime.mutableStateOf(model(page=Page.SETTINGS).copy(backgroundWatch=true,usbDebugging=true,watchRunning=false))
        controller.get().setContent{BlueDotApp(current.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("백그라운드 감시").performScrollTo().assertExists()
        compose.onNodeWithText("멈춤").assertDoesNotExist();compose.onNodeWithText("감시 중").assertDoesNotExist()
        compose.onNodeWithText("다시 켜려면 Wi-Fi에 연결해 무선 디버깅을 켠 뒤 bluedotOFF를 열어주세요.").assertDoesNotExist()
        compose.runOnIdle{current.value=current.value.copy(page=Page.HOME)}
        compose.onNodeWithText("백그라운드 감시가 멈춰 있어요").assertExists()
        compose.onNodeWithText("다시 켜려면 Wi-Fi에 연결해 무선 디버깅을 켠 뒤 bluedotOFF를 열어주세요.").assertExists()
        compose.runOnIdle{current.value=current.value.copy(watchRunning=true)}
        compose.onNodeWithText("백그라운드 감시가 멈춰 있어요").assertDoesNotExist()
    }
    @Test fun stoppedWatchExplainsBlockedNoticeAndClearsExplanationAfterRecovery(){
        val activity=controller.get()
        val app=activity.application
        BackgroundWatch.set(app,true)
        shadowOf(app).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        WatchNotification.stopped(app,WatchNotification.Reason.STOPPED)
        activity.setContent{BlueDotApp(model(applied=true).copy(backgroundWatch=true,usbDebugging=true,watchRunning=false),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        val hint="감시가 멈췄을 때 알림을 보내지 못했어요."
        compose.onNodeWithText(hint).assertExists()
        compose.runOnIdle{BackgroundWatch.running(app)}
        compose.onNodeWithText(hint).assertDoesNotExist()
    }
    @Test fun homeUpdatesWhenWatchContactBecomesUnconfirmedAndRecovers(){
        val prefs=controller.get().getSharedPreferences("ui-state",0)
        prefs.edit().remove("watchStopNotified").commit()
        controller.get().setContent{BlueDotApp(model(applied=true).copy(backgroundWatch=true,usbDebugging=true,watchRunning=false),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("백그라운드 감시가 멈춰 있어요").assertExists()
        compose.runOnIdle{prefs.edit().putBoolean("watchRunning",true).commit()}
        compose.onNodeWithText("백그라운드 감시 연결을 확인하지 못했어요").assertExists()
        compose.onNodeWithText("감시를 다시 켜지 못했어요.").assertDoesNotExist()
        compose.runOnIdle{prefs.edit().putBoolean("watchRunning",false).putString("watchStopNotified","CONTACT_UNCONFIRMED").commit()}
        compose.onNodeWithText("백그라운드 감시 연결을 확인하지 못했어요").assertExists()
        compose.onNodeWithText("백그라운드 감시가 멈춰 있어요").assertDoesNotExist()
        compose.runOnIdle{prefs.edit().remove("watchStopNotified").commit()}
        compose.onNodeWithText("백그라운드 감시가 멈춰 있어요").assertExists()
    }
    /** Fold7 2026-10-29: a refused key (the pairing expired) asks for pairing again instead of Wi-Fi advice. */
    @Test fun anExpiredPairingAsksToPairAgain(){
        var opened=0
        controller.get().setContent{BlueDotApp(model(applied=true).copy(backgroundWatch=true,usbDebugging=true,watchRunning=false,pairingExpired=true),{}, {}, {}, {}, {}, {}, {opened++}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("저장된 페어링으로 연결하지 못했어요").assertExists()
        compose.onNodeWithText("백그라운드 감시가 멈춰 있어요").assertDoesNotExist()
        compose.onNodeWithText("다시 페어링").performClick()
        compose.runOnIdle{org.junit.Assert.assertEquals(1,opened)}
    }
    /** GPT rc12 review: the card has its own retry, also with no registered apps and without automatic management
     *  (the check line's ⟳ is missing or off there). */
    @Test fun theConnectionCardRetriesWithoutTheCheckLine(){
        var retried=0
        val app=Entry(Identity("test.map",0,10123,listOf("signer"),100,1,100),"Map",256,true,TargetState.APPLIED,200,"fixture","boot",true,settlingVerified=true)
        val current=androidx.compose.runtime.mutableStateOf(UiModel(gate=Gate.READY,page=Page.HOME,connected=false,automaticReady=true,autoManagement=true,pairingExpired=true,lastCheckFailed=true,notifications=true))
        controller.get().setContent{BlueDotApp(current.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},recheck={retried++})}
        compose.onNodeWithText("저장된 페어링으로 연결하지 못했어요").assertExists()
        compose.onNodeWithText("다시 시도").assertIsEnabled().performClick()
        compose.runOnIdle{org.junit.Assert.assertEquals(1,retried);current.value=current.value.copy(entries=listOf(app),automaticReady=false,autoManagement=false)}
        compose.onNodeWithText("다시 시도").assertIsEnabled().performClick()
        compose.runOnIdle{org.junit.Assert.assertEquals(2,retried);current.value=current.value.copy(rechecking=true)}
        compose.onNodeWithText("다시 시도").assertIsNotEnabled()
    }
    /** Owner 2026-10-29: already open on Wi-Fi, "open bluedotOFF on Wi-Fi" is no advice; the card starts the watch itself. */
    @Test fun aStoppedWatchOnWifiOffersToStartItAgain(){
        var started=0
        controller.get().setContent{BlueDotApp(model(applied=true).copy(backgroundWatch=true,usbDebugging=true,watchRunning=false,autoManagement=true,wifiConnected=true),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},backgroundWatchChanged={if(it)started++})}
        compose.onNodeWithText("감시를 다시 켜지 못했어요.").assertExists()
        compose.onNodeWithText("다시 켜려면 Wi-Fi에 연결된 상태에서 bluedotOFF를 열어주세요.").assertDoesNotExist()
        compose.onNodeWithText("감시 다시 켜기").performClick()
        compose.runOnIdle{org.junit.Assert.assertEquals(1,started)}
    }
    /** No connection: restore buttons lead to setup instead of sitting grey. */
    @Test fun restoreWithoutConnectionLeadsToSetup(){
        var opened=false
        val m=model(applied=true,page=Page.RESTORE).copy(connected=false,automaticReady=false,homePicked=setOf("demo.weather"))
        controller.get().setContent{BlueDotApp(m,{}, {}, {}, {}, {}, {}, {opened=true}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("연결 후 1개 복원").assertIsEnabled().performClick()
        compose.waitForIdle();assertTrue(opened)
    }
    /** While searching, a matching app that cannot be hidden is listed with its reason; it cannot be selected. */
    @Test fun searchShowsAppsThatCannotBeHiddenWithReason(){
        val blocked=DiscoveredApp("demo.blocked","차단 지도",10795,launcher=true,hasLocationDeclaration=true,block="‘정확한 위치’를 허용한 앱만 숨길 수 있어요.",indicator=IndicatorAssessment(IndicatorEligibility.STRONG_CANDIDATE))
        val m=model(page=Page.PICK).copy(entries=emptyList(),discovered=listOf(blocked),historyAvailable=true,query="차단",filter=AppFilter.ALL)
        render("93-picker-search-unavailable",m)
        compose.onNodeWithText("숨길 수 없는 앱").assertExists()
        compose.onNodeWithText("‘정확한 위치’를 허용한 앱만 숨길 수 있어요.").assertExists()
        compose.onAllNodes(isToggleable() and isEnabled() and hasAnyAncestor(hasScrollAction())).assertCountEquals(0)
        render("93b-picker-no-search",m.copy(query=""))
        compose.onNodeWithText("숨길 수 없는 앱").assertDoesNotExist()
    }
    /** A shared group the user already picked is not listed under "숨길 수 없는 앱" while searching (found on the phone). */
    @Test fun pickedGroupIsNotShownAsUnavailableWhileSearching(){
        val names=listOf("demo.group.map","demo.group.helper")
        val apps=names.mapIndexed{i,p->DiscoveredApp(p,if(i==0)"묶음 지도" else "묶음 도우미",10900,launcher=i==0,hasLocationDeclaration=i==0,uidClass=UidClass.MULTI_PACKAGE_SHARED_UID,sharedUserId="demo.shared",uidPeers=names,indicator=IndicatorAssessment(IndicatorEligibility.STRONG_CANDIDATE))}
        // As on the phone: an old record of a previous install of this group is in a locked state.
        val stale=model().entries.single().let{e->names.map{p->e.copy(identity=e.identity.copy(packageName=p,uid=10900),enabled=false,state=TargetState.NEEDS_REVIEW,groupIdentities=names.map{n->e.identity.copy(packageName=n,uid=10900)})}}
        val m=model(page=Page.PICK).copy(entries=stale,discovered=apps,historyAvailable=true,query="묶음",filter=AppFilter.ALL,picked=names.toSet(),approvedGroups=listOf(names),applicationScope=ApplicationScope.ALL)
        render("93c-picker-search-picked-group",m)
        compose.onNodeWithText("숨길 수 없는 앱").assertDoesNotExist()
    }
    /** A restore that skipped apps keeps a visible line and a way to see them. */
    @Test fun skippedRestoreStaysOnTheResultCard(){
        val base=model(applied=true).entries.single()
        val locked=base.copy(identity=base.identity.copy(packageName="demo.map"),label="지도",state=TargetState.NEEDS_REVIEW,error="확인 필요")
        val done=BatchOutcome(false,listOf(BatchResult("demo.weather",base.copy(enabled=false,state=TargetState.NOT_APPLIED))),listOf(base,locked),emptyList(),completedAt=System.nanoTime()/1_000_000)
        render("95-restore-skipped",model(applied=true).copy(entries=listOf(base,locked),completion=done,restoreSkipped=1))
        compose.onNodeWithText("확인이 필요한 1개 앱은 건너뛰었어요.").assertExists()
        compose.onNodeWithText("남은 앱 보기").performClick()
        compose.onNode(hasText("지도") and hasAnyAncestor(isDialog())).assertExists()
    }
    /** Home does not say "멈춰 있어요" while a stopped watch is being started. */
    /** After an update the wait for the watch is labelled as such, not as a first app check (owner 2026-10-22). */
    @Test fun watchStartBeforeTheFirstCheckSaysSo(){
        render("96-watch-starting",model(gate=Gate.CHECKING).copy(backgroundWatch=true,watchStarting=true))
        compose.onNodeWithText("백그라운드 감시를 다시 켜고 있어요").assertExists();compose.onNodeWithText("기기를 확인하고 있어요").assertDoesNotExist()
    }
    @Test fun watchStartingIsNotShownAsStopped(){
        controller.get().setContent{BlueDotApp(model(page=Page.HOME).copy(backgroundWatch=true,usbDebugging=true,watchRunning=false,watchStarting=true),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("백그라운드 감시가 멈춰 있어요").assertDoesNotExist()
    }
    /** After a phone update the structure check fails: Home says so and offers no "연결 준비" (re-pairing will not help). */
    @Test fun osChangedIsNotShownAsAConnectionProblem(){
        render("96-home-os-changed",model(applied=true).copy(connected=false,automaticReady=true,compatibility=SetupFlow.OS_CHANGED))
        compose.onNodeWithText("휴대폰 업데이트로 내부 구조가 바뀌었어요").assertExists()
        compose.onNodeWithText("연결 준비").assertDoesNotExist()
    }
    /** A locked app tells the user not to clear data (its original value is only in the restore record). */
    @Test fun lockedAppWarnsNotToClearData(){
        val base=model(applied=true).entries.single().copy(state=TargetState.NEEDS_REVIEW,error="중단된 공유 앱 묶음은 자동으로 변경하지 않습니다.")
        render("97-detail-locked",model(applied=true,page=Page.DETAIL).copy(entries=listOf(base),selected="demo.weather"))
        compose.onNodeWithText("안전을 위해 이 앱은 더 바꾸지 않도록 잠가 두었어요. 원래 상태 기록은 그대로 있어요. 앱 데이터를 지우거나 bluedotOFF를 삭제하지 말고, 설정 → 진단 정보 복사 및 보내기로 알려주세요.").performScrollTo().assertExists()
    }
    /** Owner choice: when apps need attention, the recent-location card moves below the registered list. */
    @Test fun recentCardMovesBelowTheListWhenAttentionIsNeeded(){
        val recent=DiscoveredApp("demo.recent","최근 앱",10796,launcher=true,access=LocationAccess(fine=System.currentTimeMillis()-60_000),hasLocationDeclaration=true,indicator=IndicatorAssessment(IndicatorEligibility.STRONG_CANDIDATE))
        val base=model(applied=true).entries.single()
        fun top(text:String)=compose.onNodeWithText(text,useUnmergedTree=true).fetchSemanticsNode().positionInRoot.y
        render("98-home-normal-order",model(applied=true).copy(discovered=listOf(recent),historyAvailable=true))
        assertTrue(top("최근 앱")<top("등록한 앱 · 1개"))
        render("98b-home-attention-order",model(applied=true).copy(entries=listOf(base.copy(state=TargetState.NEEDS_REAPPLY_POLICY)),discovered=listOf(recent),historyAvailable=true))
        assertTrue(top("최근 앱")>top("등록한 앱 · 1개"))
    }
    /** U-14: English + large text + narrow screen (cover-screen width). Screenshots for review; key controls on screen. */
    @Test @Config(qualifiers="en-rUS-w360dp-h780dp-night-xxhdpi",fontScale=1.3f) fun englishLargeNarrowScreens(){
        val apps=listOf("Weather","Maps").mapIndexed{i,l->DiscoveredApp("demo.app$i",l,11000+i,launcher=true,hasLocationDeclaration=true,indicator=IndicatorAssessment(IndicatorEligibility.STRONG_CANDIDATE))}
        render("99a-en-large-narrow-picker",model(page=Page.PICK).copy(entries=emptyList(),discovered=apps,historyAvailable=true,filter=AppFilter.PREINSTALLED))
        compose.onNode(isSelected() and hasText(UiText.text(controller.get(),AppFilter.PREINSTALLED.label))).assertIsDisplayed()
        render("99b-en-large-narrow-history",model(applied=true,page=Page.HISTORY).copy(discovered=apps,historyAvailable=true,historyView=HistoryView.REAPPLY))
        compose.onNode(isSelected() and hasText(UiText.text(controller.get(),HistoryView.REAPPLY.label))).assertIsDisplayed()
        render("99c-en-large-narrow-settings",model(applied=true,page=Page.SETTINGS).copy(backgroundWatch=true,usbDebugging=true,watchRunning=true))
        val base=model(applied=true).entries.single()
        render("99d-en-large-narrow-home",model(applied=true).copy(entries=listOf(base.copy(state=TargetState.NEEDS_REAPPLY_POLICY))))
    }
    /** Longer (es) and taller (hi) languages, large text, cover-screen width: screenshots of every main page for review. */
    private fun longLanguageScreens(tag:String){
        val apps=listOf("Weather","Maps").mapIndexed{i,l->DiscoveredApp("demo.app$i",l,11000+i,launcher=true,hasLocationDeclaration=true,indicator=IndicatorAssessment(IndicatorEligibility.STRONG_CANDIDATE))}
        val base=model(applied=true).entries.single()
        render("99e-$tag-home",model(applied=true).copy(entries=listOf(base.copy(state=TargetState.NEEDS_REAPPLY_POLICY)),discovered=apps,historyAvailable=true))
        render("99e-$tag-picker",model(page=Page.PICK).copy(entries=emptyList(),discovered=apps,historyAvailable=true))
        render("99e-$tag-history",model(applied=true,page=Page.HISTORY).copy(discovered=apps,historyAvailable=true))
        render("99e-$tag-settings",model(applied=true,page=Page.SETTINGS).copy(backgroundWatch=true,usbDebugging=true,watchRunning=true))
        render("99e-$tag-detail",model(applied=true,page=Page.DETAIL).copy(selected=base.identity.packageName))
        render("99e-$tag-restore",model(applied=true,page=Page.RESTORE))
    }
    @Test @Config(qualifiers="es-rES-w360dp-h780dp-xxhdpi",fontScale=1.3f) fun spanishLargeNarrowScreens()=longLanguageScreens("es")
    @Test @Config(qualifiers="hi-rIN-w360dp-h780dp-xxhdpi",fontScale=1.3f) fun hindiLargeNarrowScreens()=longLanguageScreens("hi")
    @Test @Config(qualifiers="de-rDE-w360dp-h780dp-xxhdpi",fontScale=1.3f) fun germanLargeNarrowScreens()=longLanguageScreens("de")
    // 1.1.5: Android's largest font scale (2.0) on a narrow screen, Korean and English.
    @Test @Config(qualifiers="ko-rKR-w360dp-h780dp-xxhdpi",fontScale=2.0f) fun koreanLargestTextNarrowScreens()=longLanguageScreens("ko-x2")
    @Test @Config(qualifiers="en-rUS-w360dp-h780dp-night-xxhdpi",fontScale=2.0f) fun englishLargestTextNarrowScreens()=longLanguageScreens("en-x2")
    /** A broken restore journal is not shown as a connection problem, and the user is told not to clear data. */
    @Test fun journalProblemIsShownSeparatelyFromConnection(){
        render("91-home-journal-problem",model(applied=true).copy(journalProblem=true,connected=true))
        compose.onNodeWithText("복원 기록을 확인하지 못했어요").assertExists()
        compose.onNodeWithText("앱이나 데이터를 지우지 마세요. 원래 설정으로 되돌릴 기록도 사라져요.").assertExists()
        compose.onNodeWithText("등록한 앱 ·",substring=true).assertDoesNotExist()
        compose.onNodeWithText("모두 숨겨졌어요").assertDoesNotExist()
        // Not connected at the same time: no "연결 준비" next to "다시 연결해도 해결되지 않아요".
        render("91b-home-journal-problem-offline",model(applied=true).copy(journalProblem=true,connected=false,automaticReady=false))
        compose.onNodeWithText("복원 기록을 확인하지 못했어요").assertExists();compose.onNodeWithText("연결 준비").assertDoesNotExist()
        render("91-home-journal-ok",model(applied=true).copy(connected=true))
        compose.onNodeWithText("복원 기록을 확인하지 못했어요").assertDoesNotExist()
    }
    @Test @Config(qualifiers="en-rUS-w412dp-h915dp-night-xxhdpi") fun homeAttentionUsesPlainEnglish(){
        val base=model(applied=true).entries.single()
        render("83-home-attention-en",model(applied=true).copy(entries=listOf(base.copy(state=TargetState.NEEDS_REAPPLY_POLICY))))
        compose.onNodeWithText("Some apps need reapplying").assertExists()
        compose.onNodeWithText("Apps to reapply: 1").assertExists();compose.onNodeWithText("Reapply").assertExists()
        compose.onNodeWithText("Keep completed apps as they are. Check only the apps that need attention.").assertDoesNotExist()
    }
    private val leftOffApp=DiscoveredApp("demo.old","기존 위치 앱",10001,launcher=true,indicator=IndicatorAssessment(IndicatorEligibility.EXEMPT_SYSTEM_USAGE,true,0x100),hasLocationDeclaration=true)
    /** After a journal reset (e.g. bluedotOFF reinstalled) an OFF app has no record: it is listed and can be added
     *  again (1.3.6 build 85: registered with ON as its original, so the watch keeps it hidden). */
    @Test fun offTargetsAfterJournalResetAreListedAndPickable(){
        val m=model(page=Page.PICK).copy(entries=emptyList(),discovered=listOf(leftOffApp),historyAvailable=true)
        render("76-picker-cleared-journal",m)
        compose.onNodeWithText("기존 위치 앱").assertExists()
        compose.onNodeWithText("숨김 남음 · 기록 없음").assertExists()
        compose.onNodeWithText("등록한 앱").assertDoesNotExist()
        compose.onNodeWithText("‘숨김 남음 · 기록 없음’은 기록 없이 이미 숨겨진 앱이에요. 추가하면 다시 등록해서 계속 숨겨요. 기본 앱은 원래 꺼져 있었을 수 있어서 ‘전체 선택’에서 빠져요.").assertExists()
        assertTrue(m.canSelect(leftOffApp))
    }
    /** Settings: "앱 삭제 전 복원" with its explanation, and "진단 정보 복사 및 보내기" under 정보 및 지원. */
    /** Automatic re-apply keeps Home visible with one progress line (no full-screen overlay). */
    @Test fun autoReapplyShowsALineAndKeepsHome(){
        render("94-auto-reapply",model(applied=true).copy(busy=true,autoReapplying=true,progress=BatchProgress(3,8,BatchPhase.CHECKING)))
        compose.onNodeWithText("자동 재적용 중").assertExists();compose.onNodeWithText(" · 3 / 8").assertExists()
        compose.onNodeWithText("앱 추가").assertExists()
        compose.onNodeWithText("적용하고 안전하게 확인하고 있어요").assertDoesNotExist()
    }
    @Test fun settingsHasTheAutoReapplySwitchOnByDefault(){
        render("88-settings-auto-reapply",model(page=Page.SETTINGS))
        compose.onNode(androidx.compose.ui.test.isToggleable()and androidx.compose.ui.test.hasText("앱을 열 때 자동 재적용")).performScrollTo().assertIsOn()
    }
    /** Background watch (1.1.0): off by default; the first switch-on asks, and its confirm unlocks after 5 seconds. */
    @Test fun backgroundWatchAsksFirstWithAFiveSecondWait(){
        var turnedOn:Boolean?=null
        controller.get().setContent { BlueDotApp(model(page=Page.SETTINGS).copy(usbDebugging=true),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},backgroundWatchChanged={turnedOn=it}) }
        val row=compose.onNode(androidx.compose.ui.test.isToggleable()and androidx.compose.ui.test.hasText("백그라운드 감시")).performScrollTo().assertIsOff()
        // Freeze the clock only after scrolling, so the countdown can be checked step by step.
        compose.mainClock.autoAdvance=false
        row.performClick()
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("USB 디버깅을 항상 켜 둬야 해요.").assertExists()
        compose.onNodeWithText("켜기 (5초)").assertIsNotEnabled().performClick()
        org.junit.Assert.assertNull(turnedOn)
        compose.mainClock.advanceTimeBy(5100)
        compose.onNodeWithText("켜기").assertIsEnabled().performClick()
        org.junit.Assert.assertEquals(true,turnedOn)
    }
    /** On-open and background automation belong together, before connection and battery. */
    @Test fun settingsGroupsKeepTheirOrder(){
        render("89-settings-background-watch",model(page=Page.SETTINGS))
        // Traversal follows the vertical Column even when later rows are below the viewport.
        // Clipped bounds collapse off-screen rows to zero and cannot establish their order.
        val labels=compose.onAllNodes(isToggleable()).fetchSemanticsNodes().map{it.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString{t->t.text}}
        val expected=listOf("앱을 열 때 자동 재적용","백그라운드 감시","재적용 알림","무선 디버깅 자동 관리",BatteryOptimization.TITLE)
        assertTrue(labels.containsAll(expected));assertTrue(expected.zipWithNext().all{(a,b)->labels.indexOf(a)<labels.indexOf(b)})
    }
    /** While watching, automatic management is only the restart path: turning it off says what is lost and asks first
     *  (owner 2026-10-21; it was locked before). */
    @Test fun automaticManagementOffWhileWatchingAsksFirst(){
        var changed:Boolean?=null
        controller.get().setContent { BlueDotApp(model(page=Page.SETTINGS).copy(backgroundWatch=true,autoManagement=true,usbDebugging=false),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},managementChanged={changed=it}) }
        compose.onNode(androidx.compose.ui.test.isToggleable()and androidx.compose.ui.test.hasText("무선 디버깅 자동 관리")).performScrollTo().performClick()
        compose.onNodeWithText("끄면 재부팅이나 업데이트 뒤 백그라운드 감시가 자동으로 다시 켜지지 않아요. 그때는 Wi-Fi에서 무선 디버깅을 켜고 bluedotOFF를 열어야 해요.").assertExists()
        compose.onNodeWithText("취소").performClick();org.junit.Assert.assertNull(changed)
        compose.onNode(androidx.compose.ui.test.isToggleable()and androidx.compose.ui.test.hasText("무선 디버깅 자동 관리")).performScrollTo().performClick()
        compose.onNodeWithText("끄기").performClick();org.junit.Assert.assertEquals(false,changed)
        compose.onNodeWithText("백그라운드 감시를 쓰는 동안에는 평소에 무선 디버깅을 켜지 않아요. 재부팅이나 업데이트 뒤 감시를 다시 켤 때만 잠깐 켜요.").assertExists()
        compose.onNodeWithText("USB 디버깅 켜러 가기").performScrollTo().assertExists()
    }
    /** Owner 2026-10-21: while watching, automatic management can be turned on; without a wireless pairing it says so. */
    @Test fun automaticManagementCanBeTurnedOnWhileWatching(){
        var changed:Boolean?=null
        val m=model(page=Page.SETTINGS).copy(backgroundWatch=true,autoManagement=false,usbDebugging=true)
        fun tap()=compose.onNode(androidx.compose.ui.test.isToggleable()and androidx.compose.ui.test.hasText("무선 디버깅 자동 관리")).performScrollTo().performClick()
        var wifi=0
        controller.get().setContent { BlueDotApp(m,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},managementChanged={changed=it},wifiSetup={wifi++}) }
        tap();compose.onNodeWithText("자동 관리를 쓰려면 Wi-Fi에서 무선 디버깅으로 한 번 연결(페어링)해야 해요. Wi-Fi가 있을 때 연결 준비를 마치면 켤 수 있어요.").assertExists()
        compose.onNodeWithText("닫기").performClick();org.junit.Assert.assertEquals(0,wifi)
        tap();compose.onNodeWithText("Wi-Fi로 연결하기").performClick();org.junit.Assert.assertEquals(1,wifi);org.junit.Assert.assertNull(changed)
        controller.get().setContent { BlueDotApp(m.copy(paired=true),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},managementChanged={changed=it}) }
        tap();compose.onNodeWithText("켜기").performClick();org.junit.Assert.assertEquals(true,changed)
    }
    /** Watch chosen but stopped because USB debugging is off: Home says so and offers Developer options. */
    @Test fun homeSaysWhenBackgroundWatchIsStopped(){
        var opened=false
        controller.get().setContent { BlueDotApp(model(applied=true).copy(backgroundWatch=true,watchRunning=false,usbDebugging=false,autoManagement=true),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},openDeveloperOptions={opened=true}) }
        compose.onNodeWithText("백그라운드 감시가 멈춰 있어요").assertExists()
        compose.onNodeWithText("USB 디버깅을 다시 켜고, Wi-Fi에 연결된 상태에서 bluedotOFF를 열어주세요.").assertExists()
        compose.onNodeWithText("USB 디버깅 켜기").performClick();assertTrue(opened)
    }
    @Test fun homeHasNoWatchCardWhileWatching(){
        controller.get().setContent { BlueDotApp(model(applied=true).copy(backgroundWatch=true,watchRunning=true,usbDebugging=true),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}) }
        compose.onNodeWithText("백그라운드 감시가 멈춰 있어요").assertDoesNotExist()
    }
    /** Reapply history rows of registered apps open the detail page, like the location tab. */
    @Test fun reapplyHistoryRowOpensTheApp(){
        var opened:String?=null
        val row=ReapplyHistoryItem("1","demo.weather","demo.weather",System.currentTimeMillis()-60_000,true,ReapplySource.BACKGROUND)
        controller.get().setContent { BlueDotApp(model(applied=true,page=Page.HISTORY).copy(historyView=HistoryView.REAPPLY,reapplyHistory=listOf(row)),{}, {opened=it}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}) }
        compose.onNodeWithText("날씨").performClick()
        org.junit.Assert.assertEquals("demo.weather",opened)
    }
    /** Once acknowledged, switching on again does not ask. */
    @Test fun backgroundWatchDoesNotAskAgainOnceAcknowledged(){
        var turnedOn:Boolean?=null
        controller.get().setContent { BlueDotApp(model(page=Page.SETTINGS).copy(watchAcknowledged=true,usbDebugging=true),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},backgroundWatchChanged={turnedOn=it}) }
        compose.onNode(androidx.compose.ui.test.isToggleable()and androidx.compose.ui.test.hasText("백그라운드 감시")).performScrollTo().performClick()
        org.junit.Assert.assertEquals(true,turnedOn)
        compose.onNodeWithText("켜기 전에 꼭 읽어주세요.").assertDoesNotExist()
    }
    @Test fun autoReapplySummarySaysHowManyWereReapplied(){
        val e=model(applied=true).entries.single();val ok=listOf(BatchResult("a",e),BatchResult("b",e))
        org.junit.Assert.assertEquals("2개 앱 자동 재적용 완료",BatchOutcome(true,ok,emptyList(),emptyList(),auto=true).summary())
        org.junit.Assert.assertEquals("자동 재적용 1개 · 확인 필요 1개",BatchOutcome(true,listOf(BatchResult("a",e),BatchResult("b",error="x")),emptyList(),emptyList(),auto=true).summary())
    }
    @Test fun settingsOffersRestoreBeforeUninstallAndDiagnostics(){
        render("88-settings-uninstall",model(page=Page.SETTINGS))
        compose.onNodeWithText("앱 삭제 전 복원").performScrollTo().assertExists()
        compose.onNodeWithText("bluedotOFF를 지우기 전에 눌러주세요. 숨긴 앱을 모두 원래 상태로 되돌려요. 앱 삭제나 데이터 초기화만으로는 숨김이 풀리지 않아요.").performScrollTo().assertExists()
        compose.onNodeWithText("진단 정보 복사 및 보내기").performScrollTo().assertExists()
    }
    /** Owner 2026-11-01: "앱 삭제 전 복원" always warns first (also with no apps) and its start button waits 5 seconds. */
    @Test fun restoreBeforeUninstallWarnsAndWaitsFiveSeconds(){
        var started=0
        controller.get().setContent{BlueDotApp(model(applied=true,page=Page.SETTINGS).copy(autoPermission=true),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},beforeUninstall={started++})}
        compose.onNodeWithText("앱 삭제 전 복원").performScrollTo()
        // The countdown runs on the test clock from here.
        compose.mainClock.autoAdvance=false
        compose.onNodeWithText("앱 삭제 전 복원").performClick()
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("등록한 1개 앱을 모두 원래 표시 상태로 되돌리고, 백그라운드 감시와 무선 디버깅 자동 관리를 꺼요.").assertExists()
        compose.onNodeWithText("모두 되돌리면 USB 디버깅과 무선 디버깅도 꺼요.",substring=true).assertExists()
        compose.onNodeWithText("취소").assertIsEnabled()
        compose.onNodeWithText("복원 시작 (5)").assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(5100)
        compose.onNodeWithText("복원 시작").assertIsEnabled().performClick()
        org.junit.Assert.assertEquals(1,started)
    }
    @Test fun restoreBeforeUninstallBlocksKnownJournalProblems(){
        var started=0
        controller.get().setContent{BlueDotApp(model(applied=true,page=Page.SETTINGS).copy(entries=emptyList(),journalProblem=true),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},beforeUninstall={started++})}
        compose.onNodeWithText("앱 삭제 전 복원").performScrollTo().performClick()
        compose.onNodeWithText("복원 기록을 확인하지 못했어요").assertExists()
        compose.onNodeWithText("앱 데이터를 지우거나 앱을 삭제하지 마세요.",substring=true).assertExists()
        compose.mainClock.advanceTimeBy(6000)
        compose.onNodeWithText("복원 시작").assertDoesNotExist()
        compose.onNodeWithText("취소").assertDoesNotExist()
        compose.onNodeWithText("확인").assertIsEnabled().performClick()
        compose.onNodeWithText("복원 기록을 확인하지 못했어요").assertDoesNotExist()
        org.junit.Assert.assertEquals(0,started)
    }
    @Test fun restoreBeforeUninstallSaysWhenDebuggingIsOff(){
        render("93-uninstall-debugging-off",model(applied=true).copy(entries=emptyList(),uninstallCheck=0,connected=false,usbDebugging=false))
        compose.onNodeWithText("USB 디버깅과 무선 디버깅도 꺼져 있어요.",substring=true).assertExists()
    }
    @Test fun restoreBeforeUninstallSaysWhenUninstallingIsSafe(){
        render("93-uninstall-ready",model(applied=true).copy(entries=emptyList(),uninstallCheck=0))
        compose.onNodeWithText("숨긴 앱을 모두 원래 상태로 되돌렸어요. 이제 bluedotOFF를 삭제해도 돼요.",substring=true).assertExists()
        compose.onNodeWithText("앱 정보 열기").assertExists()
    }
    @Test fun restoreBeforeUninstallWarnsWhileAppsRemain(){
        render("93-uninstall-left",model(applied=true).copy(uninstallCheck=3))
        compose.onNodeWithText("3개 앱을 지금 복원하지 못했어요.",substring=true).assertExists()
        compose.onNodeWithText("앱 정보 열기").assertDoesNotExist()
    }
    @Test fun settingsOffersAppsLeftHidden(){
        render("88-settings-turn-back-on",model(page=Page.SETTINGS))
        compose.onNodeWithText("숨김이 남은 앱 (재설치 시에만)").performScrollTo().assertExists()
    }
    @Test fun showPageSeparatesPreinstalledAppsAndConfirmsWithoutPromisingTheDot(){
        val system=leftOffApp.copy(packageName="demo.camera",label="카메라",uid=10002,preinstalled=true)
        val m=model(page=Page.SHOW).copy(entries=emptyList(),discovered=listOf(leftOffApp,system),showPicked=setOf("demo.old"))
        render("90-show-page",m)
        compose.onNodeWithText("숨김 남음 · 기록 없음").assertExists()
        compose.onNodeWithText("기본 앱 · 원래 꺼져 있었을 수 있어요").assertExists()
        compose.onNodeWithText("1개 숨김 풀기").assertIsEnabled().performClick()
        compose.onNodeWithText("선택한 1개 앱의 숨김을 풀어요(파란 위치 표시 설정을 켜요). 시스템에서 표시를 제외하는 앱은 숨김을 풀어도 파란 위치 표시가 나타나지 않을 수 있어요. 위치 권한과 사용 기록은 그대로예요.").assertExists()
    }
    @Test fun welcomeAndConnectionMatchTheThreePhases(){
        render("75-welcome",model(gate=Gate.WELCOME));compose.onNodeWithText("연결 → 앱 선택 → 숨기기").assertExists()
        render("75-connection",model(gate=Gate.NOT_RUNNING));compose.onNodeWithText("기기 연결   1 / 3").assertExists()
        render("75-verifying",model(gate=Gate.CHECKING));compose.onNodeWithText("앱 선택   3 / 3").assertExists()
    }
    /** 1.3.0: three answers for the way this person connects, only after setup. */
    @Test fun helpStartsWithTheShortGuideForTheChosenWay(){
        render("79-help-guide-wifi",model(applied=true,page=Page.HELP))
        compose.onNodeWithText("짧은 안내").assertExists();compose.onNodeWithText(UsageGuide.caption(false)).assertExists()
        compose.onNodeWithText(UsageGuide.items(false)[1].second).assertExists();compose.onNodeWithText("이 안내 보내기").assertExists()
        render("79-help-guide-pc",model(applied=true,page=Page.HELP).copy(pcOnly=true))
        compose.onNodeWithText(UsageGuide.items(true)[1].second).assertExists()
        render("79-help-setup-no-guide",model(gate=Gate.NOT_RUNNING,page=Page.HELP));compose.onNodeWithText("짧은 안내").assertDoesNotExist()
    }
    @Test @Config(qualifiers="en-rUS-w412dp-h915dp-xxhdpi") fun englishShortGuideIsTranslated(){
        render("79-help-guide-en",model(applied=true,page=Page.HELP))
        compose.onNodeWithText("Quick guide").assertExists();compose.onNodeWithText("What do I do after a restart?").assertExists()
    }
    /** 1.3.0: the reapply tab names only confirmed automatic results and the date counting started. */
    @Test fun reapplyTabStartsWithWhatBluedotoffDid(){
        val since=java.time.ZonedDateTime.of(2026,11,1,9,0,0,0,java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val m=model(applied=true,page=Page.HISTORY).copy(historyView=HistoryView.REAPPLY,reapplySummary=ReapplySummary(since,128,"날씨",100))
        render("28-reapply-summary",m)
        compose.onNodeWithText("설치한 지 100일").assertExists()
        compose.onNodeWithText("자동 재적용 128회 완료",substring=true).assertExists()
        compose.onNodeWithText("최근 기록에서 가장 자주 다시 적용한 앱: 날씨").assertExists()
        render("28-reapply-summary-no-top",m.copy(reapplySummary=ReapplySummary(since,0,null,1)));compose.onNodeWithText("가장 자주",substring=true).assertDoesNotExist()
    }
    @Test fun settingsCanTellAFriend(){
        render("24-settings-share",model(applied=true,page=Page.SETTINGS))
        compose.onNodeWithText("친구에게 bluedotOFF 알려주기").performScrollTo().assertExists()
    }
    @Test fun welcomeLanguageLinkOpensTheLanguageChoice(){
        render("75-welcome-language",model(gate=Gate.WELCOME))
        compose.onNodeWithText("Language · 한국어 ›").performClick()
        compose.onNodeWithText("Deutsch").assertExists()
        render("75-connection-no-language",model(gate=Gate.NOT_RUNNING));compose.onNodeWithText("Language · 한국어 ›").assertDoesNotExist()
    }
    @Test @Config(qualifiers="de-rDE-w360dp-h780dp-xxhdpi",fontScale=1.3f) fun germanWelcomeNamesTheShownLanguage(){
        render("75-welcome-language-de",model(gate=Gate.WELCOME));compose.onNodeWithText("Language · Deutsch ›").assertExists()
    }
    @Test @Config(qualifiers="en-rUS-w412dp-h915dp-xxhdpi") fun englishStartupKeepsActionAndProgress(){
        render("75-welcome-en",model(gate=Gate.WELCOME))
        compose.onNodeWithText("Connect → Pick apps → Hide").assertExists()
        compose.onNodeWithText(UiText.text(controller.get(),"Wi-Fi로 시작하기")).assertIsEnabled()
    }
    @Test @Config(qualifiers="ko-rKR-w412dp-h915dp-night-xxhdpi") fun darkStartup(){render("75-welcome-dark",model(gate=Gate.WELCOME))}
    @Test @Config(fontScale=1.5f) fun startupWithLargeText(){render("75-welcome-large",model(gate=Gate.WELCOME));compose.onNodeWithText("Wi-Fi로 시작하기").performScrollTo().assertIsDisplayed()}
    @Test @Config(qualifiers="ko-rKR-w960dp-h750dp-xhdpi") fun wideStartup(){render("75-welcome-wide",model(gate=Gate.WELCOME));compose.onNodeWithText("Wi-Fi로 시작하기").assertIsDisplayed()}
    @Test @Config(qualifiers="en-rUS-w412dp-h915dp-xxhdpi") fun englishBatchShowsRealCountsAndReservesCompletionForCleanup(){
        render("74-progress-en",model().copy(busy=true,progress=BatchProgress(35,70,BatchPhase.CHECKING)))
        compose.onNodeWithText("35 / 70 apps checked · 50%").assertExists()
        compose.onNodeWithText("Applying and verifying safely").assertExists()
    }
    @Test fun finalClosingDoesNotShowOneHundredPercentEarly(){
        render("74-progress-closing",model().copy(busy=true,progress=BatchProgress(70,70,BatchPhase.CLOSING)))
        compose.onNodeWithText("70 / 70개 확인 · 마무리 중…").assertExists();compose.onNodeWithText("100%",substring=true).assertDoesNotExist()
    }
    @Test @Config(qualifiers="en-rUS-w412dp-h915dp-xxhdpi") fun completionAndOfflineHomeExplainLastCheck(){
        val base=model(applied=true)
        val outcome=BatchOutcome(true,listOf(BatchResult("demo.weather",base.entries.single())),base.entries,emptyList())
        render("74-completion-en",base.copy(connected=false,automaticReady=true,autoManagement=true,completion=outcome))
        compose.onNodeWithText(UiText.text(controller.get(),outcome.summary())).assertDoesNotExist()
        compose.onNodeWithText("Hidden at last check").assertExists()
        compose.onNodeWithText("Registered apps · 1").assertExists()
        compose.onNodeWithText("Registered · 1").assertExists()
    }
    /** 1.1.5: after leaving the screen mid-batch the unfinished apps stay selected; the card says how to continue. */
    @Test fun interruptedBatchSaysRemainingAppsStaySelected(){
        val base=model(applied=true)
        val left="화면을 떠나서 남은 앱은 바꾸지 않았어요. 이미 끝난 적용과 등록 기록은 그대로예요."
        val outcome=BatchOutcome(true,listOf(BatchResult("demo.weather",base.entries.single())),base.entries,emptyList(),error=left)
        render("74-interrupted-pick",base.copy(page=Page.PICK,completion=outcome,picked=setOf("demo.a","demo.b","demo.c")))
        compose.onNodeWithText("남은 3개 앱은 선택된 그대로예요. 아래 버튼을 다시 누르면 이어서 진행해요.").assertExists()
        // Other pages and automatic re-apply have no button to press again.
        render("74-interrupted-home",base.copy(completion=outcome,picked=setOf("demo.a")))
        compose.onNodeWithText("이어서 진행해요",substring=true).assertDoesNotExist()
        render("74-interrupted-auto",base.copy(page=Page.PICK,completion=outcome.copy(auto=true),picked=setOf("demo.a")))
        compose.onNodeWithText("이어서 진행해요",substring=true).assertDoesNotExist()
    }
    @Test @Config(fontScale=1.5f) fun progressIsReadableWithLargeText(){render("74-progress-large",model().copy(busy=true,progress=BatchProgress(35,70,BatchPhase.CHECKING)))}
    @Test fun homeUsesCuratedHistoryEvenWhenAllViewWasSelected(){
        val user=DiscoveredApp("test.user","최근 사용자 앱",10001,launcher=true,access=LocationAccess(fine=100),indicatorHint=FineIndicatorHint.SENSITIVE)
        val internal=DiscoveredApp("test.internal","최근 내부 서비스",10002,preinstalled=true,access=LocationAccess(fine=200))
        val m=model().copy(entries=emptyList(),discovered=listOf(internal,user),historyView=HistoryView.ALL,historyAvailable=true)
        org.junit.Assert.assertEquals(internal,m.historyApps.first())
        org.junit.Assert.assertEquals(user,m.recentHistoryApp)
        render("38-home-curated",m)
        compose.onNodeWithText("최근 사용자 앱",substring=true).assertExists()
        compose.onNodeWithText("최근 내부 서비스",substring=true).assertDoesNotExist()
    }
    @Test fun historyTabsCannotChangeHideEligibilityOrJournalEntry(){
        val m=history(true)
        val a=m.discovered.single()
        val all=m.copy(historyView=HistoryView.ALL)
        org.junit.Assert.assertEquals(m.canAct(a),all.canAct(a))
        org.junit.Assert.assertEquals(m.entries,all.entries)
        render("39-history-state-separation",all)
        compose.onNodeWithText("bluedotOFF 적용 중 ✓").assertExists()
    }
    @Test fun brandDotSharesTheHeaderAndHomeHasNoEmptyHeroIconRow(){
        render("79-home-light",model(applied=true))
        val icon=compose.onNodeWithContentDescription("bluedotOFF 아이콘").fetchSemanticsNode().boundsInRoot
        val brand=compose.onNodeWithText("bluedotOFF").fetchSemanticsNode().boundsInRoot
        val refresh=compose.onNodeWithContentDescription("다시 확인").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(icon.right<=brand.left && brand.right<=refresh.left)
        org.junit.Assert.assertTrue(kotlin.math.abs(icon.center.y-brand.center.y)<30f)
        org.junit.Assert.assertTrue(kotlin.math.abs(refresh.center.y-brand.center.y)<30f)
        compose.onNodeWithContentDescription("Blue Dot").assertDoesNotExist()
    }
    @Test @Config(qualifiers="ko-rKR-w412dp-h915dp-night-xxhdpi") fun registeredListAndConnectionNoticeInDarkTheme(){render("79-home-dark-offline",model(applied=true).copy(connected=false,automaticReady=false))}
    @Test @Config(qualifiers="en-rUS-w412dp-h915dp-xxhdpi") fun englishLastCheckedReadsAsOneSentence(){
        render("79-home-en-last-checked",model(applied=true).copy(lastCheckedAt=System.currentTimeMillis()))
        compose.onNodeWithText("Last full check").assertExists()
        compose.onNodeWithText("Just now",substring=true).assertExists()
    }
    @Test @Config(qualifiers="en-rUS-w412dp-h915dp-xxhdpi") fun simpleEnglishHomeAndHiddenPicker(){
        render("79-home-en",model(applied=true))
        val off=DiscoveredApp("demo.off","Example",10002,launcher=true,hasLocationDeclaration=true,indicator=IndicatorAssessment(IndicatorEligibility.EXEMPT_SYSTEM_USAGE,true,0x100))
        render("79-picker-en",model(page=Page.PICK).copy(entries=emptyList(),discovered=listOf(off)))
        compose.onNodeWithText("Hidden · no record").assertExists()
    }
    @Test fun waterProgressKeepsRealCountsAndHidesThePageBehindIt(){
        render("79-water-half",model().copy(busy=true,progress=BatchProgress(35,70,BatchPhase.CHECKING)))
        compose.onNodeWithText("35 / 70개 확인 · 50%").assertExists()
        compose.onNodeWithText("앱 추가").assertDoesNotExist()
    }
    @Test fun permissionRemovalIsAvailableOnlyAfterOpeningAdvancedSettings(){
        render("79-settings",model(page=Page.SETTINGS).copy(autoPermission=true))
        compose.onNodeWithText("자동 관리 권한 제거").assertDoesNotExist()
        compose.onNodeWithText("고급 설정").performScrollTo().performClick()
        compose.onNodeWithText("자동 관리 권한 제거").performScrollTo().assertExists()
    }
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var controller: ActivityController<ComponentActivity>
    @Before fun create() { IdlingPolicies.setMasterPolicyTimeout(3,TimeUnit.SECONDS);controller=Robolectric.buildActivity(ComponentActivity::class.java).setup().visible() }
    @After fun destroy() {
        val content=controller.get().findViewById<ViewGroup>(android.R.id.content)
        for(i in 0 until content.childCount)(content.getChildAt(i) as? ComposeView)?.disposeComposition()
        content.removeAllViews();controller.pause().stop().destroy();shadowOf(Looper.getMainLooper()).idle()
    }
    @Test fun restoreProgressHasItsOwnLabelAndBlueBackLayer(){render("80-restore-half",model().copy(busy=true,operationHide=false,progress=BatchProgress(35,70,BatchPhase.CHECKING)));compose.onNodeWithText("복원하고 안전하게 확인하고 있어요").assertExists()}
    @Test @Config(qualifiers="ko-rKR-w412dp-h915dp-night-xxhdpi") fun vividBlueHideWaterInDarkTheme(){render("80-hide-half-dark",model().copy(busy=true,progress=BatchProgress(35,70,BatchPhase.CHECKING)))}
    @Test fun successfulRestoreBannerExpiresButErrorsRemain(){
        compose.mainClock.autoAdvance=false
        val base=model();val outcome=BatchOutcome(false,listOf(BatchResult("demo.weather",base.entries.single())),base.entries,emptyList())
        val current=androidx.compose.runtime.mutableStateOf(base.copy(completion=outcome))
        controller.get().setContent{BlueDotApp(current.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.mainClock.advanceTimeBy(1000);compose.onNodeWithText("1개 앱을 원래 표시 상태로 복원했어요.").assertExists()
        compose.mainClock.advanceTimeBy(4100);compose.onNodeWithText("1개 앱을 원래 표시 상태로 복원했어요.").assertDoesNotExist()
        compose.mainClock.autoAdvance=true
        compose.runOnIdle{current.value=base.copy(completion=outcome.copy(cleanupWarning="종료 확인 필요"),wirelessWarning="종료 확인 필요")}
        compose.waitForIdle();compose.mainClock.advanceTimeBy(6000);compose.onNodeWithText("종료 확인 필요").assertExists()
        compose.mainClock.autoAdvance=true
    }
    private fun sharedMembers():List<Snapshot>{val names=listOf("demo.phone","demo.provider");return names.mapIndexed{i,p->Snapshot(Identity(p,0,10129,listOf("signer"),1,1,1),if(i==0)"전화" else "114 서비스",names,i==0,i==0,i==0,false,0x300,0x300,0,4,4,false,sharedUserId="shared",coarseDeclared=i==0)}}
    @Test fun groupConsentListsEveryMemberBeforeSelection(){var accepted=false;val m=model(page=Page.PICK).copy(sharedOffer=SharedOffer(sharedMembers()));controller.get().setContent{BlueDotApp(m,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},sharedAccept={accepted=true})};compose.onNodeWithText("demo.phone").assertExists();compose.onNodeWithText("demo.provider").assertExists();org.junit.Assert.assertFalse(accepted);compose.onNodeWithText("묶음 전체 선택").performClick();org.junit.Assert.assertTrue(accepted)}
    @Test fun failedGroupValidationHasNoSelectionAction(){render("80-shared-blocked",model().copy(sharedOffer=SharedOffer(sharedMembers(),error="공유 앱 묶음을 확인해야 해요.")));compose.onNodeWithText("묶음 전체 선택").assertDoesNotExist();compose.onNodeWithText("demo.provider").assertExists()}
    @Test @Config(qualifiers="en-rUS-w412dp-h915dp-xxhdpi") fun sharedEnglishExplainsWholeGroup(){render("80-shared-en",model().copy(sharedOffer=SharedOffer(sharedMembers())));compose.onNodeWithText("Select the whole group").assertExists();compose.onNodeWithText("Apps sharing a location setting").assertExists()}
    @Test fun unverifiedFirmwareShowsTheUpdateNoticeOnlyWhenFlagged(){render("85-home-firmware-notice",model(applied=true).copy(firmwareNotice=true));compose.onNodeWithText("확인되지 않은 시스템 안내").assertExists()}
    @Test fun verifiedFirmwareHasNoUpdateNotice(){render("85-home-firmware-default",model(applied=true));compose.onNodeWithText("확인되지 않은 시스템 안내").assertDoesNotExist()}
    @Test @Config(qualifiers="en-rUS-w412dp-h915dp-xxhdpi") fun firmwareNoticeIsEnglishOutsideKorean(){render("85-home-firmware-notice-en",model(applied=true).copy(firmwareNotice=true));compose.onNodeWithText("Unverified system notice").assertExists()}
    @Test fun welcomeWarnsSomeAppsMayLoseHiding(){
        render("01-welcome-notice",model(gate=Gate.WELCOME))
        compose.onNodeWithText("위치 권한은 그대로예요. 숨기면 위치 사용을 알아차리기 어려워요.").assertExists()
        compose.onNodeWithText("다시 시작하거나 업데이트한 뒤에는 파란 점이 잠시 보일 수 있어요.").assertExists()
        compose.onNodeWithText("내가 요청한 연결만 허용하세요. 휴대폰 설정을 바꿀 수 있는 권한이에요.").assertExists()
    }
    @Test @Config(qualifiers="en-rUS-w412dp-h915dp-xxhdpi") fun welcomeNoticeIsEnglishOutsideKorean(){render("01-welcome-notice-en",model(gate=Gate.WELCOME));compose.onNodeWithText("Start with Wi-Fi").assertExists()}
    @Test fun homeHasNoWelcomeNotice(){render("01-home-no-notice",model(applied=true));compose.onNodeWithText("미리 알아두세요").assertDoesNotExist()}
    @Test @Config(qualifiers="ko-rKR-w412dp-h915dp-night-xxhdpi") fun emptyBlueHomeKeepsNavigationOnPageBackground(){render("86-home-empty-blue-dark",model().copy(entries=emptyList()));compose.onNodeWithText("설정").assertExists()}
    @Test fun uninstalledAppShowsAsNoActionNeeded(){
        val base=model(applied=true);val gone=base.entries.single().let{it.copy(identity=it.identity.copy(packageName="demo.gone"),label="삭제앱",state=TargetState.MISSING_TARGET,settlingVerified=false)}
        render("87-home-uninstalled",base.copy(entries=base.entries+gone))
        compose.onNodeWithText("삭제앱").assertDoesNotExist();compose.onNodeWithText("등록한 앱 · 1개").assertExists();compose.onNodeWithText("등록 앱 1개 확인 완료").assertExists();compose.onNodeWithText("직접 확인할 앱",substring=true).assertDoesNotExist()
    }
    @Test fun advancedSettingsListsOpenSourceLicenses(){
        render("88-settings",model(page=Page.SETTINGS))
        compose.onNodeWithText("고급 설정").performScrollTo().performClick()
        compose.onNodeWithText("오픈소스 라이선스").performScrollTo().performClick()
        compose.onNodeWithText("BoringSSL · Apache License 2.0").assertExists()
        compose.onNodeWithText("AOSP ADB (pairing) · Apache License 2.0").performClick()
        compose.onNodeWithText("The Android Open Source Project",substring=true).assertExists()
    }
    private fun model(applied:Boolean=false,gate:Gate=Gate.READY,page:Page=Page.HOME):UiModel {
        val id=Identity("demo.weather",0,10792,listOf("demo"),1,1,1)
        val entry=Entry(id,"날씨",256,true,if(applied)TargetState.APPLIED else TargetState.NEEDS_REAPPLY_BOOT,1728000000000,"demo","demo",true,settlingVerified=applied)
        return UiModel(gate=gate,page=page,entries=listOf(entry),connected=true,freshPackages=setOf(id.packageName),notifications=true,compatibility="읽기 검사 완료")
    }
    private fun render(name:String,m:UiModel,hide:(String)->Unit={}) {
        controller.get().setContent { BlueDotApp(m,{}, {}, hide, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}) }
        compose.waitForIdle()
        val view=if(m.sharedOffer!=null)checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog().window).decorView else controller.get().window.decorView
        val image=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        compose.runOnIdle { view.draw(Canvas(image)) }
        check(image.width>100&&image.height>100)
        val dir=File(checkNotNull(System.getProperty("screenshotDir")));dir.mkdirs()
        File(dir,"$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
    }
    @Test @Config(qualifiers="ko-rKR-w360dp-h800dp-mdpi") fun ux107AutomaticAndProtectedAreSeparate(){
        val base=model(applied=true)
        val rows=(1..216).map{base.entries.single().copy(identity=base.entries.single().identity.copy(packageName="demo.$it"),label="날씨 $it")}
        val m=base.copy(entries=rows,backgroundWatch=true,watchRunning=true,usbDebugging=true,pendingReadPackages=setOf("demo.1","demo.2","demo.3"),freshPackages=rows.map{it.identity.packageName}.toSet())
        render("107-home-pending",m)
        compose.onNodeWithText("등록한 216개 중 213개 숨김 확인").assertExists()
        compose.onNodeWithText("앱을 닫아도 감시가 계속 확인해요.").assertExists()
        compose.onNodeWithText("이유 보기").assertDoesNotExist()
        compose.onNodeWithText("재적용").assertDoesNotExist()
        compose.onNodeWithText("상태 보기").performClick()
        compose.onNodeWithText("잠긴 앱과 관리에서 제외한 앱은 자동으로 바꾸지 않아요.").assertExists()
        compose.onNodeWithText("확인").performClick()
        render("107-home-protected",m.copy(entries=rows.dropLast(1)+rows.last().copy(state=TargetState.FAILED_ROLLBACK)))
        compose.onNodeWithText("등록한 216개 중 212개 숨김 확인").assertExists()
        compose.onNodeWithText("앱 3개 자동 확인 중").assertExists()
        compose.onNodeWithText("이유 보기").performClick()
        compose.onNodeWithText("날씨 216").assertExists()
    }
    @Test @Config(qualifiers="ko-rKR-w360dp-h800dp-mdpi") fun ux107WelcomeHasDemoAndExplicitOtherMethods(){
        var selected=""
        controller.get().setContent { BlueDotApp(model(gate=Gate.WELCOME).copy(shizukuInstalled=true),
            {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {selected="wifi"}, {}, {},introMethod={selected=it}) }
        val demo=compose.onNode(isToggleable() and hasText("파란 점 숨겨 보기"))
        demo.assertIsOff().performClick();demo.assertIsOn()
        compose.onNodeWithText("USB 케이블로 PC와 연결").assertDoesNotExist()
        compose.onNodeWithText("다른 연결 방법").performScrollTo().performClick()
        org.junit.Assert.assertEquals("",selected)
        compose.onNodeWithText("Shizuku로 연결").performScrollTo().performClick()
        org.junit.Assert.assertEquals("shizuku",selected)
        compose.onNodeWithText("USB 케이블로 PC와 연결").performScrollTo().performClick()
        org.junit.Assert.assertEquals("pc",selected)
        compose.onNodeWithText("Wi-Fi로 시작하기").performScrollTo().performClick()
        org.junit.Assert.assertEquals("wifi",selected)
    }
    @Test @Config(qualifiers="ko-rKR-w360dp-h800dp-mdpi") fun ux107FirstAddRequiresAnUnchangedExplicitChoice(){
        val rows=listOf(DiscoveredApp("demo.weather","날씨",10001,false,true,check=CandidateCheck.AVAILABLE),
            DiscoveredApp("demo.maps","지도",10001,false,true,check=CandidateCheck.AVAILABLE))
        val names=rows.map{it.packageName}
        val m=model(page=Page.PICK).copy(entries=emptyList(),discovered=rows,pickerRows=emptyList(),
            picked=names.toSet(),approvedGroups=listOf(names),query="other")
        val current=androidx.compose.runtime.mutableStateOf(m)
        var writes=0
        controller.get().setContent{BlueDotApp(current.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},addSelected={writes++})}
        fun open(){compose.onNodeWithText("선택한 앱 확인").performClick()}
        open()
        compose.onAllNodesWithText("날씨").onLast().assertExists()
        compose.onAllNodesWithText("지도").onLast().assertExists()
        compose.onNodeWithText("선택 바꾸기").performClick()
        org.junit.Assert.assertEquals(0,writes)
        open()
        compose.runOnIdle{current.value=m.copy(connected=false)}
        compose.onNodeWithText("앱 2개의 파란 점 숨기기").assertDoesNotExist()
        compose.runOnIdle{current.value=m}
        compose.onNodeWithText("앱 2개의 파란 점 숨기기").assertDoesNotExist()
        open()
        compose.onNodeWithText("앱 2개의 파란 점 숨기기").performClick()
        org.junit.Assert.assertEquals(1,writes)
    }
    @Test @Config(qualifiers="ko-rKR-w360dp-h800dp-mdpi") fun ux107HiddenDialogsDoNotReturnUninvited(){
        val m=model(applied=true).copy(updateCard="9.9.9",backgroundWatch=true,watchRunning=true,usbDebugging=true)
        val current=androidx.compose.runtime.mutableStateOf(m)
        controller.get().setContent{BlueDotApp(current.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("상태 보기").performScrollTo().performClick()
        compose.onNodeWithText("감시가 연결됐어요.").assertExists()
        compose.runOnIdle{current.value=m.copy(watchRunning=false)}
        compose.onNodeWithText("감시가 연결됐어요.").assertDoesNotExist()
        compose.runOnIdle{current.value=m}
        compose.onNodeWithText("감시가 연결됐어요.").assertDoesNotExist()
        compose.onNodeWithText("출시 페이지 열기").performScrollTo().performClick()
        compose.onNodeWithText("업데이트 전에 확인해 주세요").assertExists()
        compose.runOnIdle{current.value=m.copy(updateCard=null)}
        compose.onNodeWithText("업데이트 전에 확인해 주세요").assertDoesNotExist()
        compose.runOnIdle{current.value=m}
        compose.onNodeWithText("업데이트 전에 확인해 주세요").assertDoesNotExist()
    }
    @Test @Config(qualifiers="ko-rKR-w360dp-h800dp-mdpi") fun ux107WelcomePreview(){
        render("107-welcome",model(gate=Gate.WELCOME))
    }
    @Test @Config(qualifiers="ko-rKR-w360dp-h800dp-mdpi") fun ux107MissingPickerHelpFollowsActualConnection(){
        val m=model(page=Page.PICK).copy(entries=emptyList())
        render("107-picker",m)
        compose.onNodeWithText("찾는 앱이 안 보여요").performClick()
        compose.onNodeWithText("‘정확한 위치’를 이미 허용한 앱만 숨길 수 있어요. 새로 권한을 줄 필요는 없어요.").assertExists()
        compose.onNodeWithText("목록으로 돌아가기").performClick()
        render("107-picker-disconnected",m.copy(connected=false))
        compose.onNodeWithText("연결 설정 열기").assertExists()
        compose.onNodeWithText("조건에 맞는 앱이 없어요.").assertDoesNotExist()
        render("107-picker-record-error",m.copy(journalProblem=true))
        compose.onNodeWithText("복원 기록을 확인하지 못했어요").assertExists()
        compose.onNodeWithText("연결 설정 열기").assertDoesNotExist()
    }
    @Test @Config(qualifiers="ko-rKR-w360dp-h800dp-mdpi") fun ux107UpgradeReadsSettingsWithoutClaimingRecovery(){
        val m=model(applied=true).copy(afterUpdate=true,backgroundWatch=false,watchStarting=false,watchRunning=false)
        val close=compose.onNodeWithContentDescription("업데이트 안내 닫기")
        val link=compose.onNodeWithText("설정 요약 보기")
        for (v in listOf(m.copy(backgroundWatch=true,watchStarting=true),m.copy(lastCheckFailed=true),
            m.copy(firmwareNotice=true),m.copy(pairingExpired=true),m.copy(rechecking=true),
            m.copy(scopePending=true),m.copy(readRetryInterrupted=true),
            m.copy(entries=listOf(m.entries.single().copy(restoreRequested=true))))){
            assertFalse(v.showUpgrade(HomeOverview(v),360,800,1f))
        }
        render("128-upgrade-alert",m.copy(journalProblem=true,entries=emptyList()))
        link.assertDoesNotExist()
        compose.onNodeWithText("기록 다시 확인").assertExists()
        render("128-upgrade",m)
        close.assertHasClickAction()
        compose.onNode(hasText("백그라운드 감시") and hasText("꺼짐")).assertDoesNotExist()
        link.performScrollTo().performClick()
        compose.onNode(hasText("백그라운드 감시") and hasText("꺼짐")).assertExists()
        compose.onNode(hasText("앱을 열 때 자동 재적용") and hasText("켜짐")).assertExists()
        compose.onNodeWithText("감시가 정상적으로 연결됐어요.").assertDoesNotExist()
        compose.onNodeWithText("확인했어요").performScrollTo().performClick()
        compose.onNode(hasText("백그라운드 감시") and hasText("꺼짐")).assertDoesNotExist()
    }
    @Test fun summaryBodyHasRealCountAndNoFalseSuccess(){
        val m=model(applied=true).copy(afterUpdate=true,backgroundWatch=true,watchRunning=false,autoReapply=false)
        controller.get().setContent { androidx.compose.material3.MaterialTheme { UpgradeSummary(m,true,{}) } }
        compose.onNode(hasText("등록한 앱") and hasText("1개")).assertExists()
        compose.onNode(hasText("앱을 열 때 자동 재적용") and hasText("꺼짐")).assertExists()
        compose.onNodeWithText("백그라운드 감시 연결을 확인하지 못했어요").assertExists()
        compose.onNodeWithText("감시가 정상적으로 연결됐어요.").assertDoesNotExist()
    }
    @Test @Config(qualifiers="ko-rKR-w320dp-h780dp-xxhdpi",fontScale=2f)
    fun ux109UpgradeLargeKorean()=upgradeLayout("ko")
    @Test @Config(qualifiers="en-rUS-w320dp-h780dp-night-xxhdpi",fontScale=2f)
    fun ux109UpgradeLargeEnglish()=upgradeLayout("en")
    @Test @Config(qualifiers="ko-rKR-w360dp-h800dp-mdpi",fontScale=1.5f)
    fun ux109UpgradeMediumKorean()=upgradeLayout("ko-medium")
    @Test @Config(qualifiers="de-w320dp-h780dp-xxhdpi",fontScale=2f)
    fun ux109UpgradeLargeGerman()=upgradeLayout("de")
    @Test @Config(qualifiers="es-w320dp-h780dp-xxhdpi",fontScale=2f)
    fun ux109UpgradeLargeSpanish()=upgradeLayout("es")
    @Test @Config(qualifiers="hi-w320dp-h780dp-xxhdpi",fontScale=2f)
    fun ux109UpgradeLargeHindi()=upgradeLayout("hi")
    @Test @Config(qualifiers="ja-w320dp-h780dp-xxhdpi",fontScale=2f)
    fun ux109UpgradeLargeJapanese()=upgradeLayout("ja")
    @Test @Config(qualifiers="pt-rBR-w320dp-h780dp-xxhdpi",fontScale=2f)
    fun ux109UpgradeLargePortuguese()=upgradeLayout("pt-rBR")
    @Test @Config(qualifiers="zh-rCN-w320dp-h780dp-xxhdpi",fontScale=2f)
    fun ux109UpgradeLargeSimplifiedChinese()=upgradeLayout("zh-rCN")
    @Test @Config(qualifiers="zh-rTW-w320dp-h780dp-xxhdpi",fontScale=2f)
    fun ux109UpgradeLargeTraditionalChinese()=upgradeLayout("zh-rTW")
    @Test @Config(qualifiers="in-rID-w320dp-h780dp-xxhdpi",fontScale=2f)
    fun ux109UpgradeLargeIndonesian()=upgradeLayout("in-rID")
    private fun upgradeLayout(name:String){
        val ctx=controller.get()
        val m=model(applied=true).copy(afterUpdate=true,backgroundWatch=true,watchRunning=true,usbDebugging=true)
        render("128-upgrade-$name",m)
        fun node(label:String)=compose.onNode(hasText(UiText.text(ctx,label)) and hasAnyAncestor(isDialog()),useUnmergedTree=true)
        val dims=ctx.resources.configuration
        if(!m.showUpgrade(HomeOverview(m),dims.screenWidthDp,dims.screenHeightDp,dims.fontScale)){
            compose.onNodeWithText(UiText.text(ctx,"설정 요약 보기")).assertDoesNotExist()
        }else{
            compose.onNodeWithContentDescription(UiText.text(ctx,"업데이트 안내 닫기")).assertHasClickAction()
        }
        render("128-version-$name",m.copy(page=Page.SETTINGS,afterUpdate=false))
        compose.onNodeWithText(UiText.text(ctx,"버전")).performScrollTo().assertIsDisplayed().performClick()
        for(label in listOf("설정 요약","등록한 앱","앱을 열 때 자동 재적용","백그라운드 감시","닫기")){
            val n=node(label).performScrollTo().assertIsDisplayed().fetchSemanticsNode()
            val layout=mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            n.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(layout)
            val result=layout.single()
            assertFalse(label,result.didOverflowHeight)
            for(i in 0 until result.lineCount)assertTrue(label,result.getLineRight(i)<=result.size.width+1)
        }
        compose.onNodeWithText(UiText.text(ctx,"닫기")).performClick()
        node("설정 요약").assertDoesNotExist()
    }
    @Test @Config(qualifiers="ko-rKR-w320dp-h720dp-mdpi",fontScale=1.5f) fun ux107UpdateCancelKeepsPageClosed(){
        var opened=false
        controller.get().setContent{BlueDotApp(model(applied=true).copy(updateCard="9.9.9"),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},openUpdate={opened=true})}
        compose.onNodeWithText("출시 페이지 열기").performScrollTo().performClick()
        compose.onNodeWithText("앱이나 데이터를 지우지 마세요. 원래 설정으로 되돌릴 기록도 사라져요.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("나중에").assertIsDisplayed().performClick()
        compose.onNodeWithText("업데이트 전에 확인해 주세요").assertDoesNotExist()
        assertFalse(opened)
    }
    @Test @Config(qualifiers="ko-rKR-w360dp-h800dp-mdpi") fun ux107NotificationWaitsForTapAndUsesSavedTag(){
        val app=controller.get().application
        val prefs=app.getSharedPreferences("update-check",0)
        prefs.edit().putBoolean("enabled",true).putString("latestTag","9.9.9").commit()
        val intent=android.content.Intent(app,UpdateGuideActivity::class.java).setAction(UpdateCheck.PREVIEW).putExtra("tag","88.0.0")
        val activity=Robolectric.buildActivity(UpdateGuideActivity::class.java,intent).setup().visible()
        try{
            compose.waitUntil(10000){
                shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithText("GitHub에서 보기").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("bluedotOFF 9.9.9").assertExists()
            org.junit.Assert.assertNull(shadowOf(app).nextStartedActivity)
            compose.onNodeWithText("GitHub에서 보기").performClick()
            org.junit.Assert.assertEquals(UpdateCheck.Release("9.9.9").page,shadowOf(app).nextStartedActivity.dataString)
        }finally{activity.pause().stop().destroy();prefs.edit().clear().commit()}
    }
    @Test fun welcome(){render("01-welcome",model(gate=Gate.WELCOME));compose.onNodeWithText("Wi-Fi로 시작하기").assertExists()}
    @Test fun stoppedBackend(){render("03-backend-not-running",model(gate=Gate.NOT_RUNNING));compose.onNodeWithText("연결 설정 열기").assertExists();compose.onNodeWithText("진단 정보 복사 및 보내기").assertExists()}
    @Test fun welcomeAndCheckingHaveNoDiagnosticsButton(){for(gate in listOf(Gate.WELCOME,Gate.CHECKING)){render("diag-${gate.name.lowercase()}",model(gate=gate));compose.onNodeWithText("진단 정보 복사 및 보내기").assertDoesNotExist()}}
    @Test fun registeredOnlyReadDoesNotClaimToScanAllInstalledApps(){
        render("85-registered-only",model(gate=Gate.CHECKING).copy(checkingRegistered=true,scanProgress=ScanProgress(10,52)))
        compose.onNodeWithText("등록한 앱의 상태를 확인하고 있어요").assertExists()
        compose.onNodeWithText("10 / 52개 앱 확인 · 19%").assertExists()
    }
    @Test fun compatibilityChecking(){render("04-compatibility",model(gate=Gate.CHECKING));compose.onNodeWithText("기기를 확인하고 있어요").assertExists()}
    @Test fun blueHome(){render("05-blue-home",model());compose.onNodeWithText("앱 추가").assertExists()}
    @Test fun scopeChoiceDoesNotRewindProgressDuringFinalRead(){render("81-scope-final-read",model(gate=Gate.CHECKING).copy(scopeResolved=true));compose.onNodeWithText("앱 선택   3 / 3").assertExists();compose.onNodeWithText("관리 방법   2 / 3").assertDoesNotExist()}
    @Test @Config(qualifiers="ko-rKR-w640dp-h320dp-land-mdpi",fontScale=2f)
    fun compactProgressStillReachesTheLastInstruction(){
        render("compact-progress",model().copy(busy=true))
        compose.onNodeWithText("일부 앱은 Android가",substring=true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("적용하고 안전하게 확인하고 있어요").performScrollTo().assertIsDisplayed()
    }
    @Test fun applying(){render("06-applying",model().copy(busy=true));compose.onNodeWithText("적용하고 안전하게 확인하고 있어요").assertExists();compose.onNodeWithText("끝날 때까지 이 화면을 열어 두세요. 앱을 나가면 남은 앱은 바꾸지 않아요.").assertExists()}
    @Test fun appliedHome(){render("07-applied-system-theme",model(applied=true));compose.onNodeWithText("모두 숨겨졌어요").assertExists()}
    @Test fun cachedHomeNamesLastResult(){
        render("126-cached-last-result",model(applied=true).copy(connected=false,freshPackages=emptySet()))
        compose.onNodeWithText("지난번엔 모두 숨겨졌어요").assertExists()
        compose.onNodeWithText("등록 앱 1개").assertExists()
        compose.onNodeWithText("모두 숨겨졌어요").assertDoesNotExist()
    }
    @Test fun interruptedRestoreIsNotPresentedAsAutomaticallyApplied(){
        val base=model(applied=true);val entry=base.entries.single().copy(restoreRequested=true)
        val message="복원을 완료하지 못했어요. 이 앱의 자동 재적용은 중지했어요."
        render("restore-requested-home",base.copy(entries=listOf(entry)))
        compose.onNodeWithText("모두 숨겨졌어요").assertDoesNotExist();compose.onNodeWithText("직접 확인할 앱",substring=true).assertExists()
        render("restore-requested-detail",base.copy(page=Page.DETAIL,selected=entry.identity.packageName,entries=listOf(entry)))
        compose.onNodeWithText(message).assertExists();compose.onNodeWithText("적용 중").assertDoesNotExist()
    }
    @Test fun successfulHideUsesHomeSummaryAndRetainsClosureWarnings(){
        val base=model(applied=true)
        val done=BatchOutcome(true,listOf(BatchResult("demo.weather",base.entries.single())),base.entries,emptyList())
        render("24-home-applied",base.copy(completion=done))
        compose.onNodeWithText(done.summary()).assertDoesNotExist()
        compose.onNodeWithText("등록 앱 1개 확인 완료").assertExists()
        compose.onNodeWithText("설정 변경 연결").assertDoesNotExist()
        render("24-home-closure-warning",base.copy(completion=done.copy(cleanupWarning="연결 종료 확인 필요"),wirelessWarning="연결 종료 확인 필요"))
        compose.onNodeWithText("연결 종료 확인 필요").assertExists()
    }
    private fun captureDialog(name:String){
        compose.waitForIdle()
        val view=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog().window).decorView
        val bitmap=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        compose.runOnIdle{view.draw(Canvas(bitmap))}
        File(checkNotNull(System.getProperty("screenshotDir")),"$name.png").outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
        bitmap.recycle()
    }
    @Test fun settingsNotificationStatusSharesTheTitleRowAndRecoveryLivesInAdvanced(){
        render("24-settings",model(page=Page.SETTINGS).copy(notifications=true,autoManagement=true,automaticReady=true))
        // Reapply reminders are a switch that shows its own state; the connection status row is gone.
        compose.onNode(androidx.compose.ui.test.isToggleable()and androidx.compose.ui.test.hasText("재적용 알림")).assertIsOn()
        compose.onNodeWithText("연결 관리").assertDoesNotExist();compose.onNodeWithText("앱 삭제 전 모두 복원").assertDoesNotExist()
        compose.onNodeWithText("선택할 수 있는 앱").assertExists()
        compose.onNodeWithText("읽기 전용으로 다시 확인").assertDoesNotExist()
        compose.onNodeWithText("고급 설정").performScrollTo().performClick()
        compose.onNodeWithText("읽기 전용으로 다시 확인").performScrollTo().assertExists()
    }
    @Test fun reapply(){render("08-reapply",model(page=Page.REAPPLY));compose.onNodeWithText("모두 재적용").assertExists()}
    @Test @Config(qualifiers="ko-rKR-w412dp-h915dp-night-xxhdpi") fun dark(){render("09-dark",model(applied=true))}
    @Test @Config(qualifiers="ko-rKR-w960dp-h750dp-xhdpi") fun fold(){render("10-fold-wide",model(applied=true))}
    private val notice="선택한 앱은 지금 복원할 수 없어요. 홈의 ‘등록한 앱’에서 앱을 하나씩 눌러 상태를 확인해주세요."
    /** The notice is drawn in the system theme's colours (not inverted) and closes as soon as it is tapped. */
    private fun noticeShot(name:String){
        compose.mainClock.autoAdvance=false
        controller.get().setContent { BlueDotApp(model(applied=true).copy(notice=notice),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}) }
        // Layout-driven changes (the measured navigation height) need idle passes between frames.
        repeat(4){compose.mainClock.advanceTimeBy(250);compose.waitForIdle()}
        compose.onNodeWithText(notice).assertExists()
        // The notice sits above the bottom navigation instead of covering it.
        val noticeBottom=compose.onNodeWithText(notice).getBoundsInRoot().bottom;val navTop=compose.onNodeWithText("기록").getBoundsInRoot().top
        assertTrue("notice $noticeBottom nav $navTop",noticeBottom<=navTop)
        val view=controller.get().window.decorView
        val image=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888);compose.runOnIdle{view.draw(Canvas(image))}
        val dir=File(checkNotNull(System.getProperty("screenshotDir")));dir.mkdirs()
        File(dir,"$name.png").outputStream().use{check(image.compress(Bitmap.CompressFormat.PNG,100,it))}
    }
    @Test fun noticeUsesTheLightThemeAndClosesOnTap(){
        noticeShot("92-notice-light")
        compose.onNodeWithText(notice).performClick();compose.mainClock.advanceTimeBy(1000)
        compose.onNodeWithText(notice).assertDoesNotExist()
    }
    @Test @Config(qualifiers="ko-rKR-w412dp-h915dp-night-xxhdpi") fun noticeUsesTheDarkTheme(){noticeShot("92-notice-dark")}
    /** On pages with pinned bottom buttons the notice sits above those buttons too (large font, small screen). */
    @Test @Config(qualifiers="ko-rKR-w360dp-h640dp-xhdpi") fun noticeSitsAboveThePageButtons(){
        org.robolectric.RuntimeEnvironment.setFontScale(1.5f)
        compose.mainClock.autoAdvance=false
        controller.get().setContent { BlueDotApp(model(page=Page.RESTORE,applied=true).copy(homePicked=setOf("demo.weather"),notice=notice),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}) }
        repeat(4){compose.mainClock.advanceTimeBy(250);compose.waitForIdle()}
        val noticeBottom=compose.onNodeWithText(notice).getBoundsInRoot().bottom;val buttonTop=compose.onNodeWithText("1개 복원").getBoundsInRoot().top
        assertTrue("notice $noticeBottom button $buttonTop",noticeBottom<=buttonTop)
    }
    @Test fun autoBlockerOpensACenteredGuideInsteadOfASnackbar(){
        controller.get().setContent { BlueDotApp(model(applied=true).copy(notice=app.bluedotoff.adb.AutoBlocker.MESSAGE),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}) }
        compose.waitForIdle()
        compose.onNodeWithText(app.bluedotoff.adb.AutoBlocker.TITLE).assertExists();compose.onNodeWithText("보안 설정 열기").assertExists();compose.onNodeWithText("닫기").assertExists()
        compose.onNodeWithText("자동 차단 끄기",substring=true).assertExists()
        val view=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog().window).decorView
        val image=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888);compose.runOnIdle{view.draw(Canvas(image))}
        File(checkNotNull(System.getProperty("screenshotDir")).also{File(it).mkdirs()},"87-auto-blocker-dialog.png").outputStream().use{check(image.compress(Bitmap.CompressFormat.PNG,100,it))}
    }
    @Test fun aRefusedHomeCheckOffersSecuritySettingsAndAnotherConnectionOption(){
        val m=model(applied=true).copy(automaticReady=true,wifiConnected=true,connected=false,compatibility=app.bluedotoff.adb.AutoBlocker.MESSAGE)
        var security=0;var connection=0
        controller.get().setContent { BlueDotApp(m,{}, {}, {}, {}, {}, {}, {connection++}, {}, {}, {}, {}, {}, {}, {}, {},openSecurity={security++}) }
        compose.onNodeWithText(app.bluedotoff.adb.AutoBlocker.TITLE).assertExists()
        compose.onNodeWithText("보안 설정 열기").performClick()
        compose.onNodeWithText("연결 준비").performClick()
        assertTrue(security==1&&connection==1)
    }
    /** 1.2.1: a user who started from a PC without wireless pairing is told to run the PC command again (Home card,
     *  Settings) and can open the steps with the command. */
    @Test fun pcOnlyUserGetsThePcWayBackOnHomeAndInSettings(){
        val m=model(applied=true).copy(backgroundWatch=true,watchAcknowledged=true,watchRunning=false,usbDebugging=true,pcOnly=true)
        var opened=0
        render("93-pc-home-stopped",m)
        compose.onNodeWithText("다시 켜려면 PC에서 bluedotOFF 시작 명령을 다시 실행해주세요.").assertExists()
        compose.onNodeWithText("마지막 확인 기준").assertExists()
        // History asks for the PC command, not wireless debugging (DeepSeek review 2026-10-22).
        controller.get().setContent{BlueDotApp(m.copy(page=Page.HISTORY,connected=false,automaticReady=false),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("PC에서 bluedotOFF를 다시 시작해주세요.").assertExists()
        compose.onNodeWithText("현재 기록을 확인하려면 무선 디버깅으로 연결해 주세요.").assertDoesNotExist()
        controller.get().setContent{BlueDotApp(m.copy(page=Page.SETTINGS),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},pcStart={opened++})}
        compose.onNodeWithText("PC에서 시작했어요. 재부팅이나 업데이트 뒤에는 PC에서 시작 명령을 다시 실행해주세요.").performScrollTo().assertExists()
        compose.waitForIdle()
        val view=controller.get().window.decorView
        val image=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888);compose.runOnIdle{view.draw(Canvas(image))}
        File(checkNotNull(System.getProperty("screenshotDir")).also{File(it).mkdirs()},"93-pc-settings.png").outputStream().use{check(image.compress(Bitmap.CompressFormat.PNG,100,it))}
        // Settings no longer has the link (owner 2026-10-21); the stopped-watch card on Home offers it.
        compose.onNodeWithText("PC로 시작하는 방법").assertDoesNotExist()
        controller.get().setContent{BlueDotApp(m,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},pcStart={opened++})}
        compose.onNodeWithText("PC로 시작하는 방법").performScrollTo().performClick();org.junit.Assert.assertEquals(1,opened)
        ScopeDialogs.pcStart(controller.get())
        compose.onNodeWithText(app.bluedotoff.adb.PcStart.WINDOWS).assertExists();compose.onNodeWithText(app.bluedotoff.adb.PcStart.MAC).assertDoesNotExist()
        compose.onNodeWithText("명령 복사").assertExists();compose.onNodeWithText("명령이 안 될 때").assertExists();compose.onNodeWithText("PC로 안내 보내기").assertExists()
        captureDialog("93-pc-dialog")
        compose.onNodeWithText("Mac").performScrollTo().performClick()
        compose.onNodeWithText(app.bluedotoff.adb.PcStart.MAC).assertExists();compose.onNodeWithText(app.bluedotoff.adb.PcStart.WINDOWS).assertDoesNotExist()
        org.junit.Assert.assertTrue(app.bluedotoff.adb.PcStart.mac(controller.get()))
    }
    /** A Wi-Fi user whose watch stopped may have no Wi-Fi right now: the Home card offers the PC way too. */
    @Test fun wifiUserWithStoppedWatchIsOfferedThePc(){
        render("94-wifi-home-stopped",model(applied=true).copy(backgroundWatch=true,watchAcknowledged=true,watchRunning=false,usbDebugging=true))
        compose.onNodeWithText("다시 켜려면 Wi-Fi에 연결",substring=true).assertExists()
        compose.onNodeWithText("Wi-Fi가 없나요? PC로 시작하기").assertExists()
    }
    @Test fun notificationDenied(){render("11-notifications-denied",model(page=Page.SETTINGS).copy(notifications=false));compose.onNode(androidx.compose.ui.test.isToggleable()and androidx.compose.ui.test.hasText("재적용 알림")).assertIsOff()}
    @Test fun unsupported(){render("12-unsupported",model(gate=Gate.UNSUPPORTED));compose.onNodeWithText("이 기기는 지원하지 않아요").assertExists();compose.onNodeWithText("bluedotOFF 적용").assertDoesNotExist();compose.onNodeWithText("진단 정보 복사 및 보내기").assertExists()}
    @Test fun compatibilityPass(){render("13-ready",model().copy(entries=emptyList()));compose.onNodeWithText("파란 점을 숨길 앱을 골라 주세요").assertExists();compose.onNodeWithText("등록한 앱 · 0개").assertDoesNotExist()}
    @Test fun pickerAndSharedUid(){val e=model().entries.single();val s=Snapshot(e.identity,"날씨",listOf(e.identity.packageName,"shared.peer"),true,true,true,false,0x80301,0x301,0,4,4,false);render("14-picker-shared",model(page=Page.PICK).copy(candidates=listOf(s)));compose.onNodeWithText("다른 앱과 묶여 있어요 · 함께 선택돼요").assertExists();compose.onNodeWithText("현재 적용할 수 없는 앱",substring=true).assertDoesNotExist();compose.onNodeWithText("0개 추가").assertIsNotEnabled()}
    @Test fun cachedAppliedIsNotDisplayedAsVerified(){render("17-cached-stale",model(applied=true).copy(connected=false,freshPackages=emptySet()));compose.onNodeWithText("Blue Dot\nbluedotOFF 적용 중").assertDoesNotExist();compose.onNodeWithText("지난번 숨김 확인").assertExists()}
    @Test fun multiSelectionSurvivesQueryAndReturn(){val m=model(page=Page.PICK);val id=m.entries.single().identity;val a=Snapshot(id,"날씨",listOf(id.packageName),true,true,true,false,0x80301,0x301,0,4,4,false);render("18-multiselect",m.copy(candidates=listOf(a),picked=setOf(id.packageName),query="no match",historyAvailable=true));compose.onNodeWithText("선택한 앱 확인").assertIsEnabled();compose.onNodeWithText("이전에 고른 앱 1개").assertExists();compose.onNodeWithText("목록 밖에 1개 선택됨").assertExists();compose.onNodeWithText("선택한 앱을 등록하고 파란 위치 표시를 숨겨요.").assertExists()}
    @Test fun safeDetail(){val e=model().entries.single();val s=Snapshot(e.identity,"날씨",listOf(e.identity.packageName),true,true,true,false,0x80301,0x301,0,4,4,false);render("15-safe-detail",model(page=Page.DETAIL).copy(selected=e.identity.packageName,candidates=listOf(s)));compose.onNodeWithText("bluedotOFF 재적용").assertIsEnabled()}
    @Test fun sharedUidDetailBlocksHide(){val e=model().entries.single();val s=Snapshot(e.identity,"날씨",listOf(e.identity.packageName,"shared.peer"),true,true,true,false,0x80301,0x301,0,4,4,false);render("16-blocked-detail",model(page=Page.DETAIL).copy(selected=e.identity.packageName,candidates=listOf(s)));compose.onNodeWithText("bluedotOFF 재적용").assertIsNotEnabled()}
    @Test fun singletonUnverifiedShowsExactReason(){val e=model().entries.single();val s=Snapshot(e.identity,"카카오맵",listOf(e.identity.packageName),true,true,true,false,0x300,0x300,0,4,4,false,sharedUserId="daum.uid.shared");render("31-singleton-unverified",model(page=Page.DETAIL).copy(selected=e.identity.packageName,candidates=listOf(s)));compose.onNodeWithText(BlockReason.SINGLETON_UNVERIFIED.message).assertExists();compose.onNodeWithText("bluedotOFF 재적용").assertIsNotEnabled()}
    @Test fun coreUidShowsSpecificReason(){val m=history().copy(entries=emptyList(),historyView=HistoryView.ALL);render("32-core-reason",m.copy(discovered=m.discovered.map{it.copy(uid=1000,block=BlockReason.CORE_UID.message)}));compose.onNodeWithText(BlockReason.CORE_UID.message).assertExists();compose.onNodeWithText("숨기기").assertDoesNotExist()}
    @Test fun persistentShowsSpecificReason(){val m=history().copy(entries=emptyList(),historyView=HistoryView.ALL);render("33-persistent-reason",m.copy(discovered=m.discovered.map{it.copy(block=BlockReason.PERSISTENT_CORE.message)}));compose.onNodeWithText(BlockReason.PERSISTENT_CORE.message).assertExists();compose.onNodeWithText("숨기기").assertDoesNotExist()}
    @Test fun verifiedSingletonHistoryInlineAction(){var called="";val m=history().copy(entries=emptyList());render("34-singleton-inline",m.copy(discovered=m.discovered.map{it.copy(label="카카오맵",sharedUserId="daum.uid.shared",uidClass=UidClass.SINGLETON_SHARED_USER,indicatorHint=FineIndicatorHint.SENSITIVE)})){called=it};compose.onNodeWithText("숨기기").performClick();assert(called=="demo.weather");compose.onNodeWithText("최근 위치 사용").assertExists()}
    @Test fun reviewStateNeverOffersHideOrRestore(){val m=model(page=Page.DETAIL);val e=m.entries.single().copy(state=TargetState.NEEDS_REVIEW,sharedUserId="test.shared",error=OwnershipChangedException().message!!);val s=Snapshot(e.identity,"날씨",listOf(e.identity.packageName),true,true,true,false,0x200,0x300,0,4,4,false,sharedUserId="test.shared",singletonVerified=true);render("35-peer-change-review",m.copy(selected=e.identity.packageName,entries=listOf(e),candidates=listOf(s)));compose.onNodeWithText(e.error).assertExists();compose.onNodeWithText("bluedotOFF 재적용").assertDoesNotExist();compose.onNodeWithText("숨김 해제 · 원래 상태로 복원").assertDoesNotExist()}
    @Test fun peerReviewHistoryHasNoInlineWriteAction(){val m=history().let{it.copy(entries=it.entries.map{e->e.copy(state=TargetState.SHARED_UID_CHANGED)})};render("36-history-peer-review",m);compose.onNodeWithText("앱 묶음 변경 · 확인 필요").assertExists();compose.onNodeWithText("숨기기").assertDoesNotExist()}
    @Test fun unclassifiedReviewDoesNotClaimTheGroupChangedOrOfferToHide(){
        val m=history().let{it.copy(entries=it.entries.map{e->e.copy(state=TargetState.NEEDS_REVIEW)})}
        controller.get().setContent{BlueDotApp(m,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("확인 필요").assertExists()
        compose.onNodeWithText("앱 묶음 변경 · 확인 필요").assertDoesNotExist()
        compose.onNodeWithText("숨기기").assertDoesNotExist()
    }
    @Test fun osSensitivityResetHasAccurateReapplyAction(){val m=history().copy(entries=history().entries.map{it.copy(state=TargetState.NEEDS_REAPPLY_POLICY)});render("37-os-policy-reapply",m);compose.onNodeWithText("표시 설정 변경 · 재적용 필요").assertExists();compose.onNodeWithText("재적용").assertIsEnabled();compose.onNodeWithText("bluedotOFF 적용 중 ✓").assertDoesNotExist()}
    private fun history(applied:Boolean=false)=model(applied=applied,page=Page.HISTORY).let{m->m.copy(discovered=listOf(DiscoveredApp(m.entries.single().identity.packageName,"날씨",10792,launcher=true,access=LocationAccess(fine=System.currentTimeMillis()))),historyAvailable=true)}
    /** Tapping an app in History opens its detail page; the header has a refresh button. */
    @Test fun historyRowOpensTheAppAndCanBeRefreshed(){
        var opened="";var refreshed=false
        controller.get().setContent{BlueDotApp(history(true),{}, {opened=it}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},refreshHistory={refreshed=true})}
        compose.waitForIdle()
        compose.onNodeWithText("날씨").performClick();org.junit.Assert.assertEquals("demo.weather",opened)
        compose.onNodeWithContentDescription("다시 확인").performClick();org.junit.Assert.assertTrue(refreshed)
    }
    @Test fun hiddenHistoryShowsVerifiedCheck(){render("19-history-hidden",history(true));compose.onNodeWithText("bluedotOFF 적용 중 ✓").assertExists();compose.onNodeWithText("숨기기").assertDoesNotExist()}
    @Test fun unhiddenHistoryDirectActionStaysInline(){var called="";val m=history().copy(entries=emptyList());render("20-history-action",m){called=it};compose.onNodeWithText("숨기기").performClick();assert(called=="demo.weather");compose.onNodeWithText("최근 위치 사용").assertExists()}
    @Test fun allHistoryUnsupportedStillVisibleWithoutAction(){val m=history().copy(entries=emptyList());render("21-history-core",m.copy(historyView=HistoryView.ALL,discovered=m.discovered.map{it.copy(uid=1000,block="지원되지 않는 시스템 구성요소")}));compose.onNodeWithText("지원되지 않는 시스템 구성요소").assertExists();compose.onNodeWithText("숨기기").assertDoesNotExist()}
    @Test fun historyUpdateOffersReapply(){val m=history();render("22-history-update",m.copy(entries=m.entries.map{it.copy(state=TargetState.NEEDS_REAPPLY_UPDATE)}));compose.onNodeWithText("업데이트 · 재적용 필요").assertExists();compose.onNodeWithText("재적용").assertIsEnabled()}
    @Test fun historyFailureUsesTopSummaryAndNotSuccess(){val results=listOf(BatchResult("demo.weather",error="권한 상태 확인 필요"));val m=history().copy(entries=emptyList(),batchResults=results,completion=BatchOutcome(true,results,emptyList(),emptyList(),error="권한 상태 확인 필요"));render("26-history-failure",m);compose.onNodeWithText("권한 상태 확인 필요").assertExists();compose.onNodeWithText("날씨: 권한 상태 확인 필요").assertDoesNotExist();compose.onNodeWithText("bluedotOFF 적용 중 ✓").assertDoesNotExist()}
    @Test fun emptyHistory(){render("24-history-empty",model(page=Page.HISTORY).copy(entries=emptyList(),historyAvailable=true));compose.onNodeWithText("최근 위치 사용 기록이 없어요.").assertExists()}
    @Test fun homeBatchRestoreSelection(){val m=model(page=Page.RESTORE,applied=true).copy(homePicked=setOf("demo.weather"));render("25-home-batch-restore",m);compose.onNodeWithText("1개 복원").assertIsEnabled();compose.onNodeWithText("앱 검색").assertExists();compose.onNodeWithText("전체 선택").assertExists()}
    private fun densePicker()=model(page=Page.PICK).copy(entries=emptyList(),pickerView=PickerView.ADVANCED,historyAvailable=true,discovered=listOf("날씨","Google","날씨날씨","미세미세","카카오맵","지도","당근","위치 정보를 사용하는 이름이 긴 앱","기본 지도","대기 환경").mapIndexed{i,label->DiscoveredApp("demo.location.$i",label,11000+i,launcher=true,hasLocationDeclaration=true,indicator=IndicatorAssessment(IndicatorEligibility.STRONG_CANDIDATE))})
    @Test fun pickerClassificationAndNoDaemon(){val apps=listOf(DiscoveredApp("user.app","사용자 앱",10000,launcher=true,indicator=IndicatorAssessment(IndicatorEligibility.STRONG_CANDIDATE)),DiscoveredApp("system.app","기본 지도",10001,true,true,indicator=IndicatorAssessment(IndicatorEligibility.STRONG_CANDIDATE)),DiscoveredApp("daemon.app","보이지 않을 서비스",10002));render("26-picker-filters",model(page=Page.PICK).copy(discovered=apps,filter=AppFilter.PREINSTALLED));compose.onNodeWithText("기본 지도").assertExists();compose.onNodeWithText("사용자 앱").assertDoesNotExist();compose.onNodeWithText("보이지 않을 서비스").assertDoesNotExist();render("73-picker-compact",densePicker())}
    @Test fun scopeLevelControlsInvisibleSystemAppsAndSettingsShortcut(){
        val regular=DiscoveredApp("test.map","기본 지도",10001,true,true,hasLocationDeclaration=true)
        val core=DiscoveredApp("test.core","내부 서비스",1000,uidClass=UidClass.CORE_UID,block="‘정확한 위치’를 허용한 앱만 숨길 수 있어요.")
        val system=DiscoveredApp("test.system","시스템 위치 도우미",10002,true,false,check=CandidateCheck.AVAILABLE)
        render("81-picker-normal",model(page=Page.PICK).copy(entries=emptyList(),applicationScope=ApplicationScope.NORMAL,discovered=listOf(regular,core,system)))
        compose.onNodeWithText("기본 지도").assertExists();compose.onNodeWithText("내부 서비스").assertDoesNotExist()
        render("81-picker-all",model(page=Page.PICK).copy(entries=emptyList(),applicationScope=ApplicationScope.ALL,discovered=listOf(regular,core,system)))
        // The whole scope lists apps without a launcher icon; apps that cannot be changed are no longer listed.
        compose.onNodeWithText("시스템 위치 도우미").assertExists();compose.onNodeWithText("내부 서비스").assertDoesNotExist()
        compose.onNodeWithText("신뢰하는 앱 선택").assertDoesNotExist()
        var called=false
        controller.get().setContent{BlueDotApp(model(page=Page.SETTINGS),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},scopeChange={called=true})}
        // The scope name opens the scope choice; there is no separate button any more.
        compose.onNodeWithText("적용 범위 변경").assertDoesNotExist()
        compose.onNode(hasText("시스템 앱 포함") and hasClickAction()).performScrollTo().performClick();org.junit.Assert.assertTrue(called)
    }
    @Test fun settingsShowsScopeAndCurrentLevelOnTheSameLine(){
        render("82-scope-settings",model(page=Page.SETTINGS).copy(applicationScope=ApplicationScope.ALL))
        val heading=compose.onNodeWithText("선택할 수 있는 앱",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
        val level=compose.onNodeWithText("시스템 앱 포함",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(kotlin.math.abs(heading.center.y-level.center.y)<2f)
        org.junit.Assert.assertTrue(heading.right<=level.left)
        // "›" after the blue name says it opens something (owner 2026-10-22: no "…을 누르면" sentence any more).
        compose.onNode(hasText("선택할 수 있는 앱") and hasText("시스템 앱 포함") and hasText(" ›") and hasClickAction()).assertExists()
        compose.onNodeWithText("전체 적용을 누르면 적용 범위를 변경할 수 있어요.").assertDoesNotExist()
    }
    /** The 'turn off wireless debugging' hint after a success is for wireless connections only, not the watch (USB). */
    @Test fun successHintToTurnOffWirelessIsNotShownWithBackgroundWatch(){
        val m=model(applied=true).copy(successToken=1)
        render("94-success-wireless",m);compose.onNodeWithText("무선 디버깅 끄기").assertExists()
        render("94-success-watch",m.copy(backgroundWatch=true,watchRunning=true,usbDebugging=true));compose.onNodeWithText("무선 디버깅 끄기").assertDoesNotExist()
    }
    /** Settings: no 'turn off' while wireless debugging is off, and no second way into setup (Home has it). Owner 2026-10-21. */
    @Test fun settingsShowsNoTurnOffOrSetupButtonWhileDisconnected(){
        render("95-settings-disconnected",model(page=Page.SETTINGS).copy(connected=false))
        compose.onNodeWithText("무선 디버깅 끄기").assertDoesNotExist();compose.onNodeWithText("연결 설정 열기").assertDoesNotExist()
    }
    @Test fun settingsExitShortcutInvokesCallbackWithoutLosingResult(){var opened=false;val m=model(applied=true,page=Page.SETTINGS);controller.get().setContent{BlueDotApp(m,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},wirelessExit={opened=true})};compose.onNodeWithText("무선 디버깅 끄기").performScrollTo().performClick();org.junit.Assert.assertTrue(opened);org.junit.Assert.assertTrue(m.entries.single().settlingVerified)}
    @Test fun automaticManagementRequiresConfirmationAndCancelDoesNotGrant(){
        val requests=mutableListOf<Boolean>();val m=model(page=Page.SETTINGS)
        controller.get().setContent{BlueDotApp(m,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},managementChanged={requests+=it})}
        compose.onNodeWithText("무선 디버깅 자동 관리").performClick();org.junit.Assert.assertTrue(requests.isEmpty())
        compose.onNodeWithText("취소").performClick();org.junit.Assert.assertTrue(requests.isEmpty())
        compose.onNodeWithText("무선 디버깅 자동 관리").performClick();compose.onNodeWithText("자동 관리 사용").performClick()
        org.junit.Assert.assertEquals(listOf(true),requests)
    }
    @Test @Config(qualifiers="ko-rKR-w960dp-h750dp-xhdpi") fun automaticSettingsFoldWide(){render("73-settings-wide",model(page=Page.SETTINGS).copy(autoManagement=true,autoPermission=true));render("73-picker-compact-wide",densePicker())}
    @Test @Config(qualifiers="ko-rKR-w412dp-h915dp-xxhdpi",fontScale=1.5f) fun automaticSettingsLargeFont(){render("73-settings-large",model(page=Page.SETTINGS));render("73-picker-compact-large",densePicker())}
    @Test @Config(qualifiers="ko-rKR-w412dp-h915dp-night-xxhdpi") fun historyDark(){render("27-history-dark",history(true))}
    @Test @Config(qualifiers="ko-rKR-w960dp-h750dp-xhdpi") fun historyWide(){render("28-history-wide",history())}
    private fun noisyHistory()=history().copy(entries=emptyList()).let{m->m.copy(discovered=m.discovered+listOf(
        DiscoveredApp("android","Android 시스템",1000,true,false,LocationAccess(fine=System.currentTimeMillis()+1000),block="핵심 시스템 UID · 적용 불가"),
        DiscoveredApp("gms.service","Google Play 서비스",10002,true,false,LocationAccess(fine=System.currentTimeMillis()+2000),indicatorHint=FineIndicatorHint.NON_SENSITIVE)))}
    @Test fun defaultHistoryHidesServiceNoise(){render("29-history-apps",noisyHistory());compose.onNodeWithText("날씨").assertExists();compose.onNodeWithText("Google Play 서비스").assertDoesNotExist();compose.onNodeWithText("Android 시스템").assertDoesNotExist();compose.onNodeWithText("전체 위치 사용").assertExists()}
    @Test fun allHistoryPreservesRecordsWithoutOfferingInapplicableHide(){render("30-history-all",noisyHistory().copy(historyView=HistoryView.ALL));compose.onNodeWithText("Google Play 서비스").assertExists();compose.onNodeWithText("Android 시스템").assertExists();compose.onAllNodesWithText("숨기기").assertCountEquals(1)}
    @Test fun historyViewSwitchChangesActualRows(){
        val state=androidx.compose.runtime.mutableStateOf(noisyHistory())
        controller.get().setContent{BlueDotApp(state.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},historyViewChanged={state.value=state.value.copy(historyView=it)})}
        compose.onNodeWithText("Android 시스템").assertDoesNotExist()
        compose.onNodeWithText("전체 위치 사용").performClick()
        compose.onNodeWithText("Android 시스템").assertExists()
        compose.onNodeWithText("앱 기록").performClick()
        compose.onNodeWithText("Android 시스템").assertDoesNotExist()
    }
    @Test fun reapplyHistoryFiltersFailuresAndOneApp(){
        val now=System.currentTimeMillis()
        val m=history().copy(historyView=HistoryView.REAPPLY,reapplyHistory=listOf(
            ReapplyHistoryItem("ok","demo.weather","날씨",now,true,ReapplySource.APP_OPEN),
            ReapplyHistoryItem("bad","demo.maps","지도",now-60_000,false,ReapplySource.MANUAL),
            ReapplyHistoryItem("bad2","demo.bus","버스",now-120_000,false,ReapplySource.BACKGROUND)
        ))
        render("93-reapply-history-filter",m)
        compose.onNodeWithText("실패만").performClick();compose.waitForIdle()
        compose.onNodeWithText("날씨").assertDoesNotExist();compose.onNodeWithText("지도").assertExists();compose.onNodeWithText("버스").assertExists()
        compose.onNode(hasSetTextAction()).performTextInput("버스");compose.waitForIdle()
        compose.onNodeWithText("지도").assertDoesNotExist();compose.onAllNodesWithText("버스").assertCountEquals(2)
        compose.onNodeWithText("실패만").performClick();compose.onNode(hasSetTextAction()).performTextReplacement("없는앱");compose.waitForIdle()
        compose.onNodeWithText("조건에 맞는 기록이 없어요.").assertExists()
    }
    @Test fun reapplyHistoryHasItsOwnRowsAndNoLocationOrAdbCopy(){
        val now=System.currentTimeMillis()
        val m=history().copy(historyView=HistoryView.REAPPLY,connected=false,automaticReady=false,historyAvailable=false,reapplyHistory=listOf(
            ReapplyHistoryItem("recent","demo.weather","날씨",now,true,ReapplySource.APP_OPEN),
            ReapplyHistoryItem("older","demo.maps","지도",now-60_000,false,ReapplySource.MANUAL)
        ))
        render("92-reapply-history",m)
        compose.onAllNodesWithText("재적용 기록").assertCountEquals(2)
        compose.onNodeWithText("날씨").assertExists();compose.onNodeWithText("demo.weather").assertDoesNotExist()
        compose.onNodeWithText("재적용 완료 · ${ReapplySource.APP_OPEN.label} · 방금 전").assertExists()
        compose.onNodeWithText("재적용 실패 · ${ReapplySource.MANUAL.label} · 1분 전").assertExists()
        compose.onNodeWithText("현재 기록을 확인하려면 무선 디버깅으로 연결해 주세요.").assertDoesNotExist()
        compose.onNodeWithText("최근 위치를 쓴 앱이에요. 시스템 서비스까지 보려면 ‘전체 위치 사용’을 누르세요.").assertDoesNotExist()
    }
    @Test fun reapplyHistoryEmptyMessageAndRefreshCannotDuplicate(){
        val m=history().copy(historyView=HistoryView.REAPPLY,reapplyHistory=emptyList(),rechecking=true)
        render("92-reapply-empty",m)
        compose.onNodeWithText("아직 재적용 기록이 없어요.").assertExists()
        compose.onNodeWithContentDescription("다시 확인").assertIsNotEnabled()
    }
    @Test fun reapplyHistoryCanRefreshWithoutAdbConnection(){
        var refreshed=false
        val m=history().copy(historyView=HistoryView.REAPPLY,connected=false,automaticReady=false)
        controller.get().setContent{BlueDotApp(m,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},refreshHistory={refreshed=true})}
        compose.onNodeWithContentDescription("다시 확인").assertIsEnabled().performClick()
        org.junit.Assert.assertTrue(refreshed)
    }
    @Test fun pullingDownTheEmptyOfflineHistoryRefreshesOnce(){
        var refreshes=0
        val m=history().copy(historyView=HistoryView.REAPPLY,connected=false,automaticReady=false,reapplyHistory=emptyList())
        controller.get().setContent{BlueDotApp(m,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},refreshHistory={refreshes++})}
        compose.onRoot().performTouchInput { swipeDown(startY=height*0.5f,endY=height*0.8f,durationMillis=600) }
        compose.waitForIdle()
        assertTrue("Pull refresh should call the local callback once",refreshes==1)
    }
    @Test fun importedHistoryUsesKnownAppNamesWithoutAnotherScan(){
        val m=history().copy(historyView=HistoryView.REAPPLY,discovered=listOf(DiscoveredApp("demo.weather","날씨",12000)),
            reapplyHistory=listOf(ReapplyHistoryItem("legacy","demo.weather","demo.weather",System.currentTimeMillis(),true,ReapplySource.BACKGROUND)))
        controller.get().setContent{BlueDotApp(m,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.onNodeWithText("날씨").assertExists();compose.onNodeWithText("demo.weather").assertDoesNotExist()
    }

    @Test fun excludedRestoreExplainsBlockAndRoutesToExcludedWithoutStarting(){
        val base=model(applied=true,page=Page.SETTINGS)
        val excluded=base.entries.single().copy(state=TargetState.FAILED_ROLLBACK,managementExcluded=true,managementRevision=1)
        var opens=0;var starts=0
        controller.get().setContent{BlueDotApp(base.copy(entries=listOf(excluded)),{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
            beforeUninstall={starts++},openExcluded={opens++})}
        compose.onNodeWithText("앱 삭제 전 복원").performScrollTo().performClick()
        compose.mainClock.advanceTimeBy(6000)
        compose.onNodeWithText("관리에서 제외한 앱 1개의 복원을 먼저 확인해 주세요.").assertExists()
        compose.onNodeWithText("아직 bluedotOFF를 삭제하지 마세요.").assertExists()
        compose.onNodeWithText("홈의 ‘앱 복원’",substring=true).assertDoesNotExist()
        compose.onNodeWithText("복원 시작").assertDoesNotExist()
        compose.onNodeWithText("제외한 앱 보기").performClick()
        compose.waitForIdle()
        assertTrue(opens==1&&starts==0)
    }
    @Test fun homeRestoreCountExcludesHiddenAndMissingRecords(){
        val base=model(applied=true)
        val one=base.entries.single()
        val excluded=one.copy(identity=one.identity.copy(packageName="demo.hold"),state=TargetState.FAILED_ROLLBACK,managementExcluded=true,managementRevision=1)
        val missing=one.copy(identity=one.identity.copy(packageName="demo.gone"),state=TargetState.MISSING_TARGET)
        render("106-restore-count",base.copy(entries=listOf(one,excluded,missing)))
        compose.onNodeWithText("앱 복원").assertIsDisplayed().performClick()
        compose.onNodeWithText("모두 복원").performClick()
        compose.onNodeWithText("등록한 1개 앱을 원래 표시 상태로 복원할까요?").assertExists()
        compose.onNodeWithText("관리에서 제외한 앱 1개는 이번 복원에 포함되지 않아요.").assertExists()
    }
    @Test fun lateReadFailureHasPersistentWarningAndCannotOfferUninstall(){
        render("106-uninstall-read-error",model(page=Page.SETTINGS).copy(entries=emptyList(),journalProblem=true,showUninstallReadError=true))
        compose.mainClock.advanceTimeBy(6000)
        compose.onNodeWithText("앱 데이터를 지우거나 앱을 삭제하지 마세요.",substring=true).assertExists()
        compose.onNodeWithText("앱 정보 열기").assertDoesNotExist()
        compose.onNodeWithText("복원 시작").assertDoesNotExist()
    }
    @Test fun staleUninstallSuccessCannotOverrideNewExclusion(){
        val base=model(applied=true)
        val e=base.entries.single().copy(state=TargetState.NEEDS_REVIEW,managementExcluded=true,managementRevision=1)
        render("106-stale-exclusion",base.copy(entries=listOf(e),uninstallCheck=0))
        compose.onNodeWithText("앱 정보 열기").assertDoesNotExist()
        compose.onNodeWithText("제외한 앱 보기").assertExists()
    }
    @Test fun failedCleanupNamesStoppedControls(){
        render("106-uninstall-partial",model(applied=true).copy(backgroundWatch=false,autoManagement=false,uninstallCheck=1))
        compose.onNodeWithText("감시와 무선 디버깅 자동 관리가 꺼져 있어요.",substring=true).assertExists()
    }

    @Test fun historyOnlyShowsAnErrorAfterARealFailure(){
        val m=model(page=Page.HISTORY).copy(connected=true,historyAvailable=false,historyReadFailed=false)
        render("128-before-history",m)
        compose.onNodeWithText("사용 기록을 확인하지 못했어요.").assertDoesNotExist()
        compose.onNodeWithText("최근 위치 사용 기록이 없어요.").assertDoesNotExist()
        render("128-failed-history",m.copy(historyReadFailed=true))
        compose.onNodeWithText("사용 기록을 확인하지 못했어요.").assertExists()
        compose.onNodeWithText("다시 확인").assertIsEnabled().assertHasClickAction()
        render("128-empty-history",m.copy(historyAvailable=true,discovered=emptyList()))
        compose.onNodeWithText("사용 기록을 확인하지 못했어요.").assertDoesNotExist()
        compose.onNodeWithText("최근 위치 사용 기록이 없어요.").assertExists()
    }
}
