package app.bluedotoff

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeReapplySheetTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var controller: ActivityController<ComponentActivity>
    private var applied: Set<String>? = null
    private var settingsOpens = 0
    private var retries = 0
    private val state = mutableStateOf(ReapplyReviewState(loading = false))
    private val group = ReapplyReviewRow(listOf("group.a", "group.b"), "공유 앱")
    private val restore = ReapplyReviewRow(listOf("restore"), "복원 앱", restoreRequested = true)
    private val blocked = ReapplyReviewRow(listOf("blocked"), "제외 앱", reason = "설치 정보 확인 필요")

    @Before fun create() {
        controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        controller.get().setContent { HomeReapplySheet(state.value, {}, { retries++ }, { applied = it }, { settingsOpens++ }) }
    }
    @After fun destroy() {
        fun dispose(view: View) {
            if (view is ViewGroup) for (i in 0 until view.childCount) dispose(view.getChildAt(i))
            (view as? AbstractComposeView)?.disposeComposition()
        }
        compose.runOnUiThread {
            ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.let { dialog ->
                dialog.window?.decorView?.let(::dispose)
                dialog.dismiss()
            }
            val content = controller.get().findViewById<ViewGroup>(android.R.id.content)
            dispose(content)
            content.removeAllViews()
        }
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test @Config(qualifiers="ko-rKR-w320dp-h640dp-xxhdpi",fontScale=1.5f)
    fun onlyOneActionIsShownForTheCurrentConnectionState() {
        compose.runOnIdle { state.value=ReapplyReviewState(loading=false,waitingForWifi=true) }
        compose.onNodeWithText("다시 확인").assertDoesNotExist()
        compose.onNodeWithText("Wi-Fi 설정 열기").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1,settingsOpens);state.value=ReapplyReviewState() }
        compose.onNodeWithText("앱 상태를 확인하고 있어요").assertExists()
        compose.onNodeWithText("Wi-Fi 설정 열기").assertDoesNotExist()
        compose.runOnIdle { state.value=ReapplyReviewState(loading=false,error="무선 디버깅을 켜주세요.") }
        compose.onNodeWithText("다시 확인").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1,retries);assertNull(applied) }
    }
    @Test fun sharedGroupIsSelectedAsOneAndExcludedRowsAreNotApplied() {
        compose.runOnIdle { state.value = ReapplyReviewState(rows = listOf(group, restore, blocked), loading = false, generation = 1) }
        compose.onNode(isToggleable() and hasText("복원 앱")).performScrollTo().assertIsOff()
        compose.onNode(isToggleable() and hasText("복원 요청 외 모두 선택")).performScrollTo().performClick().performClick()
        compose.onNode(isToggleable() and hasText("복원 앱")).assertIsOff()
        compose.onNodeWithText("설치 정보 확인 필요").performScrollTo().assertExists()
        compose.onNodeWithText("2개 선택 · 다음").performClick()
        compose.onNodeWithText("이번에 적용할 수 없는 앱 1개").assertExists()
        compose.onNodeWithText("2개 재적용").performClick()
        compose.runOnIdle { assertEquals(setOf("group.a", "group.b"), applied) }
    }

    @Test fun hiddenRowsAreInformationalAndNeverIncludedInSelectAll() {
        val hidden=ReapplyReviewRow(listOf("hidden"),"이미 숨긴 앱",hidden=true)
        compose.runOnIdle { state.value = ReapplyReviewState(rows=listOf(hidden),loading=false) }
        compose.onNodeWithText("이미 숨겨져 있어요. 다시 적용할 필요가 없어요.").assertExists()
        compose.onNodeWithText("0개 선택 · 다음").assertDoesNotExist()
        compose.onNodeWithText("확인").performClick()
        compose.runOnIdle { assertNull(applied);state.value=ReapplyReviewState(rows=listOf(hidden,group),loading=false) }
        compose.onNodeWithText("숨김 확인").assertExists()
        compose.onNodeWithText("2개 선택 · 다음").performClick()
        compose.onNodeWithText("2개 재적용").performClick()
        compose.runOnIdle { assertEquals(setOf("group.a","group.b"),applied) }
    }

    @Test fun restoreRequestRequiresExplicitAcknowledgement() {
        compose.runOnIdle { state.value = ReapplyReviewState(rows = listOf(restore), loading = false, generation = 1) }
        compose.onNode(isToggleable() and hasText("복원 앱")).performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText("1개 선택 · 다음").performClick()
        compose.onNodeWithText("1개 재적용").assertIsNotEnabled()
        compose.onNode(isToggleable() and hasText("복원 요청을 취소하고 다시 숨기는 데 동의해요")).performScrollTo().performClick()
        compose.onNodeWithText("1개 재적용").performClick()
        compose.runOnIdle { assertEquals(setOf("restore"), applied) }
    }

    @Test fun changedRowsWithoutGenerationNeverReuseIndicesOrConfirmation() {
        compose.runOnIdle { state.value=ReapplyReviewState(rows=listOf(blocked,group),loading=false,generation=7) }
        compose.onNodeWithText("2개 선택 · 다음").performClick()
        compose.runOnIdle { state.value=state.value.copy(rows=listOf(restore)) }
        compose.onNode(isToggleable() and hasText("복원 앱")).assertIsOff()
        compose.onNodeWithText("0개 선택 · 다음").assertIsNotEnabled()
        compose.runOnIdle { assertNull(applied) }
    }
    @Test fun loadingAndNewGenerationDiscardOldConfirmation() {
        compose.runOnIdle { state.value = ReapplyReviewState(rows = listOf(restore), loading = false, generation = 1) }
        compose.onNode(isToggleable() and hasText("복원 앱")).performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText("1개 선택 · 다음").performClick()
        compose.onNode(isToggleable() and hasText("복원 요청을 취소하고 다시 숨기는 데 동의해요")).performScrollTo().performClick()
        compose.runOnIdle { state.value = state.value.copy(loading = true) }
        compose.onNodeWithText("앱 상태를 확인하고 있어요").assertExists()
        compose.onNodeWithText("1개 재적용").assertDoesNotExist()
        compose.runOnIdle { assertNull(applied); state.value = ReapplyReviewState(rows = listOf(group), loading = false, generation = 2) }
        compose.onNodeWithText("2개 선택 · 다음").assertExists()
        compose.onNodeWithText("2개 재적용").assertDoesNotExist()
        compose.onNodeWithText("2개 선택 · 다음").performClick()
        compose.onNodeWithText("2개 재적용").performClick()
        compose.runOnIdle { assertEquals(setOf("group.a", "group.b"), applied) }
    }
}
