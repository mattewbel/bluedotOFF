package app.bluedotoff

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.platform.ComposeView
import app.bluedotoff.core.*
import java.io.File
import org.junit.After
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

/** Native captures of the management exclusion dialogs. All app labels are synthetic. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w320dp-h720dp-xxhdpi",fontScale=1.5f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ManagementRenderTest {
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

    @Test fun lockedSingleExclusionDialogFitsNarrowLargeText() {
        val e = entry("synthetic.locked", "합성 잠금", TargetState.FAILED_ROLLBACK)
        show(UiModel(gate = Gate.READY, page = Page.DETAIL, entries = listOf(e), selected = e.identity.packageName))
        compose.onNodeWithText("관리에서 제외").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText("관리에서 제외할까요?").assertExists()
        compose.onNodeWithText("합성 잠금 앱을 관리 목록에서 제외해요. 권한은 바뀌지 않고 원래 기록과 잠금은 보관돼요. 복원이 완료된 것으로 확인되는 건 아니에요.").assertExists()
        val confirm = compose.onNode(hasText("제외") and hasAnyAncestor(isDialog()))
        confirm.assertIsDisplayed().assertIsEnabled()
        captureDialog("management-ko-locked-single")
    }

    @Test fun sharedGroupExclusionUsesBothSyntheticLabels() {
        val a = entry("synthetic.shared.a", "합성 공유 하나", TargetState.NEEDS_REVIEW)
        val b = entry("synthetic.shared.b", "합성 공유 둘", TargetState.NEEDS_REVIEW)
        val grouped = a.copy(groupIdentities = listOf(a.identity, b.identity))
        val peer = b.copy(groupIdentities = listOf(a.identity, b.identity))
        show(UiModel(gate = Gate.READY, page = Page.DETAIL, entries = listOf(grouped, peer), selected = a.identity.packageName))
        compose.onNodeWithText("관리에서 제외").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText("합성 공유 하나 · 합성 공유 둘 앱을 관리 목록에서 제외해요. 권한은 바뀌지 않고 원래 기록과 잠금은 보관돼요. 복원이 완료된 것으로 확인되는 건 아니에요.").assertExists()
        compose.onNode(hasText("제외") and hasAnyAncestor(isDialog())).assertIsDisplayed().assertIsEnabled()
        captureDialog("management-ko-shared-group")
    }

    @Test @Config(qualifiers = "en-rUS-w412dp-h915dp-xxhdpi",fontScale=1f)
    fun excludedListResumeDialogAndBusyState() {
        val e = entry("synthetic.excluded", "Synthetic excluded app", TargetState.FAILED_ROLLBACK)
            .copy(managementExcluded = true, managementRevision = 1)
        val model = mutableStateOf(UiModel(gate = Gate.READY, page = Page.SETTINGS, entries = listOf(e)))
        controller.get().setContent {
            BlueDotApp(model.value, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, openExcluded = {
                model.value = model.value.copy(page = Page.EXCLUDED)
            })
        }
        compose.waitForIdle()
        compose.onNodeWithText(t("제외한 앱")).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Synthetic excluded app", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(t("다시 관리")).performScrollTo().performClick()
        compose.onNodeWithText(t("다시 관리할까요?")).assertExists()
        compose.onNodeWithText(t("Synthetic excluded app의 관리 제외를 해제해요. 원래 기록을 보관하고 현재 상태를 다시 확인해요. 이 버튼 자체는 권한을 바꾸지 않아요.")).assertExists()
        compose.onNode(hasText(t("다시 관리")) and hasAnyAncestor(isDialog())).assertIsDisplayed().assertIsEnabled()
        captureDialog("management-en-resume")
        compose.onNode(hasText(t("다시 관리")) and hasAnyAncestor(isDialog())).performClick()
        // Excluded detail/list has no ordinary apply or restore action.
        compose.onNodeWithText("bluedotOFF 재적용").assertDoesNotExist()
        compose.onNodeWithText("원래 표시 상태로 복원").assertDoesNotExist()
    }

    @Test fun busyDisablesExclusionAndResumeConfirmActions() {
        val e = entry("synthetic.busy", "합성 대기 앱", TargetState.FAILED_ROLLBACK)
        val model = mutableStateOf(UiModel(gate = Gate.READY, page = Page.DETAIL, entries = listOf(e), selected = e.identity.packageName))
        controller.get().setContent { BlueDotApp(model.value, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}) }
        compose.waitForIdle()
        compose.onNodeWithText("관리에서 제외").performScrollTo().performClick()
        compose.runOnIdle { model.value = model.value.copy(busy = true) }
        compose.onNode(hasText("제외") and hasAnyAncestor(isDialog())).assertIsNotEnabled()

        val excluded = e.copy(managementExcluded = true, managementRevision = 1)
        compose.runOnIdle { model.value = UiModel(gate = Gate.READY, page = Page.EXCLUDED, entries = listOf(excluded)) }
        compose.onNodeWithText("다시 관리").performScrollTo().performClick()
        compose.runOnIdle { model.value = model.value.copy(busy = true) }
        compose.onNode(hasText("다시 관리") and hasAnyAncestor(isDialog())).assertIsNotEnabled()
    }

    @Test fun excludedDetailNeverOffersApplyOrRestore() {
        val e = entry("synthetic.excluded-detail", "합성 제외 상세 앱", TargetState.FAILED_ROLLBACK)
            .copy(managementExcluded = true, managementRevision = 1, restoreRequested = true)
        show(UiModel(gate = Gate.READY, page = Page.DETAIL, entries = listOf(e), selected = e.identity.packageName))
        compose.onNodeWithText("관리에서 제외됨").assertExists()
        compose.onNodeWithText("bluedotOFF 재적용").assertDoesNotExist()
        compose.onNodeWithText("원래 표시 상태로 복원").assertDoesNotExist()
    }

    private fun entry(pkg: String, label: String, state: TargetState) = Entry(
        Identity(pkg, 0, 10792, listOf("synthetic"), 1, 1, 1), label, 0, true, state,
        1728000000000, "synthetic", "synthetic", true, error = "synthetic locked record",
        groupIdentities = emptyList(), settlingVerified = false
    )

    private fun t(source: String) = UiText.text(controller.get(), source)

    private fun show(model: UiModel) {
        controller.get().setContent {
            BlueDotApp(model, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
        }
        compose.waitForIdle()
    }

    private fun captureDialog(name: String) {
        compose.waitForIdle()
        val view = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
        capture(name, view)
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
