package app.bluedotoff

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import app.bluedotoff.core.*
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import androidx.compose.ui.platform.ComposeView
import android.view.ViewGroup
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import androidx.test.espresso.IdlingPolicies
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="ko-rKR-w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DetailActionTest {
    @get:Rule val compose=createEmptyComposeRule()
    private lateinit var controller:ActivityController<ComponentActivity>

    @Before fun create(){IdlingPolicies.setMasterPolicyTimeout(3,TimeUnit.SECONDS);controller=Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()}
    @After fun destroy(){
        val content=controller.get().findViewById<ViewGroup>(android.R.id.content)
        for(i in 0 until content.childCount)(content.getChildAt(i) as? ComposeView)?.disposeComposition()
        content.removeAllViews();controller.pause().stop().destroy();shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun verifiedAppliedDisablesHideButKeepsRestoreAvailable(){
        showDetail(entry(TargetState.APPLIED,enabled=true,settlingVerified=true))
        // No grey "적용 중" button: the state is shown above it (owner 2026-10-22).
        compose.onNode(hasText("적용 중") and hasClickAction()).assertDoesNotExist()
        compose.onNodeWithText("원래 표시 상태로 복원").assertIsEnabled()
    }

    @Test fun unverifiedAppliedRemainsRetryable(){
        showDetail(entry(TargetState.APPLIED,enabled=true,settlingVerified=false))
        compose.onNodeWithText("bluedotOFF 재적용").assertIsEnabled()
        compose.onNodeWithText("숨김이 유지되는지 다시 확인해야 해요.").assertExists()
    }
    @Test fun recoverableFailureRemainsRetryable(){
        showDetail(entry(TargetState.FAILED_SAFE,enabled=true,settlingVerified=false,error="작업을 중단했고 원래 상태를 확인했어요."))
        compose.onNodeWithText("bluedotOFF 재적용").assertIsEnabled()
        compose.onNodeWithText("원래 표시 상태로 복원").assertIsEnabled()
    }

    @Test fun pendingRestoreShowsCurrentReasonAlongsideOriginalOffHistory(){
        showDetail(entry(TargetState.NEEDS_REVIEW,enabled=true,settlingVerified=false,
            error="복원을 확인하지 못했습니다. 추가 변경을 차단했습니다.").copy(originalBit=0,restoreRequested=true))
        compose.onNodeWithText("복원을 완료하지 못했어요. 이 앱의 자동 재적용은 중지했어요.").assertExists()
        val reason=compose.onNodeWithText("원래대로 되돌렸는지 확인하지 못했어요. 안전을 위해 이 앱은 더 바꾸지 않아요.")
        val original=compose.onNodeWithText("등록할 때부터 표시가 꺼져 있던 앱이에요. 복원해도 꺼진 상태 그대로예요.")
        org.junit.Assert.assertTrue(reason.fetchSemanticsNode().positionInRoot.y < original.fetchSemanticsNode().positionInRoot.y)
        org.junit.Assert.assertEquals("확인 필요",TargetState.NEEDS_REVIEW.label())
    }

    @Test fun latestReadShowingResetAllowsReapplyDespiteOlderAppliedRecord(){
        showDetail(entry(TargetState.APPLIED,enabled=true,settlingVerified=true),fineFlags=0x80301)
        compose.onNodeWithText("재적용 필요").assertExists()
        compose.onNodeWithText("bluedotOFF 재적용").assertIsEnabled()
    }
    private fun showDetail(e:Entry,fineFlags:Int=0x80201){
        val snapshot=Snapshot(e.identity,e.label,listOf(e.identity.packageName),true,true,true,false,fineFlags,0x301,0,4,4,false)
        val model=UiModel(gate=Gate.READY,page=Page.DETAIL,entries=listOf(e),candidates=listOf(snapshot),selected=e.identity.packageName,connected=true,freshPackages=setOf(e.identity.packageName))
        controller.get().setContent{BlueDotApp(model,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
        compose.waitForIdle()
    }

    private fun entry(state:TargetState,enabled:Boolean,settlingVerified:Boolean,error:String="")=Entry(
        Identity("demo.weather",0,10792,listOf("demo"),1,1,1),"날씨",256,enabled,state,
        1728000000000,"demo","demo",true,error=error,settlingVerified=settlingVerified)
}
