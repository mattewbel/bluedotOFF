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
class Usability119Test {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var controller: ActivityController<ComponentActivity>
    @Before fun create() { controller=Robolectric.buildActivity(ComponentActivity::class.java).setup().visible() }
    @After fun destroy() {
        val content=controller.get().findViewById<ViewGroup>(android.R.id.content)
        for(i in 0 until content.childCount)(content.getChildAt(i) as? ComposeView)?.disposeComposition()
        content.removeAllViews();controller.pause().stop().destroy();shadowOf(Looper.getMainLooper()).idle()
    }


    private fun save(name:String, dialog:Boolean=false) {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        val view=if(dialog) checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog().window).decorView
            else controller.get().findViewById<ViewGroup>(android.R.id.content)
        val bmp=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val dir=File(checkNotNull(System.getProperty("screenshotDir")));dir.mkdirs()
        File(dir,"119-$name.png").outputStream().use{bmp.compress(Bitmap.CompressFormat.PNG,100,it)}
        bmp.recycle()
    }
    private fun empty(tag:String, scale:Float=1f) {
        val c=controller.get()
        val appearance=Appearance(c)
        val state=mutableStateOf(UiModel(gate=Gate.READY,connected=true))
        c.setContent {
            CompositionLocalProvider(LocalAppearance provides appearance, androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f,scale)){
                BlueDotApp(state.value,{state.value=state.value.copy(page=it)}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
            }
        }
        save("$tag-start")
        compose.onNodeWithText("앱 추가").assertIsDisplayed()
        compose.onNodeWithText("테마 둘러보기").performScrollTo().performClick()
        compose.onNodeWithText("윤슬").performScrollTo().performClick()
        save("$tag-preview",true)
        compose.onNodeWithText("등록 후").performScrollTo().performClick()
        save("$tag-registered",true)
        assertTrue(appearance.firstChoice)
        compose.onNodeWithText("이 테마 적용").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(HomeStyle.SEA,Appearance(c).style)
        for(style in listOf(HomeStyle.SEA,HomeStyle.STATUS,HomeStyle.CAT,HomeStyle.CLASSIC)){
            compose.runOnIdle{appearance.choose(style)}
            save("$tag-${style.id}")
            compose.onNodeWithText("파란 점을 숨길 앱을 골라 주세요").assertExists()
            compose.onNodeWithText("등록한 앱 · 0개").assertDoesNotExist()
            compose.onNodeWithText("아직 등록한 앱이 없어요.").assertDoesNotExist()
            compose.onNodeWithText("앱 추가").assertIsDisplayed()
        }
        compose.onNodeWithText("설정").performClick()
        save("$tag-settings")
        compose.onNodeWithText("크리스마스 아이콘").assertDoesNotExist()
        compose.onNodeWithText("bluedotOFF · ${BuildConfig.VERSION_NAME}").assertDoesNotExist()
        compose.onNodeWithText("홈 테마").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("도움말 · 문제 해결").performScrollTo().performClick()
        compose.runOnIdle{state.value=state.value.copy(page=Page.SETTINGS)}
        compose.onNodeWithText("도움말 · 문제 해결").assertIsDisplayed()
        compose.onNodeWithText("버전").performScrollTo().assertIsDisplayed()
        save("$tag-lower")
        compose.onNodeWithText("홈").performClick()
        compose.onNodeWithText("앱 추가").performClick()
        compose.runOnIdle{assertEquals(Page.PICK,state.value.page)}
    }
    @Test fun defaultHome()=empty("default")
    @Test @Config(qualifiers="ko-rKR-w360dp-h800dp-night-mdpi") fun darkHome()=empty("dark",1.15f)
    @Test @Config(qualifiers="ko-rKR-w320dp-h640dp-mdpi") fun largeText()=empty("large",1.6f)
    @Test @Config(qualifiers="ko-rKR-w840dp-h780dp-night-mdpi") fun wideHome()=empty("wide")

    @Test fun historyNeverTreatsAnUnreadableRecordAsUnregistered() {
        val recent=DiscoveredApp("test.app","Test",10000,access=LocationAccess(fine=100))
        val model=UiModel(gate=Gate.READY,connected=true)
        assertEquals("등록 안 함",model.historyStatus(recent))
        assertEquals("복원 기록을 확인하지 못했어요",model.copy(journalProblem=true).historyStatus(recent))
    }
    @Test fun bulkCanDeselectButCannotAddManualOnlyPicksOrTheirGroups() {
        val off=DiscoveredApp("old","Old",10001,preinstalled=true,launcher=true,
            indicator=IndicatorAssessment(IndicatorEligibility.EXEMPT_SYSTEM_USAGE,true,0x100),hasLocationDeclaration=true)
        val plain=DiscoveredApp("plain","Plain",10002,launcher=true)
        val all=listOf(off,plain)
        val m=UiModel(page=Page.PICK,gate=Gate.READY,connected=true,query="Sample",discovered=all,
            applicationScope=ApplicationScope.ALL,pickerRows=all,picked=setOf("other","old"))
        assertTrue(m.canSelect(off));assertFalse(m.canSelectAll(off))
        val state=mutableStateOf(m)
        controller.get().setContent {
            BlueDotApp(state.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},toggleAll={
                val (next,inspect)=state.value.pickerBulk().toggle()
                assertTrue(inspect.isEmpty())
                state.value=state.value.copy(picked=next)
            })
        }
        fun button(clear:Boolean)=compose.onNode(isToggleable() and hasText(if(clear)"검색 결과 선택 해제" else "검색 결과 모두 선택"))
        button(false).assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.ToggleableState,
            androidx.compose.ui.state.ToggleableState.Indeterminate)).performClick()
        button(true).assertIsOn().performClick()
        compose.runOnIdle{assertEquals(setOf("other"),state.value.picked)}
        button(false).assertIsOff().performClick()
        compose.runOnIdle{
            assertEquals(setOf("plain","other"),state.value.picked)
            state.value=m.copy(pickerRows=listOf(off))
        }
        button(true).assertIsOn().performClick()
        button(false).assertIsNotEnabled()
        compose.runOnIdle{assertEquals(setOf("other"),state.value.picked)}
        val peers=listOf("old","plain")
        val grouped=all.map{it.copy(uid=10001,uidPeers=peers)}
        val query=m.copy(discovered=grouped,picked=emptySet(),pickerRows=grouped.takeLast(1))
        assertTrue(query.canPickGroup(grouped.last()))
        assertFalse(query.pickerBulk().enabled)
        assertFalse(query.copy(approvedGroups=listOf(peers)).pickerBulk().enabled)
        val removed=query.copy(approvedGroups=listOf(peers),picked=peers.toSet()+"other").pickerBulk().toggle()
        assertEquals(setOf("other"),removed.first);assertTrue(removed.second.isEmpty())
        val excluded=Entry(Identity("old",0,10001,listOf("a"),1,1,1),"Old",256,false,
            TargetState.APPLIED,1234,"demo","demo",true,managementExcluded=true)
        val excludedPeer=query.copy(entries=listOf(excluded),discovered=grouped.map{it.copy(preinstalled=false)})
        assertTrue(excludedPeer.bulkProtected("old"))
        assertFalse(excludedPeer.pickerBulk().enabled)
    }
    @Test fun searchToggleIncludesApprovedPeersAndReportsPartialSelection() {
        val names=listOf("group.a","group.b")
        val shared=names.map { DiscoveredApp(it,"묶음",10900,launcher=true,block="공유",uidPeers=names) }
        val one=DiscoveredApp("plain","일반",10901,launcher=true)
        val options=shared+one
        val m=UiModel(page=Page.PICK,gate=Gate.READY,connected=true,query="묶음",
            applicationScope=ApplicationScope.ALL,discovered=options,pickerRows=shared.take(1),picked=setOf("other"))
        val state=mutableStateOf(m)
        var requests=0
        controller.get().setContent {
            BlueDotApp(state.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},toggleAll={
                val (next,inspect)=state.value.pickerBulk().toggle()
                state.value=state.value.copy(picked=next)
                if(inspect.isNotEmpty()) {
                    requests++
                    assertEquals(listOf(names.first()),inspect)
                    assertEquals(setOf("other"),next)
                    // Simulate approving the complete group after the separate inspection dialog.
                    state.value=state.value.copy(approvedGroups=listOf(names),picked=next+names)
                }
            })
        }
        fun button(clear:Boolean=false)=compose.onNode(isToggleable() and hasText(if(clear)"검색 결과 선택 해제" else "검색 결과 모두 선택"))
        button().assertIsEnabled().assertIsOff().performClick()
        button(clear=true).assertIsEnabled().assertIsOn().performClick()
        button().assertIsOff()
        compose.runOnIdle {
            assertEquals(1,requests)
            assertEquals(setOf("other"),state.value.picked)
            state.value=m.copy(pickerRows=options,approvedGroups=listOf(names),picked=names.toSet())
        }
        val partial=SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.ToggleableState,
            androidx.compose.ui.state.ToggleableState.Indeterminate)
        button().assert(partial)
        compose.runOnIdle{state.value=m.copy(pickerRows=options,picked=setOf("plain"))}
        button(clear=true).assert(partial).performClick()
        compose.runOnIdle{assertTrue(state.value.picked.isEmpty());assertEquals(1,requests)}
        compose.runOnIdle{state.value=m.copy(filteringPicker=true)}
        button().assertIsNotEnabled()
    }
    @Test fun existingUserCanReviewOrClearCarriedChoicesWithoutApplying() {
        val c=controller.get()
        val id=Identity("example.app",0,10792,listOf("demo"),1,1,1)
        val registered=Entry(id,"기존",256,true,TargetState.APPLIED,1234,"demo","demo",true,settlingVerified=true)
        val choices=setOf("sample.a","sample.b")
        val m=UiModel(page=Page.PICK,gate=Gate.READY,connected=true,entries=listOf(registered),query="other",picked=choices)
        val state=mutableStateOf(m)
        var writes=0
        c.setContent { BlueDotApp(state.value,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
            addSelected={ writes++ },clearPick={state.value=state.value.copy(picked=emptySet())}) }
        compose.onNodeWithText("목록 밖에 2개 선택됨").assertIsDisplayed()
        compose.runOnIdle{state.value=m.copy(filteringPicker=true)}
        compose.onNodeWithText("선택한 앱 확인").assertIsNotEnabled()
        compose.runOnIdle{state.value=m}
        compose.onNodeWithText("선택한 앱 확인").performClick()
        compose.onNodeWithText("앱 2개의 파란 점 숨기기").assertExists()
        compose.onNodeWithText("선택 바꾸기").performClick()
        compose.onNodeWithText("선택 지우기").performClick()
        compose.onNodeWithText("0개 선택됨").assertExists()
        compose.onNodeWithText("0개 추가").assertIsNotEnabled()
        compose.runOnIdle{state.value=m.copy(picked=setOf("sample.a"))}
        compose.onNodeWithText("이전에 고른 앱 1개").assertDoesNotExist()
        compose.onNodeWithText("목록 밖에 1개 선택됨").assertExists()
        assertEquals(0,writes)
    }
}
