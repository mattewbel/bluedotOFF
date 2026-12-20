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
import android.content.Intent
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import androidx.compose.ui.test.*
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

/** Real Compose renderer with simulated data on the JVM. No phone, Shizuku or metadata writes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="ko-rKR-w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoffeeSupportTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var controller: ActivityController<ComponentActivity>
    // A JVM has no Android hardware video surface. Render the real reduced-motion route.
    private val duration=android.animation.ValueAnimator::class.java.getDeclaredMethod("setDurationScale",Float::class.javaPrimitiveType)
    private val oldDuration=android.animation.ValueAnimator.getDurationScale()
    @Before fun create() {
        duration.invoke(null,0f)
        assertFalse(android.animation.ValueAnimator.areAnimatorsEnabled())
        controller=Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
    }
    @After fun destroy() {
        duration.invoke(null,oldDuration)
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
        val prefix="134-"
        File(dir,"$prefix$name.png").outputStream().use{check(image.compress(Bitmap.CompressFormat.PNG,100,it))}
        image.recycle()
    }

    private fun click(text:String){
        compose.onNodeWithText(text).performScrollTo().assertIsDisplayed().performClick()
        compose.waitForIdle()
    }

    @Test fun supporterRequestNeedsExplicitTapAndIncludesOptInWithoutDiagnostics(){
        val activity=controller.get()
        val app=shadowOf(activity.application)
        val style=Appearance(activity)
        val watch=BackgroundWatch.enabled(activity)
        val m=model(true,page=Page.SETTINGS).copy(autoManagement=true,autoPermission=true,
            backgroundWatch=false,automaticReady=true,watchRunning=false)
        activity.setContent {
            CompositionLocalProvider(LocalAppearance provides style){
                BlueDotApp(m,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
            }
        }
        compose.waitForIdle()
        val entry=CoffeeEntry.current
        compose.onNodeWithText("감시를 끈 상태에서도 Wi-Fi에 연결하면 위젯의 새로고침으로 한 번씩 확인할 수 있어요.").assertExists()
        compose.onNodeWithText("버전").performScrollTo()
        save("settings")
        click(entry.label)
        compose.onNodeWithText("함께해 주셔서 고마워요.").assertExists()
        compose.onNodeWithText("Ko-fi에서 응원하기").assertExists()
        compose.onNodeWithText("Ko-fi 후원은 준비 중이에요.").assertDoesNotExist()
        assertNull(app.nextStartedActivity)
        save("coffee",true)
        click("후원자 감사 명단")
        assertNull(app.nextStartedActivity)
        compose.onNodeWithText("메일의 ‘보낸 사람’을 Ko-fi 후원 때 쓴 주소로 맞추고 닉네임을 보내 주세요.").assertIsDisplayed()
        compose.onNodeWithText("후원과 공개 동의가 확인되면 다음 GitHub 릴리스 글에 후원자로 닉네임만 한 번 올려요.").assertIsDisplayed()
        compose.onNodeWithText("글은 계속 공개돼요.").assertIsDisplayed()
        compose.onNodeWithText("게시 전까지 같은 주소에서 메일로 취소할 수 있어요.").assertIsDisplayed()
        compose.onNodeWithText("보내신 메일 주소로 개발자가 후원 내역을 확인해요.").assertIsDisplayed()
        save("thanks",true)
        click("신청 메일 쓰기")
        val mail=app.nextStartedActivity
        assertEquals(Intent.ACTION_SENDTO,mail.action)
        assertEquals("mailto",mail.data?.scheme)
        assertEquals("mailto:$SUPPORT_EMAIL",mail.dataString!!.substringBefore("?"))
        assertEquals(listOf(SUPPORT_EMAIL),mail.getStringArrayExtra(Intent.EXTRA_EMAIL)?.toList())
        assertEquals("bluedotOFF · Ko-fi · GitHub Thanks to",mail.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals(setOf(Intent.EXTRA_EMAIL,Intent.EXTRA_TEXT,Intent.EXTRA_SUBJECT),mail.extras!!.keySet())
        val text=mail.getStringExtra(Intent.EXTRA_TEXT)!!
        assertTrue(text.startsWith("공개할 닉네임"))
        assertEquals("공개할 닉네임\n\n\n제 이메일 주소로 Ko-fi 후원을 확인하고, 다음 bluedotOFF GitHub 릴리스의 Thanks to에 후원자로 제 닉네임만 한 번 공개하는 데 동의합니다.",text)
        val subject=mail.getStringExtra(Intent.EXTRA_SUBJECT)!!
        assertEquals("mailto:$SUPPORT_EMAIL?subject=${android.net.Uri.encode(subject)}&body=${android.net.Uri.encode(text)}",mail.dataString)
        assertFalse(text.contains("demo.weather"))
        assertNull(mail.clipData)
        assertNull(app.nextStartedActivity)
        controller.pause().stop().restart().start().resume().visible()
        compose.waitForIdle()
        assertNull(app.nextStartedActivity)
        click("닫기")
        compose.onNodeWithText(entry.label).assertIsDisplayed()
        assertEquals(watch,BackgroundWatch.enabled(activity))
    }

    private fun dialog(entry:CoffeeEntry){
        controller.get().setContent{
            var visible by remember { mutableStateOf(true) }
            androidx.compose.material3.MaterialTheme {
                if(visible)CoffeeDialog(entry){visible=false}
            }
        }
        compose.waitForIdle()
    }

    @Test fun unconfiguredRecipientKeepsTheLocalScene(){
        dialog(CoffeeEntry(true,""))
        compose.onNodeWithText("Ko-fi에서 응원하기").assertDoesNotExist()
        compose.onNodeWithText("Ko-fi 후원은 준비 중이에요.").assertExists()
        compose.onNodeWithText("후원자 감사 명단").assertDoesNotExist()
        click("닫기")
        assertNull(shadowOf(controller.get().application).nextStartedActivity)
    }

    @Test fun settingsOpensOnlyTheVerifiedProfileAfterExplicitTap(){
        val activity=controller.get()
        val app=shadowOf(activity.application)
        val style=Appearance(activity)
        val m=model(true,page=Page.SETTINGS).copy(connected=false,backgroundWatch=false)
        activity.setContent {
            CompositionLocalProvider(LocalAppearance provides style){
                BlueDotApp(m,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
            }
        }
        click("빼꼼이에게 커피 한 잔")
        compose.onNodeWithText("브라우저에서 Ko-fi가 열려요.").assertExists()
        assertNull(app.nextStartedActivity)
        click("Ko-fi에서 응원하기")
        val launched=app.nextStartedActivity
        assertEquals(Intent.ACTION_VIEW,launched.action)
        assertTrue(launched.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertEquals("https://ko-fi.com/bluedotoff",launched.dataString)
        assertNull(launched.extras)
        assertNull(launched.clipData)
        assertNull(app.nextStartedActivity)
        controller.pause().stop().restart().start().resume().visible()
        compose.waitForIdle()
        assertNull(app.nextStartedActivity)
        click("닫기")
        assertNull(app.nextStartedActivity)
    }

    @Test fun rapidSecondSupportTapDoesNotOpenTwoBrowserTabs(){
        val activity=controller.get()
        val app=shadowOf(activity.application)
        val launcher=CoffeeLauncher()
        repeat(2){launcher.open(activity,checkNotNull(CoffeeEntry.current.external()),"브라우저를 열 수 없어요.")}
        assertEquals("https://ko-fi.com/bluedotoff",app.nextStartedActivity.dataString)
        assertNull(app.nextStartedActivity)
    }

    @Test fun noPaymentEditionKeepsTheFreeScene(){
        val entry=CoffeeEntry(false,"test_only")
        assertNull(entry.external())
        assertEquals("고마운 분들",entry.label)
        dialog(entry)
        compose.onNodeWithText("모든 기능과 테마는 계속 무료예요.").assertExists()
        compose.onAllNodesWithText("Ko-fi",substring=true).assertCountEquals(0)
        save("thanks-only",true)
        compose.onNodeWithText("후원자 감사 명단").assertDoesNotExist()
        compose.onAllNodesWithText("후원",substring=true).assertCountEquals(0)
        click("닫기")
        assertNull(shadowOf(controller.get().application).nextStartedActivity)
    }

    @Test fun validProfileRequiresASecondTapAndNeverRelaunches(){
        val activity=controller.get()
        val app=shadowOf(activity.application)
        dialog(CoffeeEntry(true,"test_only"))
        assertNull(app.nextStartedActivity)
        save("coffee-preview",true)
        click("Ko-fi에서 응원하기")
        val intent=app.nextStartedActivity
        assertEquals(Intent.ACTION_VIEW,intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertEquals("https://ko-fi.com/test_only",intent.dataString)
        assertNull(intent.extras)
        assertNull(intent.clipData)
        assertNull(app.nextStartedActivity)
        controller.pause().stop().restart().start().resume().visible()
        compose.waitForIdle()
        assertNull(app.nextStartedActivity)
        click("닫기")
    }

    @Test fun noHandlerGivesFeedbackAndDialogCanStillClose(){
        val activity=controller.get()
        val blocked=object:android.content.ContextWrapper(activity){
            override fun startActivity(intent:Intent){
                if(intent.action==Intent.ACTION_VIEW)throw android.content.ActivityNotFoundException()
                throw SecurityException("test refusal")
            }
        }
        activity.setContent{
            CompositionLocalProvider(androidx.compose.ui.platform.LocalContext provides blocked){
                var visible by remember { mutableStateOf(true) }
                if(visible)CoffeeDialog(CoffeeEntry(true,"test_only")){visible=false}
            }
        }
        click("Ko-fi에서 응원하기")
        assertEquals("브라우저를 열 수 없어요.",org.robolectric.shadows.ShadowToast.getTextOfLatestToast().toString())
        click("후원자 감사 명단")
        click("신청 메일 쓰기")
        assertEquals("메일 앱을 열 수 없어요.",org.robolectric.shadows.ShadowToast.getTextOfLatestToast().toString())
        click("닫기")
        assertNull(shadowOf(activity.application).nextStartedActivity)
    }

    @Test fun rapidSecondTapDoesNotDuplicateDraft(){
        val activity=controller.get()
        val launcher=CoffeeLauncher()
        val app=shadowOf(activity.application)
        repeat(2){launcher.open(activity,nicknameDraft(activity),"메일 앱을 열 수 없어요.")}
        assertEquals(Intent.ACTION_SENDTO,app.nextStartedActivity.action)
        assertNull(app.nextStartedActivity)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        launcher.open(activity,nicknameDraft(activity),"메일 앱을 열 수 없어요.")
        assertEquals(Intent.ACTION_SENDTO,app.nextStartedActivity.action)
    }

    @Test fun widgetHintTracksAvailabilityAndBackReturnsToTheScene(){
        val activity=controller.get()
        val valid=model(true,page=Page.SETTINGS).copy(autoManagement=true,autoPermission=true,
            backgroundWatch=false,automaticReady=true,watchRunning=false)
        var state by mutableStateOf(valid)
        val hint="감시를 끈 상태에서도 Wi-Fi에 연결하면 위젯의 새로고침으로 한 번씩 확인할 수 있어요."
        val style=Appearance(activity)
        activity.setContent {
            CompositionLocalProvider(LocalAppearance provides style){
                BlueDotApp(state,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
            }
        }
        compose.onNodeWithText(hint).assertExists()
        for(disabled in listOf(valid.copy(automaticReady=false),valid.copy(autoPermission=false),
            valid.copy(backgroundWatch=true),valid.copy(watchRunning=true),valid.copy(autoManagement=false))){
            compose.runOnIdle { state=disabled }
            compose.onNodeWithText(hint).assertDoesNotExist()
        }
        compose.runOnIdle { state=valid }
        click(CoffeeEntry.current.label)
        click("후원자 감사 명단")
        compose.runOnIdle {
            val d=org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog
            d.onBackPressedDispatcher.onBackPressed()
        }
        compose.onNodeWithText("함께해 주셔서 고마워요.").assertExists()
        click("닫기")
        assertNull(shadowOf(activity.application).nextStartedActivity)
    }

    @Test fun invalidAddressesNeverOpenAndMediaIsLocal(){
        for(s in listOf(""," ","/other","name?test","@someone","..","a.b","a%b","https://ko-fi.com/name","name#fragment","x".repeat(100))){
            assertNull(CoffeeEntry(true,s).external())
        }
        val c=controller.get()
        c.resources.openRawResourceFd(R.raw.peek_coffee).use { assertTrue(it.length>0) }
        assertNotNull(c.getDrawable(R.drawable.peek_coffee))
        val film=CoffeeFilm(c)
        film.finish();film.finish()
        assertEquals(0f,film.alpha,0f)
    }

    @Test @Config(qualifiers="ko-rKR-w740dp-h360dp-night-mdpi")
    fun landscapeCanReachEveryAction(){
        dialog(CoffeeEntry.current)
        save("landscape",true)
        compose.onNodeWithText("Ko-fi에서 응원하기").performScrollTo().assertIsDisplayed()
        click("후원자 감사 명단")
        save("landscape-thanks",true)
        compose.onNodeWithText("신청 메일 쓰기").performScrollTo().assertIsDisplayed()
        click("닫기")
    }

    @Test @Config(qualifiers="ko-rKR-w320dp-h520dp-mdpi",fontScale=2f)
    fun largeKoreanOfferKeepsWholeAccessibleLabelsAndReachableActions(){
        dialog(CoffeeEntry.current)
        fun reachable(label:String){
            val node=compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().assertHasClickAction()
                .fetchSemanticsNode()
            assertTrue(node.boundsInRoot.width>=node.size.width-1)
            assertTrue(node.boundsInRoot.height>=node.size.height-1)
        }
        reachable("Ko-fi에서 응원하기")
        reachable("후원자 감사 명단")
        reachable("닫기")
        save("ko-large-offer",true)
        click("후원자 감사 명단")
        compose.onNodeWithText("보내신 메일 주소로 개발자가 후원 내역을 확인해요.").performScrollTo().assertIsDisplayed()
        reachable("신청 메일 쓰기")
        save("ko-large-thanks",true)
        click("닫기")
        assertNull(shadowOf(controller.get().application).nextStartedActivity)
    }

    @Test @Config(qualifiers="en-rUS-w320dp-h520dp-mdpi")
    fun smallEnglishSupporterOptInStaysReachable(){
        org.robolectric.RuntimeEnvironment.setFontScale(1.75f)
        dialog(CoffeeEntry.current)
        compose.onNodeWithText("Support on Ko-fi").performScrollTo().assertIsDisplayed().assertHasClickAction()
        save("en-large-offer",true)
        click("Supporter credits")
        save("en-large-thanks",true)
        compose.onNodeWithText("Send your nickname from the email address you used to support us on Ko-fi.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("The developer uses your sender address to verify your support.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Once we confirm your support and consent, we’ll list only your nickname once as a supporter in the next GitHub release post. The post stays public. To cancel, email us from the same address before publication.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Write request email").performScrollTo().assertIsDisplayed().assertHasClickAction()
        click("Close")
        assertNull(shadowOf(controller.get().application).nextStartedActivity)
    }

    @Test @Config(qualifiers="en-rUS-w320dp-h520dp-mdpi")
    fun largeTextAndSmallScreenAllowClosingWithoutAnIntent(){
        org.robolectric.RuntimeEnvironment.setFontScale(1.75f)
        dialog(CoffeeEntry(true,""))
        save("small-large-text",true)
        compose.onNodeWithText("Supporter credits").assertDoesNotExist()
        click("Close")
        assertNull(shadowOf(controller.get().application).nextStartedActivity)
    }

    @Test @Config(qualifiers="en-rUS-w390dp-h844dp-mdpi")
    fun englishDraftUsesOnlyThePublicNicknameAndExplicitSupporterConsent(){
        dialog(CoffeeEntry.current)
        val app=shadowOf(controller.get().application)
        click("Supporter credits")
        save("english-thanks",true)
        assertNull(app.nextStartedActivity)
        click("Write request email")
        val intent=app.nextStartedActivity
        assertEquals(Intent.ACTION_SENDTO,intent.action)
        assertEquals("Nickname to publish\n\n\nI agree to the use of my email address to verify my Ko-fi support and to the public listing of just my nickname as a supporter once in the Thanks to section of the next bluedotOFF release on GitHub.",intent.getStringExtra(Intent.EXTRA_TEXT))
        assertNull(intent.clipData)
        assertNull(app.nextStartedActivity)
    }

    @Test fun missingOrInvalidProfileDoesNotOfferEnrollment(){
        dialog(CoffeeEntry(true,"../other"))
        compose.onNodeWithText("Ko-fi에서 응원하기").assertDoesNotExist()
        compose.onNodeWithText("후원자 감사 명단").assertDoesNotExist()
        compose.onNodeWithText("신청 메일 쓰기").assertDoesNotExist()
        click("닫기")
        assertNull(shadowOf(controller.get().application).nextStartedActivity)
    }
}
