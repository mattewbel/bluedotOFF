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
class NewToolsUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var controller: ActivityController<ComponentActivity>
    @Before fun create() { IdlingPolicies.setMasterPolicyTimeout(3,TimeUnit.SECONDS);controller=Robolectric.buildActivity(ComponentActivity::class.java).setup().visible() }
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

    private fun capture(name:String) {
        compose.waitForIdle()
        val view=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog().window).decorView
        val image=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        compose.runOnIdle{view.draw(Canvas(image))}
        val dir=File(checkNotNull(System.getProperty("screenshotDir")));dir.mkdirs()
        File(dir,"116-$name.png").outputStream().use{check(image.compress(Bitmap.CompressFormat.PNG,100,it))}
    }
    private fun ready(text:String){
        compose.waitUntil(10000) {compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()}
    }
    @Test @Config(qualifiers="ko-rKR-w360dp-h740dp-mdpi") fun diagnoseOneAppWithoutChangingIt(){
        val m=model(true, page=Page.HISTORY)
        controller.get().setContent{HistoryTools(m)}
        compose.onNodeWithText("파란 점이 보였어요").assertDoesNotExist()
        compose.onNodeWithContentDescription("기록 도구").performClick()
        compose.onNodeWithText("파란 점이 보였어요").performClick()
        ready("날씨")
        compose.onNodeWithText("날씨").performClick()
        compose.onNodeWithText("마지막 확인 때는 숨겨져 있었어요.").assertExists()
        capture("explain")
    }
    @Test @Config(qualifiers="ko-rKR-w360dp-h740dp-mdpi") fun quietNightIsNotTreatedAsGuaranteed(){
        controller.get().setContent{HistoryTools(model(true,page=Page.HISTORY))}
        compose.onNodeWithText("어젯밤 기록").assertDoesNotExist()
        compose.onNodeWithContentDescription("기록 도구").performClick()
        compose.onNodeWithText("어젯밤 기록").performClick()
        ready("확인된 기록이 없어요.")
        capture("night")
    }
    @Test fun emptyExportIsDisabledWithoutBlockingImport() {
        val state=androidx.compose.runtime.mutableStateOf(model(true,page=Page.SETTINGS).copy(entries=emptyList()))
        controller.get().setContent{TransferPanel(state.value,{error("unexpected import")}){}}
        compose.onNodeWithText("저장할 앱이 없어요.").assertExists()
        compose.onNodeWithText("목록 저장").assertIsNotEnabled()
        compose.onNodeWithText("목록 불러오기").assertIsEnabled()
        compose.runOnIdle{state.value=state.value.copy(journalProblem=true)}
        compose.onNodeWithText("저장할 앱이 없어요.").assertDoesNotExist()
        compose.onNodeWithText("복원 기록을 확인하지 못했어요").assertExists()
        compose.onNodeWithText("목록 불러오기").assertIsNotEnabled()
    }
    @Test @Config(qualifiers="ko-rKR-w360dp-h740dp-mdpi") fun transferDoesNotApplyOnOpening(){
        var called=false
        controller.get().setContent{TransferPanel(model(true,page=Page.SETTINGS),{called=true}){}}
        compose.onNodeWithText("목록 불러오기").assertIsEnabled()
        compose.onNodeWithText("목록 저장").assertExists()
        capture("transfer")
        assertFalse(called)
    }
    @Test @Config(qualifiers="ko-rKR-w360dp-h740dp-mdpi") fun unfinishedOnlyRoutesToDetails(){
        val c=controller.get()
        JournalTestFiles.clear(c)
        assertTrue(JournalStore(c).commit(model(true).entries.single{it.identity.packageName=="demo.weather"}))
        UnfinishedWork.begin(c,setOf("demo.weather"),false)
        var pkg=""
        c.setContent{PendingWorkLink(model(true)){pkg=it}}
        ready("이전 작업 확인 · 1")
        compose.onNodeWithText("이전 작업 확인 · 1").performClick()
        compose.onNodeWithText("복원할 앱 확인").assertExists()
        capture("remaining")
        compose.onNodeWithText("날씨").performClick()
        assertTrue(pkg=="demo.weather")
    }
}
