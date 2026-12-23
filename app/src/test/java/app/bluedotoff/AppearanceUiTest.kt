package app.bluedotoff

import androidx.compose.runtime.*
import org.junit.Assert.assertEquals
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
@Config(sdk=[34],qualifiers="ko-rKR-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppearanceUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var controller: ActivityController<ComponentActivity>
    @Before fun create() { controller=Robolectric.buildActivity(ComponentActivity::class.java).setup().visible() }
    @After fun destroy() {
        val content=controller.get().findViewById<ViewGroup>(android.R.id.content)
        for(i in 0 until content.childCount)(content.getChildAt(i) as? ComposeView)?.disposeComposition()
        content.removeAllViews();controller.pause().stop().destroy();shadowOf(Looper.getMainLooper()).idle()
    }

    private fun model(applied:Boolean=false,gate:Gate=Gate.READY,page:Page=Page.HOME):UiModel {
        val id=Identity("demo.weather",0,10792,listOf("demo"),1,1,1)
        val entry=Entry(id,"날씨",256,true,if(applied)TargetState.APPLIED else TargetState.NEEDS_REAPPLY_BOOT,1728000000000,"demo","demo",true,settlingVerified=applied)
        return UiModel(gate=gate,page=page,entries=listOf(entry),connected=true,freshPackages=setOf(id.packageName),notifications=true,compatibility="읽기 검사 완료")
    }

    private fun save(name: String,dialog:Boolean=false) {
        compose.waitForIdle()
        val view = if(dialog)checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog().window).decorView
            else controller.get().findViewById<ViewGroup>(android.R.id.content)
        val image = Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        compose.runOnIdle { view.draw(Canvas(image)) }
        val dir=File(checkNotNull(System.getProperty("screenshotDir")));dir.mkdirs()
        val prefix=if(name.startsWith("120-")||name.startsWith("123-")||name.startsWith("124-")||name.startsWith("128-")) "" else "117-"
        File(dir,"$prefix$name.png").outputStream().use{check(image.compress(Bitmap.CompressFormat.PNG,100,it))}
        image.recycle()
    }

    @Test fun adaptiveLaunchersHaveDistinctFestiveArtwork() {
        fun draw(id:Int, name:String):Bitmap {
            val icon = requireNotNull(controller.get().getDrawable(id))
            assertTrue(icon is android.graphics.drawable.AdaptiveIconDrawable)
            val image=Bitmap.createBitmap(216,216,Bitmap.Config.ARGB_8888)
            icon.setBounds(0,0,216,216)
            icon.draw(Canvas(image))
            val dir=File(checkNotNull(System.getProperty("screenshotDir")));dir.mkdirs()
            File(dir,"117-icon-$name.png").outputStream().use{check(image.compress(Bitmap.CompressFormat.PNG,100,it))}
            return image
        }
        val normal=draw(R.mipmap.ic_launcher,"regular")
        val santa=draw(R.mipmap.ic_launcher_christmas,"christmas")
        assertFalse(normal.sameAs(santa))
        normal.recycle()
        santa.recycle()
    }

    private fun sample(): UiModel {
        val m = model()
        val apps = listOf("동네지도","지하철","날씨","건강 기록","나침반","우리 동네","달리기","등산 지도","택시 호출","주차 위치","지도","기차")
        val entries=apps.mapIndexed { i,label ->
            val base=model(i>1).entries.first()
            base.copy(label=label,identity=base.identity.copy(packageName="demo.app$i"))
        }
        return m.copy(entries=entries,backgroundWatch=true,watchRunning=true,
            freshPackages=entries.map{it.identity.packageName}.toSet(),lastCheckedAt=System.currentTimeMillis())
    }

    private fun present(style:Appearance, m:State<UiModel>, reapply:()->Unit={}) {
        controller.get().setContent {
            CompositionLocalProvider(LocalAppearance provides style){
                key(m.value.entries.size) { BlueDotApp(m.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},openReapplyReview=reapply) }
            }
        }
        compose.waitForIdle()
    }

    @Test @Config(qualifiers="ko-rKR-w392dp-h854dp-xhdpi")
    fun illustratedDay()=illustratedStates("light")
    @Test @Config(qualifiers="ko-rKR-w392dp-h854dp-night-xhdpi")
    fun illustratedNight()=illustratedStates("dark")

    private fun illustratedStates(mode:String){
        val a=Appearance(controller.get())
        a.choose(HomeStyle.SEA)
        val ready=sample()
        val hidden=ready.copy(entries=ready.entries.map{it.copy(state=TargetState.APPLIED,settlingVerified=true)})
        val now=System.currentTimeMillis()
        val apps=listOf(2,0,3).mapIndexed{i,index->
            val e=hidden.entries[index]
            DiscoveredApp(e.identity.packageName,e.label,10834+index,launcher=true,
                access=LocationAccess(fine=now-listOf(3L,8L,24L)[i]*60000))
        }
        val m=mutableStateOf(ready)
        present(a,m)
        for(style in listOf(HomeStyle.SEA,HomeStyle.CAT)){
            compose.runOnIdle{ a.choose(style) }
            for((tag,state) in listOf(
                "returned" to ready,"hidden" to hidden,"refresh" to ready.copy(rechecking=true),
                "checking" to ready.copy(pendingReadPackages=ready.entries.take(2).map{it.identity.packageName}.toSet()),
                "offline" to hidden.copy(connected=false,automaticReady=false,backgroundWatch=false,
                    watchRunning=false,wifiConnected=false,compatibility="Wi-Fi에 연결해주세요."),
                "recent" to hidden.copy(discovered=apps,historyAvailable=true),
                "empty" to hidden.copy(entries=emptyList(),backgroundWatch=false,watchRunning=false)
            )){
                compose.runOnIdle{m.value=state}
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(3400)
                compose.waitForIdle()
                compose.onNodeWithText(HomeOverview(state).headline,useUnmergedTree=true).assertExists()
                compose.onNodeWithText("앱 추가").assertExists()
                if(tag=="recent")compose.onAllNodesWithText("위치 사용",substring=true)[0].assertHasClickAction()
                if(tag=="refresh"){
                    compose.onAllNodesWithText("재적용 필요 · 마지막 확인 기준").assertCountEquals(2)
                    compose.onNodeWithText("다시 적용할 앱 2개").assertDoesNotExist()
                }
                if(tag=="checking"){
                    compose.onNodeWithText("앱 2개를 확인하고 있어요").assertExists()
                    compose.onNodeWithText("앱을 닫아도 감시가 계속 확인해요.").assertExists()
                    compose.onNodeWithText("다시 적용할 앱 2개").assertDoesNotExist()
                }
                if(tag=="returned")compose.onNodeWithText("작동 중").assertIsDisplayed().assertHasClickAction()
                if(tag=="returned")compose.onNodeWithText("다시 적용할 앱 2개").assertHasClickAction()
                save("123-$mode-${style.id}-$tag")
            }
        }
    }

    @Test @Config(qualifiers="ko-rKR-w392dp-h854dp-xhdpi")
    fun illustratedActions(){
        val a=Appearance(controller.get())
        a.choose(HomeStyle.CAT)
        val base=sample()
        val entries=base.entries.map{it.copy(state=TargetState.APPLIED,settlingVerified=true)}
        val now=System.currentTimeMillis()
        val apps=entries.take(4).mapIndexed{i,e->
            DiscoveredApp(e.identity.packageName,"사용 기록 $i",10334+i,launcher=true,
                access=LocationAccess(fine=now-(i+1)*60000L))
        }
        val live=base.copy(entries=entries,discovered=apps,historyAvailable=true)
        var state by mutableStateOf(live)
        var destination:Page?=null
        controller.get().setContent{
            CompositionLocalProvider(LocalAppearance provides a){
                BlueDotApp(state,{destination=it},{},{},{},{},{},{},{},{},{},{},{},{},{},{},{})
            }
        }
        compose.onNodeWithContentDescription("설정").assertDoesNotExist()
        compose.onNodeWithText("설정").assertIsDisplayed().performClick()
        compose.runOnIdle{assertEquals(Page.SETTINGS,destination)}
        compose.onNodeWithText("사용 기록 2").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle{assertEquals(Page.HISTORY,destination)}
        compose.onNodeWithText("사용 기록 3").assertDoesNotExist()
        for(style in listOf(HomeStyle.CAT,HomeStyle.SEA)){
            compose.runOnIdle { a.choose(style);state=base.copy(entries=emptyList(),backgroundWatch=false,watchRunning=false) }
            compose.onNodeWithText("위치 권한이나 앱의 사용 기록은 바꾸지 않아요.").assertExists()
            compose.onNodeWithText("앱 추가").assertHasClickAction().assertIsDisplayed()
            compose.runOnIdle{state=live.copy(journalProblem=true)}
            compose.onNodeWithText("앱 추가").assertDoesNotExist()
            compose.onNodeWithText("기록 다시 확인").assertHasClickAction()
        }
    }

    @Test fun homeRefreshStaysAtTopAndSettingsInBottomBar() {
        val appearance=Appearance(controller.get())
        val live=model(applied=true).copy(lastCheckedAt=System.currentTimeMillis())
        val previous=live.copy(connected=false,automaticReady=false,freshPackages=emptySet())
        var state by mutableStateOf(live)
        var checks=0
        var destination:Page?=null
        controller.get().setContent {
            CompositionLocalProvider(LocalAppearance provides appearance) {
                BlueDotApp(state,{destination=it},{},{},{},{},{},{},{},{},{},{},{},{},{},{},recheck={checks++})
            }
        }
        for((index,style) in HomeStyle.entries.withIndex()){
            for(screen in listOf(previous,live)){
                compose.runOnIdle{appearance.choose(style);state=screen;destination=null}
                compose.onNodeWithContentDescription("설정").assertDoesNotExist()
                val refresh=compose.onNodeWithContentDescription("다시 확인").assertIsDisplayed()
                val settings=compose.onNodeWithText("설정").assertIsDisplayed()
                val header=refresh.fetchSemanticsNode().boundsInRoot.center
                val tab=settings.fetchSemanticsNode().boundsInRoot.center
                assertTrue(header.x>300 && header.y<90 && tab.x>245 && tab.y>700)
                if(screen.connected)refresh.assertIsEnabled().performClick() else refresh.assertIsNotEnabled()
                settings.performClick()
                compose.runOnIdle {
                    assertEquals(Page.SETTINGS,destination)
                    assertEquals(if(screen.connected)index+1 else index,checks)
                }
            }
            compose.runOnIdle{state=live.copy(entries=emptyList())}
            compose.onNodeWithContentDescription("다시 확인").assertDoesNotExist()
        }
    }

    @Test @Config(qualifiers="ko-rKR-w320dp-h660dp-night-mdpi",fontScale=1.6f)
    fun illustratedNarrow()=checkSky("narrow")
    @Test @Config(qualifiers="ko-rKR-w480dp-h960dp-mdpi",fontScale=1.3f)
    fun illustratedBroad()=checkSky("broad")

    private fun checkSky(label:String){
        val a=Appearance(controller.get())
        a.choose(HomeStyle.SEA)
        val ready=sample()
        val hidden=ready.copy(entries=ready.entries.map{it.copy(state=TargetState.APPLIED,settlingVerified=true)})
        val state=mutableStateOf(ready)
        present(a,state)
        for((tag,model) in listOf("returned" to ready,"hidden" to hidden)){
            compose.runOnIdle{state.value=model}
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(3400)
            compose.waitForIdle()
            compose.onNodeWithText(HomeOverview(model).headline,useUnmergedTree=true).assertIsDisplayed()
            save("123-$label-sea-$tag")
        }
        compose.runOnIdle{state.value=hidden.copy(entries=emptyList(),watchRunning=false,backgroundWatch=false)}
        compose.onNodeWithText("앱 복원").assertDoesNotExist()
        compose.onNodeWithText("앱 추가").performScrollTo().assertIsDisplayed()
        compose.runOnIdle{state.value=hidden}
        val restore=compose.onNodeWithText("앱 복원")
        if(label=="narrow")restore.performScrollTo() // On taller screens this is a pinned button.
        restore.assertIsDisplayed().assertHasClickAction()
    }

    // The window excludes the space used by the system bars. Check before scrolling,
    // otherwise even a button entirely behind the two pinned actions would pass.
    @Test @Config(qualifiers="ko-rKR-w411dp-h912dp-night-mdpi",fontScale=1.5f)
    fun offlineAfterUpdateLargeCat()=offlineAfterUpdate(HomeStyle.CAT,"large")
    @Test @Config(qualifiers="ko-rKR-w411dp-h912dp-night-mdpi",fontScale=1.5f)
    fun offlineAfterUpdateLargeSea()=offlineAfterUpdate(HomeStyle.SEA,"large")
    @Test @Config(qualifiers="ko-rKR-w392dp-h812dp-mdpi",fontScale=1.5f)
    fun offlineAfterUpdateShortCat()=offlineAfterUpdate(HomeStyle.CAT,"short")
    @Test @Config(qualifiers="ko-rKR-w411dp-h912dp-night-mdpi",fontScale=1.5f)
    fun offlineAfterUpdateManySea()=offlineAfterUpdate(HomeStyle.SEA,"many")
    @Test @Config(qualifiers="ko-rKR-w411dp-h912dp-night-mdpi",fontScale=1.5f)
    fun offlineAfterUpdateManyCat()=offlineAfterUpdate(HomeStyle.CAT,"many")
    @Test @Config(qualifiers="ko-rKR-w320dp-h640dp-night-mdpi",fontScale=2f)
    fun offlineAfterUpdateSmallCat()=offlineAfterUpdate(HomeStyle.CAT,"small")

    @Test @Config(qualifiers="ko-rKR-w392dp-h812dp-mdpi",fontScale=1.5f)
    fun offlineAfterUpdateShortSea()=offlineAfterUpdate(HomeStyle.SEA,"short")
    @Test @Config(qualifiers="ko-rKR-w392dp-h812dp-night-mdpi",fontScale=1.5f)
    fun offlineAfterUpdateEveningSea()=offlineAfterUpdate(HomeStyle.SEA,"evening")
    @Test @Config(qualifiers="ko-rKR-w392dp-h812dp-night-mdpi",fontScale=1.25f)
    fun offlineAfterUpdateMediumCat()=offlineAfterUpdate(HomeStyle.CAT,"medium")

    @Test fun offlineArtworkRequiresAnIntactPreviousCheck(){
        val last=model(true).copy(connected=false,automaticReady=false)
        assertTrue(last.canShowLastSea(HomeOverview(last)))
        val entry=last.entries.single()
        for(problem in listOf(last.copy(journalProblem=true),last.copy(readRetryInterrupted=true),
            last.copy(lastCheckFailed=true),last.copy(rechecking=true),last.copy(entries=emptyList()),
            last.copy(connected=true),last.copy(busy=true),
            last.copy(firmwareNotice=true),last.copy(pairingExpired=true),last.copy(backgroundWatch=true),
            last.copy(entries=listOf(entry.copy(settlingVerified=false))),
            last.copy(entries=listOf(entry.copy(restoreRequested=true))),
            last.copy(entries=listOf(entry.copy(state=TargetState.NEEDS_REVIEW))),
            last.copy(entries=listOf(entry.copy(state=TargetState.FAILED_ROLLBACK)))))
            assertFalse(problem.canShowLastSea(HomeOverview(problem)))
    }

    @Test @Config(qualifiers="en-rUS-w320dp-h640dp-mdpi",fontScale=2f)
    fun englishLargeActionsRemainReachable(){
        val c=controller.get()
        val a=Appearance(c)
        a.choose(HomeStyle.CAT)
        val state=mutableStateOf(model(true).copy(connected=false,afterUpdate=true,automaticReady=false,
            wifiConnected=false,compatibility="Wi-Fi에 연결해주세요."))
        present(a,state)
        for(style in listOf(HomeStyle.CAT,HomeStyle.SEA)){
            compose.runOnIdle { a.choose(style) }
            for(label in listOf("연결 준비","앱 추가","앱 복원")){
                val action=compose.onNodeWithText(UiText.text(c,label)).performScrollTo().assertIsDisplayed().assertHasClickAction()
                val button=action.fetchSemanticsNode()
                assertTrue(button.boundsInRoot.height>=button.size.height-1)
            }
            save("124-english-${style.id}")
        }
    }

    @Test @Config(qualifiers="ko-rKR-w392dp-h812dp-mdpi",fontScale=1.5f)
    fun offlineUpgradeWithWarnings()=upgradeWarnings(false)
    @Test @Config(qualifiers="en-rUS-w392dp-h812dp-night-mdpi",fontScale=1.5f)
    fun offlineUpgradeWithEnglish()=upgradeWarnings(true)

    private fun upgradeWarnings(english:Boolean){
        val c=controller.get()
        val a=Appearance(c)
        a.choose(HomeStyle.CAT)
        val offline=model(true).copy(connected=false,afterUpdate=true,automaticReady=false,
            wifiConnected=false,lastCheckedAt=System.currentTimeMillis()-3600000L,compatibility="Wi-Fi에 연결해주세요.")
        val hint=offline.copy(compatibility=app.bluedotoff.adb.AutoBlocker.CONNECTION_HINT,
            automaticReady=true,wifiConnected=true)
        val cases=if(english) listOf("en" to offline) else listOf(
            "failed" to offline.copy(lastCheckFailed=true),"hint" to hint,
            "partial" to offline.copy(entries=offline.entries.map{it.copy(settlingVerified=false)}))
        val state=mutableStateOf(offline)
        controller.get().setContent {
            CompositionLocalProvider(LocalAppearance provides a){
                key(a.style, state.value) {
                    BlueDotApp(state.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
                }
            }
        }
        for(style in listOf(HomeStyle.CAT,HomeStyle.SEA)){
            for((name,data) in cases){
                compose.runOnIdle{a.choose(style);state.value=data}
                compose.mainClock.advanceTimeBy(3200)
                compose.waitForIdle()
                if(!english && name!="hint")assertFalse(data.canShowLastSea(HomeOverview(data)))
                save("124-warning-$name-${style.id}")
                val button=compose.onNodeWithText(UiText.text(c,"연결 준비")).assertHasClickAction().fetchSemanticsNode()
                assertTrue("$style $name: ${button.boundsInRoot} vs ${button.size}",
                    button.boundsInRoot.height>=button.size.height-1)
                if(name=="hint"){
                    compose.onNodeWithText("보안 설정 열기").assertExists().assertIsEnabled()
                    compose.onNodeWithText(data.compatibility).assertExists()
                }
                if(english || name=="partial")compose.onNodeWithText(UiText.text(c,"앱 복원")).performScrollTo().assertIsDisplayed()
                val restore=compose.onNodeWithText(UiText.text(c,"앱 복원")).fetchSemanticsNode().boundsInRoot
                val add=compose.onNodeWithText(UiText.text(c,"앱 추가")).fetchSemanticsNode().boundsInRoot
                assertTrue(restore.right<=add.left || add.bottom<=restore.top)
            }
        }
    }

    private fun offlineAfterUpdate(style:HomeStyle,tag:String){
        val a=Appearance(controller.get())
        a.choose(style)
        val source=sample()
        val entries=List(if(tag in listOf("many","short","evening","medium"))220 else 12){i->
            val entry=source.entries[i%source.entries.size]
            entry.copy(identity=entry.identity.copy(packageName="demo.app$i"),state=TargetState.APPLIED,settlingVerified=true)
        }
        val offline=source.copy(entries=entries,freshPackages=entries.map{it.identity.packageName}.toSet(),
            connected=false,automaticReady=false,backgroundWatch=false,watchRunning=false,afterUpdate=true,
            lastCheckedAt=System.currentTimeMillis()-6*3600000L,wifiConnected=false,compatibility="Wi-Fi에 연결해주세요.")
        var setup=0
        var screen by mutableStateOf(offline)
        controller.get().setContent {
            CompositionLocalProvider(LocalAppearance provides a){
                BlueDotApp(screen,{}, {}, {}, {}, {}, {}, {setup++}, {}, {}, {}, {}, {}, {}, {}, {},
                    dismissUpgrade={screen=screen.copy(afterUpdate=false)})
            }
        }
        compose.waitForIdle()
        assertEquals(HomeScene.IDLE,homeScene(offline))
        val close=compose.onNodeWithContentDescription("업데이트 안내 닫기")
        if(tag=="small")close.assertDoesNotExist() else close.assertHasClickAction()
        compose.onNodeWithText("모두 숨겨졌어요").assertDoesNotExist()
        compose.onNodeWithText("지난번엔 모두 숨겨졌어요").assertExists()
        compose.onNodeWithText("등록 앱 ${entries.size}개").assertExists()
        val action=compose.onNodeWithText("연결 준비")
        val add=compose.onNodeWithText("앱 추가")
        val restore=compose.onNodeWithText("앱 복원")
        save("128-$tag-${style.id}-upgrade")
        if(tag!="small"){
            val button=action.fetchSemanticsNode()
            val bounds=button.boundsInRoot
            assertTrue("visible=$bounds size=${button.size}",bounds.height>=button.size.height-1 && bounds.height>=48)
            assertTrue(bounds.bottom<=minOf(add.fetchSemanticsNode().boundsInRoot.top,restore.fetchSemanticsNode().boundsInRoot.top))
            add.assertIsDisplayed().assertHasClickAction()
            restore.assertIsDisplayed().assertHasClickAction()
        }else{
            action.performScrollTo()
            save("128-$tag-${style.id}-scrolled")
        }
        action.assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle{assertEquals(1,setup)}
        if(tag=="small"){
            add.performScrollTo().assertIsDisplayed().assertHasClickAction()
            restore.performScrollTo().assertIsDisplayed().assertHasClickAction()
        }else{
            close.performScrollTo().performClick()
            close.assertDoesNotExist()
            action.assertIsDisplayed().assertIsEnabled()
            save("128-$tag-${style.id}-dismissed")
        }
    }

    private fun connectionPlacement(tag:String){
        val a=Appearance(controller.get())
        a.choose(HomeStyle.SEA)
        val source=sample()
        val offline=source.copy(entries=source.entries.map{it.copy(state=TargetState.APPLIED,settlingVerified=true)},
            connected=false,automaticReady=false,backgroundWatch=false,watchRunning=false,
            wifiConnected=false,compatibility="Wi-Fi에 연결해주세요.")
        var m by mutableStateOf(offline)
        var setup=0
        var security=0
        controller.get().setContent {
            CompositionLocalProvider(LocalAppearance provides a){
                BlueDotApp(m,{}, {}, {}, {}, {}, {}, {setup++}, {}, {}, {}, {}, {}, {}, {}, {},openSecurity={security++})
            }
        }
        val guide="설정을 변경하려면 연결이 필요해요"
        fun y(label:String)=compose.onNodeWithText(label,useUnmergedTree=true).fetchSemanticsNode().positionInRoot.y
        for(style in HomeStyle.entries){
            compose.runOnIdle { a.choose(style) }
            compose.waitForIdle()
            val summary=HomeOverview(offline).headline
            val guideY=y(guide)
            assertTrue("ordinary help follows the status for $style",guideY>y(summary))
            save("123-$tag-${style.id}")
            val previous=setup
            compose.onNodeWithText("연결 준비").performScrollTo().assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(previous+1,setup) }
        }
        compose.runOnIdle { m=offline.copy(automaticReady=true) }
        compose.onNodeWithText(guide).assertDoesNotExist()
        compose.runOnIdle { m=offline.copy(connected=true) }
        compose.onNodeWithText(guide).assertDoesNotExist()
        compose.runOnIdle { m=offline.copy(journalProblem=true) }
        compose.onNodeWithText(guide).assertDoesNotExist()
        compose.onNodeWithText("복원 기록을 확인하지 못했어요").assertExists()
        compose.runOnIdle { m=offline.copy(compatibility=app.bluedotoff.adb.AutoBlocker.MESSAGE,wifiConnected=true) }
        compose.onNodeWithText(guide).assertDoesNotExist()
        compose.onNodeWithText("보안 설정 열기").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1,security) }
        val hint=offline.copy(compatibility=app.bluedotoff.adb.AutoBlocker.CONNECTION_HINT,
            automaticReady=true,wifiConnected=true)
        compose.runOnIdle { m=hint }
        compose.onNodeWithText(guide).assertExists()
        compose.onNodeWithText("보안 설정 열기").performScrollTo()
        save("123-$tag-security")
        compose.onNodeWithText("연결 준비").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("보안 설정 열기").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(HomeStyle.entries.size+1,setup)
            assertEquals(2,security)
            m=hint.copy(rechecking=true)
        }
        compose.onNodeWithText("보안 설정 열기").assertIsNotEnabled()
        compose.onNodeWithText("연결 준비").assertIsNotEnabled()
        compose.runOnIdle { m=offline.copy(compatibility=SetupFlow.OS_CHANGED) }
        compose.onNodeWithText(guide).assertDoesNotExist()
        compose.onNodeWithText("연결 준비").assertDoesNotExist()
        compose.onNodeWithText("휴대폰 업데이트로 내부 구조가 바뀌었어요").assertExists()
    }

    @Test @Config(qualifiers="ko-rKR-w392dp-h854dp-xhdpi")
    fun connectionHelpBelowTheme()=connectionPlacement("home")
    @Test @Config(qualifiers="ko-rKR-w320dp-h568dp-night-mdpi")
    fun connectionHelpLargeText(){
        org.robolectric.RuntimeEnvironment.setFontScale(1.6f)
        connectionPlacement("large")
    }
    @Test @Config(qualifiers="ko-rKR-w760dp-h380dp-mdpi")
    fun connectionHelpWide()=connectionPlacement("wide")

    @Test fun firstChoicePersistsIndependentlyOfManagement() {
        val c=controller.get()
        val prefs=c.getSharedPreferences("ui-state",0)
        prefs.edit().putBoolean("backgroundWatch",true).putBoolean("autoReapply",false).commit()
        val old=prefs.all
        val a=Appearance(c)
        assertTrue(a.firstChoice)
        val state=mutableStateOf(model(true))
        present(a,state)
        save("chooser")
        compose.onNodeWithText("테마 둘러보기").performScrollTo().performClick()
        compose.onNodeWithText("윤슬").performClick()
        assertTrue(Appearance(controller.get()).firstChoice)
        compose.onNodeWithText("이 테마 적용").performClick()
        compose.waitForIdle()
        assertEquals(HomeStyle.SEA,Appearance(c).style)
        assertFalse(Appearance(c).firstChoice)
        compose.onNodeWithText("테마 둘러보기").assertDoesNotExist()
        compose.runOnIdle { state.value=state.value.copy(page=Page.SETTINGS) }
        compose.onNodeWithText("홈 테마").performScrollTo().performClick()
        compose.onNodeWithText("고양이").performClick()
        compose.onNodeWithText("등록 후").performClick()
        compose.onNodeWithText("취소").performClick()
        assertEquals(HomeStyle.SEA,Appearance(c).style)
        compose.onNodeWithText("홈 테마").performScrollTo().performClick()
        compose.onNodeWithText("고양이").performClick()
        compose.onNodeWithText("이 테마 적용").performClick()
        compose.waitForIdle()
        assertEquals(HomeStyle.CAT,Appearance(c).style)
        compose.onNodeWithText("홈 테마").performScrollTo().performClick()
        compose.onNodeWithText("장독대").performScrollTo().performClick()
        compose.onNodeWithText("등록 후").performScrollTo().performClick()
        compose.onNodeWithText("취소").performClick()
        assertEquals(HomeStyle.CAT,Appearance(c).style)
        compose.onNodeWithText("홈 테마").performScrollTo().performClick()
        compose.onNodeWithText("장독대").performScrollTo().performClick()
        compose.onNodeWithText("이 테마 적용").performClick()
        compose.waitForIdle()
        assertEquals(HomeStyle.YARD,Appearance(c).style)
        assertEquals(old,prefs.all)
    }
    @Test fun keepClassicAndNeverCoverCorruptRecords() {
        val a=Appearance(controller.get())
        val state=mutableStateOf(model(true).copy(journalProblem=true))
        present(a,state)
        compose.onNodeWithText("복원 기록을 확인하지 못했어요").assertExists()
        compose.onNodeWithText("테마 둘러보기").assertDoesNotExist()
        compose.runOnIdle { state.value=model(true) }
        compose.onNodeWithText("나중에").performScrollTo().performClick()
        compose.waitForIdle()
        assertFalse(Appearance(controller.get()).firstChoice)
        assertEquals(HomeStyle.CLASSIC,Appearance(controller.get()).style)
    }
    @Test fun firstChoiceWaitsForResolutionAndSeaUsesList() {
        val a=Appearance(controller.get())
        val state=mutableStateOf(model())
        present(a,state)
        compose.onNodeWithText("다시 적용할 앱 1개").assertExists()
        compose.onNodeWithText("테마 둘러보기").assertDoesNotExist()
        compose.runOnIdle { state.value=model(true).copy(pairingExpired=true) }
        compose.onNodeWithText("테마 둘러보기").assertDoesNotExist()
        compose.runOnIdle { state.value=model(true) }
        compose.onNodeWithText("테마 둘러보기").performScrollTo().performClick()
        compose.onNodeWithText("윤슬").performClick()
        assertTrue(Appearance(controller.get()).firstChoice)
        compose.onNodeWithText("이 테마 적용").performClick()
        compose.runOnIdle { state.value=model() }
        compose.onNodeWithContentDescription("목록 보기").assertDoesNotExist()
        compose.runOnIdle { state.value=model(true) }
        compose.onNodeWithContentDescription("목록 보기").assertDoesNotExist()
        compose.onNodeWithContentDescription("앱 서랍").assertDoesNotExist()
        compose.onNodeWithText("날씨").assertExists()
        compose.onNodeWithText("숨김 확인").assertExists()
    }
    @Test fun scenesAreSemanticNotBasedOnCountsAlone() {
        val m=model(true)
        assertEquals(HomeScene.HIDDEN,homeScene(m))
        assertEquals(HomeScene.RETURNED,homeScene(model()))
        assertEquals(HomeScene.CHECKING,homeScene(m.copy(rechecking=true)))
        val empty=m.copy(entries=emptyList())
        assertEquals(HomeScene.EMPTY,homeScene(empty))
        for(other in listOf(empty.copy(connected=false),empty.copy(journalProblem=true),empty.copy(pairingExpired=true),
            empty.copy(backgroundWatch=true,watchRunning=false),empty.copy(lastCheckFailed=true),empty.copy(readRetryInterrupted=true)))assertEquals(HomeScene.IDLE,homeScene(other))
        for (other in listOf(m.copy(freshPackages=emptySet()),m.copy(journalProblem=true),
            m.copy(lastCheckFailed=true),m.copy(connected=false),m.copy(readRetryInterrupted=true),
            m.copy(entries=listOf(m.entries.single().copy(restoreRequested=true)))))
            assertEquals(HomeScene.IDLE,homeScene(other))
    }

    @Test @Config(qualifiers="ko-rKR-w411dp-h960dp-night-mdpi",fontScale=1.5f)
    fun stableFiltersAndActions() {
        val a=Appearance(controller.get())
        a.choose(HomeStyle.SEA)
        val base=sample().copy(page=Page.PICK,entries=emptyList(),loadingApps=true,filter=AppFilter.ALL)
        val state=mutableStateOf(base)
        present(a,state)
        fun y(text:String)=compose.onNodeWithText(text,useUnmergedTree=true).fetchSemanticsNode().boundsInRoot.top
        val filter=y("내가 설치한 앱")
        compose.runOnIdle { state.value=base.copy(loadingApps=false) }
        assertEquals(filter,y("내가 설치한 앱"),.5f)
        compose.runOnIdle { state.value=base.copy(page=Page.SETTINGS,loadingApps=false) }
        compose.onNodeWithText("홈 테마").performScrollTo().performClick()
        val apply=y("이 테마 적용")
        for (name in HomeStyle.entries.map { it.label }){
            compose.onNode(hasText(name) and hasAnyAncestor(isDialog())).performScrollTo().performClick()
            for(stateName in listOf("등록 후","처음 화면")){
                compose.onNodeWithText(stateName).performScrollTo().performClick()
                compose.onNodeWithText("이 테마 적용").assertIsDisplayed()
                assertEquals(apply,y("이 테마 적용"),1f)
                if(name=="윤슬"&&stateName=="등록 후")save("120-choice-sea",dialog=true)
            }
        }
        compose.onNodeWithText("취소").performClick()
        compose.waitForIdle()
        assertEquals(HomeStyle.SEA,a.style)
    }

    @Test @Config(qualifiers="ko-rKR-w390dp-h844dp-night-mdpi")
    fun commonToolsAndRealisticRecentData() {
        val a=Appearance(controller.get())
        val now=System.currentTimeMillis()
        val entries=sample().entries.map{it.copy(state=TargetState.APPLIED,settlingVerified=true)}
        val apps=entries.take(3).mapIndexed{i,e->
            DiscoveredApp(e.identity.packageName,e.label,10834+i,launcher=true,
                access=LocationAccess(fine=now-(3L+5*i)*60000))
        }
        val base=sample().copy(entries=entries,discovered=apps,historyAvailable=true)
        val state=mutableStateOf(base)
        present(a,state)
        for(style in listOf(HomeStyle.STATUS,HomeStyle.SEA,HomeStyle.CAT)){
            compose.runOnIdle{a.choose(style);state.value=base}
            compose.onAllNodesWithText("위치 사용",substring=true)[0].assertHasClickAction()
            save("120-real-${style.id}-home")
            compose.runOnIdle{state.value=base.copy(page=Page.HISTORY)}
            compose.onNodeWithText("어젯밤 기록").assertDoesNotExist()
            save("120-real-${style.id}-history")
            compose.onNodeWithContentDescription("기록 도구").performClick()
            compose.onNodeWithText("어젯밤 기록").assertIsDisplayed()
            compose.onNodeWithText("파란 점이 보였어요").assertIsDisplayed()
            compose.onNodeWithText("어젯밤 기록").performClick()
            compose.onNodeWithText("닫기").performClick()
            compose.runOnIdle{state.value=base.copy(page=Page.SETTINGS)}
            compose.onNodeWithText("선택할 수 있는 앱").assertHasClickAction()
            save("120-real-${style.id}-settings")
        }
    }


    @Test @Config(qualifiers="ko-rKR-w411dp-h960dp-night-mdpi",fontScale=1.5f)
    fun seaListAndFoldedWarning(){
        val appearance=Appearance(controller.get())
        val state=mutableStateOf(sample())
        appearance.choose(HomeStyle.CLASSIC)
        present(appearance,state)
        compose.onAllNodesWithText("작동 중").assertCountEquals(1)
        compose.runOnIdle{appearance.choose(HomeStyle.SEA)}
        compose.onAllNodesWithText("작동 중").assertCountEquals(1)
        compose.onNodeWithContentDescription("목록 보기").assertDoesNotExist()
        compose.onNodeWithContentDescription("앱 서랍").assertDoesNotExist()
        compose.onNodeWithText("편집").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("날씨").performScrollTo().assertExists()
        compose.onNodeWithText("등록한 앱 · 12개").performScrollTo().performClick()
        compose.onNodeWithText("동네지도").assertExists()
        compose.onNodeWithText("날씨").assertDoesNotExist()
        compose.onNodeWithText("등록한 앱 · 12개").performScrollTo().performClick()
        compose.onNodeWithText("날씨").assertExists()
    }

    @Test fun visibleLockedRecordKeepsItsRowAndDoesNotDistortTheTitle(){
        val a=Appearance(controller.get())
        a.choose(HomeStyle.CAT)
        val normal=sample()
        val records=normal.entries.mapIndexed { i,e -> if(i==0)e.copy(enabled=false,state=TargetState.FAILED_ROLLBACK) else e }
        val state=mutableStateOf(normal.copy(entries=records))
        present(a,state)
        assertEquals(11,HomeOverview(state.value).total)
        for(style in listOf(HomeStyle.CAT,HomeStyle.SEA,HomeStyle.STATUS)){
            compose.runOnIdle { a.choose(style) }
            compose.onNodeWithText("등록한 앱").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("등록한 앱 · 11개").assertDoesNotExist()
            compose.onNodeWithText("변경 잠금").performScrollTo().assertIsDisplayed()
        }
    }

    private fun checkShortPicker(tag:String){
        val a=Appearance(controller.get())
        a.choose(HomeStyle.SEA)
        val base=sample().copy(lastCheckFailed=true,lastCheckedAt=System.currentTimeMillis()-180000L)
        val state=mutableStateOf(base)
        present(a,state)
        val failure=compose.onNodeWithText("최근 확인 실패",substring=true)
        failure.performScrollTo().assertIsDisplayed()
        val layouts=mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        failure.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult){ it(layouts) }
        save("120-failure-$tag")
        val measured=layouts.single()
        val last=measured.lineCount-1
        val diagnostics="width="+measured.didOverflowWidth+" height="+measured.didOverflowHeight+
            " size="+measured.size+" lines="+measured.lineCount+" right="+measured.getLineRight(last)+
            " end="+measured.getLineEnd(last)+" bottom="+measured.getLineBottom(last)
        assertFalse(diagnostics,measured.isLineEllipsized(last))
        assertEquals(diagnostics,measured.layoutInput.text.length,measured.getLineEnd(last))
        assertTrue(diagnostics,measured.getLineBottom(last)<=measured.size.height+1 &&
            measured.getLineRight(last)<=measured.size.width+1)
        compose.runOnIdle{state.value=base.copy(page=Page.SETTINGS)}
        compose.onNodeWithText("홈 테마").performScrollTo().performClick()
        compose.onNode(hasText("고양이") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        compose.onNodeWithText("등록 후").performScrollTo().performClick()
        fun action(label:String)=compose.onNodeWithText(label).also{if(tag=="wide" || tag=="split")it.performScrollTo()}
        action("이 테마 적용").assertIsDisplayed()
        save("120-picker-$tag",dialog=true)
        action("취소").performClick()
        compose.waitForIdle()
        assertEquals(HomeStyle.SEA,a.style)
    }

    @Test @Config(qualifiers="ko-rKR-w720dp-h360dp-night-mdpi")
    fun landscapePicker120()=checkShortPicker("wide")
    @Test @Config(qualifiers="ko-rKR-w320dp-h640dp-mdpi",fontScale=2f)
    fun largeFailure120()=checkShortPicker("large")
    @Test @Config(qualifiers="ko-rKR-w400dp-h380dp-night-mdpi",fontScale=1.5f)
    fun shortPicker120()=checkShortPicker("split")
    @Test @Config(qualifiers="ko-rKR-w320dp-h440dp-mdpi",fontScale=1.15f)
    fun narrowPicker120()=checkShortPicker("narrow")

    private fun allThemes(tag:String) {
        val a = Appearance(controller.get())
        a.choose(HomeStyle.CLASSIC)
        val m = mutableStateOf(sample())
        var reviewed=0
        present(a,m){reviewed++}
        for (style in HomeStyle.entries) {
            compose.runOnIdle { a.choose(style) }
            save("$tag-${style.id}")
            compose.onNodeWithText("다시 적용할 앱 2개").performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithText("앱 추가").assertExists()
            compose.onNodeWithText("앱 복원").assertExists()
            compose.onNodeWithText("기록").assertExists()
            compose.onNodeWithText("설정").assertExists()
            if(style.landscape && controller.get().resources.configuration.fontScale<1.35f) {
                compose.onNodeWithContentDescription("목록 보기").assertDoesNotExist()
                compose.onNodeWithContentDescription("앱 서랍").assertDoesNotExist()
                compose.onNodeWithText("편집").performScrollTo().assertExists()
                compose.onNodeWithText("날씨").performScrollTo().assertExists()
            }
            if(style==HomeStyle.CAT) {
                compose.onNodeWithText("등록한 앱 · 12개").performScrollTo().performClick()
                compose.onNodeWithText("동네지도").assertExists()
            }
        }
        assertEquals(HomeStyle.entries.size,reviewed)
        val hidden = sample().let{it.copy(entries=it.entries.drop(2))}
        compose.runOnIdle { m.value=hidden }
        for(style in listOf(HomeStyle.CAT,HomeStyle.SEA,HomeStyle.STATUS)) {
            compose.runOnIdle { a.choose(style) }
            compose.onNodeWithText("등록 앱 10개 확인 완료").performScrollTo().assertExists()
            save("$tag-${style.id}-hidden")
        }
    }
    @Test @Config(qualifiers="ko-rKR-w840dp-h780dp-mdpi") fun unfoldedWithPendingChecks() {
        val a = Appearance(controller.get())
        a.choose(HomeStyle.CAT)
        val state=mutableStateOf(sample().copy(rechecking=true))
        present(a,state)
        for(style in HomeStyle.entries) {
            compose.runOnIdle { a.choose(style) }
            compose.onNodeWithText("확인 중").assertExists()
            compose.onNodeWithText("모두 숨겨졌어요").assertDoesNotExist()
            compose.onNodeWithText("다시 적용할 앱 2개").assertDoesNotExist()
            compose.onNodeWithText("앱 복원").assertExists()
            save("wide-${style.id}")
        }
    }
    @Test fun light(){allThemes("day")}
    @Test @Config(qualifiers="ko-rKR-w390dp-h844dp-night-mdpi") fun dark(){allThemes("night")}

    // Capture the actual Compose tree at each size. No app data or device access is used.
    private fun responsive120(tag:String, scale:Float) {
        val a=Appearance(controller.get())
        a.choose(HomeStyle.SEA)
        val base=sample()
        val state=mutableStateOf(base.copy(entries=emptyList(),freshPackages=emptySet()))
        controller.get().setContent {
            CompositionLocalProvider(
                LocalAppearance provides a,
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f,scale)
            ) {
                BlueDotApp(state.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
            }
        }
        for(style in listOf(HomeStyle.STATUS,HomeStyle.SEA,HomeStyle.CAT)) {
            compose.runOnIdle {
                a.choose(style)
                state.value=base.copy(entries=emptyList(),freshPackages=emptySet())
            }
            compose.onNodeWithText("파란 점을 숨길 앱을 골라 주세요").assertExists()
            compose.onNodeWithText("앱 추가").assertExists()
            save("120-$tag-${style.id}-empty")
            val hidden=base.entries.map { it.copy(state=TargetState.APPLIED,settlingVerified=true) }
            compose.runOnIdle { state.value=base.copy(entries=hidden,freshPackages=hidden.map{it.identity.packageName}.toSet()) }
            compose.onNodeWithText("등록 앱 12개 확인 완료").assertExists()
            compose.onNodeWithText("앱 복원").assertExists()
            save("120-$tag-${style.id}-hidden")
            compose.runOnIdle { state.value=base }
            compose.onNodeWithText("다시 적용할 앱 2개").assertExists()
            save("120-$tag-${style.id}-returned")
            compose.runOnIdle { state.value=base.copy(rechecking=true) }
            compose.onNodeWithText("확인 중").assertExists()
            compose.onNodeWithText("모두 숨겨졌어요").assertDoesNotExist()
            save("120-$tag-${style.id}-checking")
            val previous=base.copy(entries=hidden,freshPackages=emptySet())
            assertEquals("지난번 숨김 확인",HomeOverview(previous).status(hidden.first()))
            assertFalse(HomeOverview(previous).current)
            compose.runOnIdle { state.value=previous }
            compose.onNodeWithText("모두 숨겨졌어요").assertDoesNotExist()
            save("120-$tag-${style.id}-previous")
        }
        for(page in listOf(Page.HISTORY,Page.SETTINGS)) {
            compose.runOnIdle { state.value=base.copy(page=page) }
            save("120-$tag-${page.name.lowercase()}")
            compose.onNodeWithText("홈").assertExists()
        }
    }

    @Test @Config(qualifiers="ko-rKR-w411dp-h960dp-night-mdpi")
    fun responsive120LargeDark()=responsive120("411x960-dark",1.5f)
    @Test @Config(qualifiers="ko-rKR-w320dp-h640dp-mdpi")
    fun responsive120Small()=responsive120("320x640-light",2f)
    @Test @Config(qualifiers="ko-rKR-w390dp-h844dp-mdpi")
    fun responsive120Phone()=responsive120("390x844-light",1f)
    @Test @Config(qualifiers="ko-rKR-w840dp-h680dp-night-mdpi")
    fun responsive120Tablet()=responsive120("840x680-dark",1.5f)
    @Test @Config(qualifiers="ko-rKR-w720dp-h360dp-land-night-mdpi")
    fun responsive120Landscape()=responsive120("720x360-dark",1f)

    @Test @Config(qualifiers="ko-rKR-w411dp-h960dp-mdpi")
    fun registered120ExpandAndCollapse() {
        val a=Appearance(controller.get())
        a.choose(HomeStyle.CAT)
        val state=mutableStateOf(sample())
        present(a,state)
        val heading="등록한 앱 · 12개"
        for(style in listOf(HomeStyle.CAT,HomeStyle.SEA,HomeStyle.STATUS)) {
            compose.runOnIdle { a.choose(style) }
            compose.onNodeWithText(heading).performScrollTo().assertIsDisplayed()
            // Urgent apps must remain reachable even when the drawer is closed.
            compose.onNodeWithText("동네지도").assertExists()
            val headingNode=compose.onNodeWithText(heading)
            headingNode.performClick()
            compose.waitForIdle()
            compose.onNodeWithText(heading).assertExists()
            headingNode.performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithText("동네지도").assertExists()
            save("120-expand-${style.id}")
        }
    }
    @Test @Config(qualifiers="de-rDE-w320dp-h640dp-mdpi") fun smallGerman() {
        val c=controller.get()
        val a=Appearance(c)
        val state=mutableStateOf(model(true))
        val font = androidx.compose.ui.unit.Density(1f,1.6f)
        controller.get().setContent{
            CompositionLocalProvider(LocalAppearance provides a, androidx.compose.ui.platform.LocalDensity provides font) {
                BlueDotApp(state.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
            }
        }
        compose.onNodeWithText(UiText.text(c,"테마 둘러보기")).performScrollTo().performClick()
        compose.onNodeWithText(UiText.text(c,"윤슬")).performScrollTo().performClick()
        compose.onNodeWithText(UiText.text(c,"이 테마 적용")).assertIsDisplayed().performClick()
        save("german")
        compose.onNodeWithText(UiText.text(c,"앱 복원")).assertIsDisplayed()
        val registered = UiText.text(c,"등록한 앱 · 1개")
        assertFalse(registered.any { it in '가'..'힣' })
        compose.onNodeWithText(registered).performScrollTo().assertExists()
    }

    @Test @Config(qualifiers="ko-rKR-w411dp-h912dp-night-mdpi",fontScale=1.5f)
    fun upgradeRowFollowsArtAndDismissIsSeparate(){
        val a=Appearance(controller.get())
        val source=model(true)
        val entries=List(12){ i->source.entries.single().let{it.copy(identity=it.identity.copy(packageName="demo.item$i"))} }
        var screen by mutableStateOf(source.copy(entries=entries,freshPackages=entries.map{it.identity.packageName}.toSet(),
            connected=false,automaticReady=false,backgroundWatch=false,afterUpdate=true,
            lastCheckedAt=System.currentTimeMillis()-6*3600000L,wifiConnected=false,compatibility="Wi-Fi에 연결해주세요."))
        var dismissed=0
        controller.get().setContent {
            CompositionLocalProvider(LocalAppearance provides a){
                BlueDotApp(screen,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
                    dismissUpgrade={dismissed++;screen=screen.copy(afterUpdate=false)})
            }
        }
        assertTrue(screen.unbrokenSky())
        for(style in HomeStyle.entries){
            compose.runOnIdle{a.choose(style)}
            compose.mainClock.advanceTimeBy(3600)
            compose.waitForIdle()
            save("128-row-${style.id}")
            val close=compose.onNodeWithContentDescription("업데이트 안내 닫기")
            assertTrue(close.assertHasClickAction().fetchSemanticsNode().size.width>=48)
        }
        compose.runOnIdle{a.choose(HomeStyle.SEA)}
        compose.mainClock.advanceTimeBy(3200)
        compose.onNodeWithText("설정 요약 보기").performScrollTo().performClick()
        compose.mainClock.advanceTimeBy(1200)
        compose.onNode(hasText("백그라운드 감시") and hasText("꺼짐")).assertIsDisplayed()
        compose.onNode(hasText("등록한 앱") and hasText("12개")).assertExists()
        compose.runOnIdle{screen=screen.copy(rechecking=true)}
        compose.onNodeWithText("기존 설정을 불러왔어요.").assertIsDisplayed()
        compose.runOnIdle{screen=screen.copy(rechecking=false)}
        save("128-settings-sheet",dialog=true)
        assertEquals(0,dismissed)
        compose.onNodeWithText("확인했어요").performScrollTo().performClick()
        compose.onNodeWithText("설정 요약 보기").assertDoesNotExist()
        assertEquals(1,dismissed)
    }
}
