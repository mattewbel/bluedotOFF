package app.bluedotoff

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import app.bluedotoff.core.Entry
import app.bluedotoff.core.Identity
import app.bluedotoff.core.TargetState
import java.io.File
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
import org.robolectric.shadows.ShadowDialog

/** Screenshots exercise the actual Home entry point, using synthetic review results only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeReapplyRenderTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var controller: ActivityController<ComponentActivity>

    @Before fun create() { controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible() }
    @After fun destroy() {
        val content = controller.get().findViewById<ViewGroup>(android.R.id.content)
        for (i in 0 until content.childCount) (content.getChildAt(i) as? ComposeView)?.disposeComposition()
        content.removeAllViews()
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun lightPhone() = exercise("home-reapply-light", false)
    @Test @Config(qualifiers = "ko-rKR-w320dp-h720dp-xxhdpi") fun narrowPhone() = exercise("home-reapply-narrow", false)
    @Test @Config(qualifiers = "ko-rKR-w412dp-h915dp-night-xxhdpi") fun darkPhone() = exercise("home-reapply-dark", false)
    @Test @Config(qualifiers = "en-rUS-w412dp-h915dp-xxhdpi") fun englishPhone() = exercise("home-reapply-en", true)

    private fun exercise(name: String, english: Boolean) {
        val identity = Identity("demo.restore", 0, 10792, listOf("demo"), 1, 1, 1)
        val entry = Entry(identity, "Weather", 256, true, TargetState.FAILED_ROLLBACK, 1728000000000, "demo", "demo", true, restoreRequested = true)
        val model = mutableStateOf(UiModel(gate = Gate.READY, page = Page.HOME, entries = listOf(entry), connected = true, notifications = true, readRetrying = true))
        val review = ReapplyReviewState(rows = listOf(
            ReapplyReviewRow(listOf("demo.restore"), "Weather", restoreRequested = true),
            ReapplyReviewRow(listOf("demo.other"), "Maps"),
            ReapplyReviewRow(listOf("demo.restore2"), "Music", restoreRequested = true),
            ReapplyReviewRow(listOf("demo.blocked"), "Home", reason = "현재 앱 상태를 확인하지 못했어요.")
        ), loading = false, generation = 1)
        var opens = 0
        var applied: Set<String>? = null
        controller.get().setContent {
            BlueDotApp(model.value, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
                openReapplyReview = { opens++; model.value = model.value.copy(reapplyReview = review) },
                closeReapplyReview = { model.value = model.value.copy(reapplyReview = null) },
                confirmReapplyReview = { applied = it })
        }
        compose.onNodeWithText(if (english) "Checking app status again" else "앱 상태를 다시 확인하고 있어요").performScrollTo().assertExists()
        capture("$name-progress", controller.get().window.decorView)
        compose.runOnIdle { model.value = model.value.copy(readRetrying = false, readRetryInterrupted = true) }
        compose.onNodeWithText(if (english) "Some apps could not be checked. Please check again." else "확인하지 못한 앱이 있어요. 다시 확인해 주세요.").performScrollTo().assertExists()
        compose.onNodeWithText(UiText.text(controller.get(),"이유 보기")).performScrollTo().performClick()
        compose.onNodeWithText(UiText.text(controller.get(),"이전에 원래대로 돌아갔는지 확인할 수 없어 해당 앱의 자동 변경을 멈췄어요.")).assertExists()
        compose.onNodeWithText(if (english) "Check and reapply" else "확인하고 재적용").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, opens) }
        compose.onNodeWithText(if (english) "Apps to reapply" else "다시 적용할 앱").assertExists()
        compose.onNodeWithText(if (english) "Could not check the current app state." else "현재 앱 상태를 확인하지 못했어요.").performScrollTo().assertExists()
        captureDialog("$name-select")
        compose.onNode(isToggleable() and hasText("Weather")).performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText(if (english) "2 selected · Next" else "2개 선택 · 다음").performClick()
        compose.onNodeWithText(if (english) "Reapply to 2" else "2개 재적용").assertIsNotEnabled()
        captureDialog("$name-confirm")
        compose.onNode(isToggleable() and hasText(if (english) "I agree to cancel the restore request and hide again" else "복원 요청을 취소하고 다시 숨기는 데 동의해요")).performScrollTo().performClick()
        compose.onNodeWithText(UiText.text(controller.get(),"앱 다시 고르기")).performClick()
        compose.onNode(isToggleable() and hasText("Weather")).performScrollTo().assertIsOn().performClick()
        compose.onNode(isToggleable() and hasText("Music")).performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText(if (english) "2 selected · Next" else "2개 선택 · 다음").performClick()
        compose.onNodeWithText(if (english) "Reapply to 2" else "2개 재적용").assertIsNotEnabled()
        compose.onNode(isToggleable() and hasText(if (english) "I agree to cancel the restore request and hide again" else "복원 요청을 취소하고 다시 숨기는 데 동의해요")).performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText(if (english) "Reapply to 2" else "2개 재적용").performClick()
        compose.runOnIdle { assertEquals(setOf("demo.restore2", "demo.other"), applied) }
    }

    private fun captureDialog(name: String) {
        compose.waitForIdle()
        capture(name, checkNotNull(ShadowDialog.getLatestDialog().window).decorView)
    }

    private fun capture(name: String, view: View) {
        compose.waitForIdle()
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle { view.draw(Canvas(bitmap)) }
        check(bitmap.width > 100 && bitmap.height > 100)
        val dir = File(checkNotNull(System.getProperty("screenshotDir")))
        dir.mkdirs()
        File(dir, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }
}
