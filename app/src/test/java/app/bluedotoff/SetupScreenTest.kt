package app.bluedotoff

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.ProgressBar
import android.widget.ScrollView
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.bluedotoff.adb.*
import app.bluedotoff.core.SetupFlow
import app.bluedotoff.core.SetupStage
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class,qualifiers="ko-rKR-w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupScreenTest {
    /** The setup dialogs are the shared Compose panels (ScopeDialogs). */
    @get:Rule val compose=createEmptyComposeRule()
    /** Step 9 choice card: the clickable box around its title row. */
    private fun card(views:List<View>,title:String)=views.filterIsInstance<TextView>().single{it.text.toString()==title}.parent.parent as View
    @Test fun setupGroupsFollowTheActualQuestionAcrossRoutes(){
        for(route in listOf("wifi","pc","shizuku"))for(battery in listOf(false,true)){
            val facts=app.bluedotoff.core.SetupFacts(verified=true,paired=true,pcStart=route!="wifi",
                pcHelper=route!="wifi",shizuku=route=="shizuku",applicationScopeResolved=false,
                finalCheckResolved=false,batteryChoiceRequired=battery,batteryChoiceResolved=false)
            fun group(f:app.bluedotoff.core.SetupFacts)=setupGroup(SetupFlow.presentation(f).stage)
            assertEquals(1,group(facts.copy(verified=false)))
            assertEquals(if(battery)2 else 3,group(facts))
            assertEquals(3,group(facts.copy(batteryChoiceResolved=true)))
            assertEquals(3,group(facts.copy(batteryChoiceResolved=true,applicationScopeResolved=true)))
        }
    }
    @Test fun usbBatteryOfferStaysInManagementAndHasAnExplicitSkip(){
        runtime.finalCheckResolved=false;runtime.managementChoiceResolved=false;runtime.batteryChoiceRequired=true;runtime.batteryChoiceResolved=false
        runtime.paired=true;runtime.connectEndpoint=LocalAdbDiscovery.Endpoint("saved",42000)
        show("111-usb-management");session.skipManagement();shadowOf(Looper.getMainLooper()).idle()
        val activity=controller!!.get()
        fun views()=descendants(activity.findViewById<ViewGroup>(android.R.id.content))
        assertTrue(views().filterIsInstance<TextView>().any{it.text=="관리 방법   2 / 3   ›"})
        assertTrue(views().filterIsInstance<Button>().any{it.text==BatteryOptimization.TITLE})
        assertEquals(3,views().filterIsInstance<ProgressBar>().single().max)
        assertEquals(2,views().filterIsInstance<ProgressBar>().single().progress)
        views().filterIsInstance<TextView>().single{it.text=="나중에"}.performClick()
        assertTrue(runtime.batteryChoiceResolved)
        assertNotEquals(SetupStage.BATTERY_OPTIMIZATION,SetupFlow.stage(session.facts))
    }
    private fun descendants(root:View):List<View> = listOf(root)+(if(root is ViewGroup)(0 until root.childCount).flatMap{descendants(root.getChildAt(it))}else emptyList())
    @Test fun progressDoesNotColorPreparedFutureStepsAndOpensSharedStyleList(){
        runtime.notifications=false
        val views=show("24-notification-current-progress")
        assertEquals(2,SetupFlow.presentation(session.facts).progress)
        assertTrue(views.filterIsInstance<TextView>().none{it.text.contains("완료한 단계")})
        val bar=views.filterIsInstance<ProgressBar>().single()
        val bitmap=Bitmap.createBitmap(bar.width,bar.height,Bitmap.Config.ARGB_8888)
        bar.draw(Canvas(bitmap))
        val gap=3*context.resources.displayMetrics.density;val segment=(bar.width-gap*2)/3f
        val pending=BlueDotAppearance.scheme(context).outlineVariant.toArgb()
        assertEquals(3,bar.max)
        assertEquals(1,bar.progress)
        assertEquals("기기 연결   1 / 3",(bar.parent as View).stateDescription)
        for(i in 1..2)assertEquals(pending,bitmap.getPixel((i*(segment+gap)+segment/2).toInt(),bar.height/2))
        bitmap.recycle()
        (bar.parent as View).performClick();shadowOf(Looper.getMainLooper()).idle()
        val dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(dialog.isShowing)
        val view=dialog.window!!.decorView
        view.measure(View.MeasureSpec.makeMeasureSpec(context.resources.displayMetrics.widthPixels,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(context.resources.displayMetrics.heightPixels,View.MeasureSpec.AT_MOST));view.layout(0,0,view.measuredWidth,view.measuredHeight)
        val capture=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888);view.draw(Canvas(capture))
        File(System.getProperty("screenshotDir"),"24-setup-steps-dialog.png").outputStream().use{capture.compress(Bitmap.CompressFormat.PNG,100,it)};capture.recycle()
    }
    @Test @Config(sdk=[30]) fun unsupportedOlderAndroidStillShowsItsExplanation(){
        runtime.supported=false
        val views=show("79-unsupported-sdk30")
        assertTrue(views.filterIsInstance<TextView>().any{it.text=="이 기기의 지원 여부를 확인할 수 없어요"})
        assertTrue(views.filterIsInstance<Button>().isEmpty())
    }
    private fun optionalWatchAlert(shizuku:Boolean,deny:Boolean){
        runtime.pcStart=true;runtime.shizuku=shizuku;runtime.notifications=false
        runtime.wifiConnected=false;runtime.wireless=false
        val views=show(if(shizuku)"133-shizuku-alert" else "133-pc-alert")
        val activity=controller!!.get()
        val text=views.filterIsInstance<TextView>().map{it.text.toString()}
        assertTrue(text.contains("감시가 멈추면 알려드릴까요?") && text.contains("알림을 허용하지 않아도 연결할 수 있어요."))
        assertFalse(text.any{it.contains("분할 화면")||it.contains("페어링 코드")})
        assertTrue(views.none{it is GuideArtwork})
        if(deny){
            views.filterIsInstance<Button>().single{it.text=="알림 허용"}.performClick()
            activity.onRequestPermissionsResult(70,arrayOf("android.permission.POST_NOTIFICATIONS"),
                intArrayOf(android.content.pm.PackageManager.PERMISSION_DENIED))
        }
        descendants(activity.findViewById<ViewGroup>(android.R.id.content))
            .filterIsInstance<TextView>().single{it.text=="알림 없이 계속"}.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(if(shizuku)SetupStage.SHIZUKU_START else SetupStage.PC_START,SetupFlow.stage(session.facts))
        assertFalse(runtime.notifications)
        assertEquals(0,runtime.pairCalls)
        compose.onNodeWithText("분할 화면으로 계속").assertDoesNotExist()
    }
    private fun cancelAlert(shizuku:Boolean,chosenHere:Boolean){
        runtime.pcStart=true;runtime.shizuku=shizuku;runtime.notifications=false
        show("133-back-$shizuku-$chosenHere")
        val activity=controller!!.get()
        if(chosenHere)activity.intent.putExtra("app.bluedotoff.PC_CHOSEN_HERE",true)
        activity.onBackPressedDispatcher.onBackPressed()
        shadowOf(Looper.getMainLooper()).idle()
        compose.onNodeWithText("분할 화면으로 계속").assertDoesNotExist()
        assertEquals(!chosenHere,activity.isFinishing)
        assertEquals(!chosenHere,runtime.pcStart)
        assertEquals(shizuku && !chosenHere,runtime.shizuku)
        assertFalse(session.facts.notificationResolved)
    }
    @Test fun pcAlertBackUndoesThisSelection()=cancelAlert(false,true)
    @Test fun shizukuAlertBackUndoesThisSelection()=cancelAlert(true,true)
    @Test fun pcAlertBackKeepsEarlierSelection()=cancelAlert(false,false)
    @Test fun pcAlertContinuesInOneTap()=optionalWatchAlert(false,false)
    @Test fun shizukuAlertCanContinueAfterDenial()=optionalWatchAlert(true,true)
    @Test fun backAfterNotificationDenialOffersRetryAndExplicitSplitScreenContinue(){
        runtime.notifications=false;runtime.developer=false
        val views=show("79-notification-before-request");val activity=controller!!.get()
        views.filterIsInstance<Button>().single().performClick()
        assertEquals(SetupStage.NOTIFICATION_PERMISSION,SetupFlow.stage(session.facts))
        activity.onRequestPermissionsResult(70,arrayOf("android.permission.POST_NOTIFICATIONS"),intArrayOf(android.content.pm.PackageManager.PERMISSION_DENIED))
        assertEquals(SetupStage.NOTIFICATION_PERMISSION,SetupFlow.stage(session.facts))
        activity.onBackPressedDispatcher.onBackPressed()
        assertFalse(activity.isFinishing)
        compose.onNodeWithText("알림 허용").assertIsEnabled()
        compose.onNodeWithText("분할 화면으로 계속").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(SetupStage.DEVELOPER_OPTIONS_OFF,SetupFlow.stage(session.facts))
    }
    @Test fun notificationGrantMovesToDeveloperOnlyAfterTheCallback(){
        runtime.notifications=false;runtime.developer=false
        val views=show("79-notification-wait");val activity=controller!!.get()
        views.filterIsInstance<Button>().single().performClick();runtime.notifications=true;session.refresh()
        assertEquals(SetupStage.NOTIFICATION_PERMISSION,SetupFlow.stage(session.facts))
        activity.onRequestPermissionsResult(70,arrayOf("android.permission.POST_NOTIFICATIONS"),intArrayOf(android.content.pm.PackageManager.PERMISSION_GRANTED))
        assertEquals(SetupStage.DEVELOPER_OPTIONS_OFF,SetupFlow.stage(session.facts))
    }
    @Test fun splitScreenIsExplicitlyHighlightedInManualPairing(){
        runtime.notifications=false;session.skipNotifications();runtime.pairEndpoint=LocalAdbDiscovery.Endpoint("own",37000)
        val views=show("79-manual-split")
        assertTrue(views.filterIsInstance<TextView>().any{it.text=="분할 화면으로 두 앱을 함께 열어주세요"})
        assertTrue(views.filterIsInstance<EditText>().isNotEmpty())
    }
    @Test fun nearbyPermissionIsRequestedBeforeLeavingForWirelessSettings(){
        runtime.wireless=false;runtime.broad=false
        val views=show("15-first-wireless-handoff")
        val activity=controller!!.get();views.filterIsInstance<Button>().single().performClick()
        assertEquals("android.content.pm.action.REQUEST_PERMISSIONS",shadowOf(activity).nextStartedActivity.action)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals(listOf("android.permission.ACCESS_LOCAL_NETWORK"),shadowOf(activity).lastRequestedPermission.requestedPermissions.toList())
        assertFalse(runtime.alive)
        runtime.broad=true
        activity.onRequestPermissionsResult(71,arrayOf("android.permission.ACCESS_LOCAL_NETWORK"),intArrayOf(android.content.pm.PackageManager.PERMISSION_GRANTED))
        assertNull(shadowOf(activity).nextStartedActivity);assertFalse(runtime.alive)
        assertEquals(SetupStage.WIRELESS_DEBUGGING_OFF,SetupFlow.stage(session.facts))
        val root=activity.findViewById<ViewGroup>(android.R.id.content)
        fun all(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{all(v.getChildAt(it))}else emptyList())
        all(root).filterIsInstance<Button>().single().performClick()
        assertNotNull(shadowOf(activity).nextStartedActivity);assertTrue(runtime.alive)
        runtime.wireless=true;runtime.pairEndpoint=LocalAdbDiscovery.Endpoint("own",37000);session.refresh()
        assertEquals(app.bluedotoff.core.SetupStage.PAIRING_NOTIFICATION_READY,app.bluedotoff.core.SetupFlow.stage(session.facts))
        assertEquals(0,runtime.managementCalls)
    }
    private val context get()=RuntimeEnvironment.getApplication()
    private lateinit var runtime:FakeSetupRuntime
    private lateinit var session:SetupSession
    private lateinit var queue:SetupQueue
    private var controller:org.robolectric.android.controller.ActivityController<LocalAdbSetupActivity>?=null
    @Before fun create(){ScopePreferences(context).select(app.bluedotoff.core.ApplicationScope.GROUPS);context.getSharedPreferences("ui-state",0).edit().putBoolean("welcomed",true).commit();runtime=FakeSetupRuntime();queue=SetupQueue();session=SetupSession(context,runtime,queue);SetupSession::class.java.getDeclaredField("active").apply{isAccessible=true}.set(null,session)}
    @After fun destroy(){controller?.pause()?.stop()?.destroy();session.close();shadowOf(Looper.getMainLooper()).idle()}
    private fun show(name:String):List<View>{
        controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java).setup().visible()
        if(!runtime.managementChoiceResolved&&runtime.paired){queue.next();shadowOf(Looper.getMainLooper()).idle()}
        val activity=controller!!.get();val root=activity.findViewById<ViewGroup>(android.R.id.content)
        val width=context.resources.displayMetrics.widthPixels;val height=context.resources.displayMetrics.heightPixels
        root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));root.layout(0,0,width,height)
        val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);val canvas=Canvas(bitmap);canvas.drawColor(android.graphics.Color.WHITE);root.draw(canvas)
        val folder=File(System.getProperty("screenshotDir"),"phase76").apply{mkdirs()}
        File(folder,name+".png").outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()
        fun all(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{all(v.getChildAt(it))}else emptyList())
        return all(root)
    }
    @Test fun shizukuLinkAtWelcomeCanBeCancelledWithoutChangingAnything(){
        val prefs=context.getSharedPreferences("ui-state",0)
        prefs.edit().remove("welcomed").commit()
        BackgroundWatch.set(context,false)
        shadowOf(context.packageManager).installPackage(android.content.pm.PackageInfo().apply{
            packageName=ShizukuStart.PACKAGE
            applicationInfo=android.content.pm.ApplicationInfo().apply{packageName=ShizukuStart.PACKAGE}
        })
        runtime.shizukuOffer=true
        val intent=android.content.Intent(context,LocalAdbSetupActivity::class.java).putExtra("introMethod","shizuku")
        compose.mainClock.autoAdvance=false
        controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,intent).setup().visible()
        shadowOf(Looper.getMainLooper()).idle();compose.mainClock.advanceTimeBy(150)
        compose.onNodeWithText("Shizuku로 연결할까요?").assertExists()
        compose.onNodeWithText("Shizuku로 연결 (5초)").assertIsNotEnabled()
        compose.onNodeWithText("취소").performClick()
        assertFalse(BackgroundWatch.enabled(context));assertFalse(runtime.shizuku)
        compose.waitForIdle()
        assertTrue(controller!!.get().isFinishing)
        assertFalse(prefs.getBoolean("welcomed",false))
    }
    @Test fun firstPcStartCanProceedOnlyAfterAcceptingTheNotice(){
        val prefs=context.getSharedPreferences("ui-state",0)
        prefs.edit().remove("welcomed").commit()
        BackgroundWatch.set(context,false)
        runtime.wifiConnected=false;runtime.wireless=false
        val intent=android.content.Intent(context,LocalAdbSetupActivity::class.java).putExtra("introMethod","pc")
        compose.mainClock.autoAdvance=false
        controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,intent).setup().visible()
        shadowOf(Looper.getMainLooper()).idle();compose.mainClock.advanceTimeBy(150)
        assertFalse(prefs.getBoolean("welcomed",false));assertFalse(session.facts.pcStart)
        compose.mainClock.advanceTimeBy(5100)
        compose.onNodeWithText("PC로 시작").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(prefs.getBoolean("welcomed",false));assertTrue(BackgroundWatch.enabled(context))
        assertTrue(session.facts.pcStart)
    }
    @Test fun pcLinkAtWelcomeRequiresConsentBeforeChangingAnything(){
        val prefs=context.getSharedPreferences("ui-state",0)
        prefs.edit().remove("welcomed").commit()
        BackgroundWatch.set(context,false)
        val intent=android.content.Intent(context,LocalAdbSetupActivity::class.java).putExtra("introMethod","pc")
        compose.mainClock.autoAdvance=false
        controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,intent).setup().visible()
        shadowOf(Looper.getMainLooper()).idle();compose.mainClock.advanceTimeBy(150)
        compose.onNodeWithText("Wi-Fi 없이 PC로 시작할까요?").assertExists()
        compose.onNodeWithText("PC로 시작 (5초)").assertIsNotEnabled()
        assertFalse(BackgroundWatch.enabled(context));assertFalse(session.facts.pcStart)
        compose.onNodeWithText("취소").performClick()
        assertFalse(BackgroundWatch.enabled(context));assertFalse(session.facts.pcStart)
        compose.waitForIdle()
        assertTrue(controller!!.get().isFinishing)
        assertFalse(prefs.getBoolean("welcomed",false))
    }
    @Test fun developerOffHasOneActionAndBuildNumberGuide(){runtime.developer=false;val views=show("01-developer-off");assertEquals(listOf("휴대전화 정보 열기"),views.filterIsInstance<Button>().map{it.text.toString()});assertTrue(views.filterIsInstance<TextView>().any{it.text.contains("7번")});assertTrue(views.filterIsInstance<EditText>().isEmpty());assertEquals(0,controller!!.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)}
    /** Owner 2026-10-22: the step 3 button also leaves what to tap at the top of the screen; it is gone on return. */
    @Test fun developerStepLeavesANotificationUntilTheUserReturns(){
        runtime.developer=false;val views=show("01-developer-off")
        val nm=shadowOf(context.getSystemService(android.app.NotificationManager::class.java))
        views.filterIsInstance<Button>().single().performClick()
        val n=checkNotNull(nm.getNotification(PairingNotifications.HINT_ID))
        assertTrue(n.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains("빌드번호"))
        controller!!.pause().resume()
        assertNull(nm.getNotification(PairingNotifications.HINT_ID))
    }
    @Test fun recommendedChoiceIsExplicitAndHasVisibleSkipBeforeHome(){
        runtime.managementChoiceResolved=false;runtime.paired=true;runtime.connectEndpoint=LocalAdbDiscovery.Endpoint("saved",42000)
        val views=show("13-recommended-management")
        // Step 9 offers both ways to stay connected, plus a visible skip.
        assertTrue("no option is drawn as the main button",views.filterIsInstance<Button>().isEmpty())
        val (one,two)=listOf("앱을 열 때만 관리","알아서 관리하기").map{card(views,it)}
        assertEquals(one.width,two.width);assertEquals(one.background.javaClass,two.background.javaClass)
        assertTrue("short Korean titles keep the debugging on the same line",listOf(one,two).all{((it as ViewGroup).getChildAt(0) as android.widget.LinearLayout).orientation==android.widget.LinearLayout.HORIZONTAL})
        assertEquals(one.width,card(views,"직접 관리하기").width)
        assertTrue(views.filterIsInstance<TextView>().any{it.text.contains("다른 PC의 디버깅 승인")})
        assertTrue(views.filterIsInstance<TextView>().any{it.text.contains("일부 은행·결제 앱이 안 열릴 수 있어요")})
        assertEquals(0,runtime.managementCalls);assertNull(shadowOf(controller!!.get()).nextStartedActivity)
    }
    /** 1.2.1: Wi-Fi stays the default; "Wi-Fi가 없나요?" explains in one notice that the PC way is the watch, the PC
     *  step shows the command, and going back to Wi-Fi turns off the watch that this choice turned on. */
    @Test fun noWifiOffersThePcAfterTheWatchNoticeAndCanGoBack(){
        android.provider.Settings.Global.putInt(context.contentResolver,android.provider.Settings.Global.ADB_ENABLED,1)
        BackgroundWatch.set(context,false);context.getSharedPreferences("ui-state",0).edit().remove("pcStartWatchOn").commit()
        runtime.wifiConnected=false;runtime.wireless=false
        val views=show("05b-no-wifi")
        val activity=controller!!.get()
        fun views()=descendants(activity.findViewById<ViewGroup>(android.R.id.content))
        assertEquals(SetupStage.WIFI_NOT_CONNECTED,SetupFlow.stage(session.facts))
        assertEquals("Wi-Fi stays the main button",listOf("Wi-Fi 열기"),views.filterIsInstance<Button>().map{it.text.toString()})
        compose.mainClock.autoAdvance=false
        views.filterIsInstance<TextView>().single{it.text=="Wi-Fi가 없나요? PC로 시작하기"}.performClick()
        shadowOf(Looper.getMainLooper()).idle();compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("Wi-Fi 없이 PC로 시작할까요?").assertExists()
        compose.onNodeWithText("일부 은행·결제 앱이 열리지 않을 수 있어요.").assertExists()
        compose.onNodeWithText("PC로 시작 (5초)").assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(5100)
        compose.onNodeWithText("PC로 시작").assertIsEnabled().performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(BackgroundWatch.enabled(context));assertTrue(runtime.pcStart)
        assertEquals(SetupStage.PC_START,SetupFlow.stage(session.facts))
        // Windows first; picking Mac swaps the steps and the command (owner 2026-10-21).
        assertTrue(views().filterIsInstance<TextView>().any{it.text.toString()==PcStart.WINDOWS})
        assertFalse(views().filterIsInstance<TextView>().any{it.text.toString()==PcStart.MAC})
        assertTrue(views().filterIsInstance<TextView>().any{it.text=="기기 연결   1 / 3   ›"})
        // Step 2 leads to USB debugging itself (owner 2026-10-21): a check while on, a link to the switch while off.
        assertTrue(views().filterIsInstance<TextView>().any{it.text=="✓ USB 디버깅이 켜졌어요"})
        android.provider.Settings.Global.putInt(context.contentResolver,android.provider.Settings.Global.ADB_ENABLED,0)
        shadowOf(Looper.getMainLooper()).idleFor(1,java.util.concurrent.TimeUnit.SECONDS)
        views().filterIsInstance<TextView>().single{it.text=="USB 디버깅 켜러 가기"}.performClick()
        assertEquals("enable_adb",shadowOf(activity).nextStartedActivity.getStringExtra(":settings:fragment_args_key"))
        android.provider.Settings.Global.putInt(context.contentResolver,android.provider.Settings.Global.ADB_ENABLED,1)
        shadowOf(Looper.getMainLooper()).idleFor(1,java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf("PC로 안내 보내기"),views().filterIsInstance<Button>().map{it.text.toString()})
        assertTrue(File(context.getExternalFilesDir(null),"start.sh").isFile)
        views().filterIsInstance<TextView>().single{it.text=="Mac"}.performClick()
        assertTrue(views().filterIsInstance<TextView>().any{it.text.toString()==PcStart.MAC})
        assertTrue(views().filterIsInstance<TextView>().any{it.text.toString().contains("Command+스페이스")})
        views().filterIsInstance<TextView>().single{it.text=="명령 복사"}.performClick()
        assertEquals(PcStart.MAC,context.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
        views().filterIsInstance<TextView>().single{it.text=="Wi-Fi로 연결할게요"}.performClick()
        assertFalse(runtime.pcStart);assertFalse(BackgroundWatch.enabled(context))
        assertEquals(SetupStage.WIFI_NOT_CONNECTED,SetupFlow.stage(session.facts))
        // Owner 2026-11-01: back on the PC step chosen here returns to the Wi-Fi step instead of leaving setup.
        views().filterIsInstance<TextView>().single{it.text=="Wi-Fi가 없나요? PC로 시작하기"}.performClick()
        shadowOf(Looper.getMainLooper()).idle();compose.mainClock.advanceTimeBy(5200)
        compose.onNodeWithText("PC로 시작").performClick();shadowOf(Looper.getMainLooper()).idle()
        assertEquals(SetupStage.PC_START,SetupFlow.stage(session.facts))
        activity.onBackPressedDispatcher.onBackPressed();shadowOf(Looper.getMainLooper()).idle()
        assertFalse(activity.isFinishing);assertFalse(runtime.pcStart);assertFalse(BackgroundWatch.enabled(context))
        assertEquals(SetupStage.WIFI_NOT_CONNECTED,SetupFlow.stage(session.facts))
    }
    /** 1.3.6 (issue #10): an installed Shizuku is offered after the developer step; the watch notice first, then Shizuku's
     *  own step (Shizuku off here: turn it on first, with an open button); the direct link goes back to the Wi-Fi steps. */
    @Test fun shizukuOfferLeadsToShizukusStepAndBack(){
        android.provider.Settings.Global.putInt(context.contentResolver,android.provider.Settings.Global.ADB_ENABLED,1)
        BackgroundWatch.set(context,false);context.getSharedPreferences("ui-state",0).edit().remove("pcStartWatchOn").commit()
        shadowOf(context.packageManager).installPackage(android.content.pm.PackageInfo().apply{packageName=ShizukuStart.PACKAGE;applicationInfo=android.content.pm.ApplicationInfo().apply{packageName=ShizukuStart.PACKAGE}})
        runtime.wifiConnected=false;runtime.wireless=false;runtime.shizukuOffer=true
        val views=show("05d-shizuku-offer")
        val activity=controller!!.get()
        fun views()=descendants(activity.findViewById<ViewGroup>(android.R.id.content))
        assertEquals(SetupStage.SHIZUKU_OFFER,SetupFlow.stage(session.facts))
        assertEquals(listOf("Shizuku로 연결"),views.filterIsInstance<Button>().map{it.text.toString()})
        compose.mainClock.autoAdvance=false
        views.filterIsInstance<Button>().single().performClick()
        shadowOf(Looper.getMainLooper()).idle();compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("Shizuku로 연결할까요?").assertExists()
        compose.onNodeWithText("Shizuku로 연결 (5초)").assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(5100)
        compose.onNodeWithText("Shizuku로 연결").assertIsEnabled().performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(BackgroundWatch.enabled(context));assertTrue(runtime.shizuku);assertTrue(runtime.pcStart)
        assertEquals(SetupStage.SHIZUKU_START,SetupFlow.stage(session.facts))
        assertTrue(views().filterIsInstance<TextView>().any{it.text=="기기 연결   1 / 3   ›"})
        assertTrue(views().filterIsInstance<TextView>().any{it.text.startsWith("Shizuku를 먼저 켜 주세요")})
        assertEquals(listOf("Shizuku 열기"),views().filterIsInstance<Button>().map{it.text.toString()})
        views().filterIsInstance<TextView>().single{it.text=="bluedotOFF로 직접 연결할게요"}.performClick()
        assertFalse(runtime.pcStart);assertFalse(runtime.shizuku);assertFalse(BackgroundWatch.enabled(context))
        assertEquals(SetupStage.WIFI_NOT_CONNECTED,SetupFlow.stage(session.facts))
    }
    /** A killed process restores the original launch Intent, not the locally changed one. */
    @Test fun backOnPcChosenHereSurvivesProcessStateRestoration(){
        android.provider.Settings.Global.putInt(context.contentResolver,android.provider.Settings.Global.ADB_ENABLED,1)
        BackgroundWatch.set(context,false)
        runtime.wifiConnected=false;runtime.wireless=false
        show("05e-pc-before-process-death")
        val first=controller!!.get()
        val launch=android.content.Intent(first.intent)
        descendants(first.findViewById<ViewGroup>(android.R.id.content)).filterIsInstance<TextView>().single{it.text=="Wi-Fi가 없나요? PC로 시작하기"}.performClick()
        shadowOf(Looper.getMainLooper()).idle();compose.mainClock.advanceTimeBy(5200)
        compose.onNodeWithText("PC로 시작").performClick();shadowOf(Looper.getMainLooper()).idle()
        assertEquals(SetupStage.PC_START,SetupFlow.stage(session.facts))
        val saved=android.os.Bundle()
        controller!!.pause().saveInstanceState(saved).stop().destroy()
        controller=Robolectric.buildActivity(LocalAdbSetupActivity::class.java,launch).create(saved).start().resume()
        shadowOf(Looper.getMainLooper()).idle()
        val restored=controller!!.get()
        restored.onBackPressedDispatcher.onBackPressed();shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Back must return to Wi-Fi after process restoration",restored.isFinishing)
        assertFalse(runtime.pcStart);assertFalse(BackgroundWatch.enabled(context))
        assertEquals(SetupStage.WIFI_NOT_CONNECTED,SetupFlow.stage(session.facts))
    }
    @Test fun existingPcCanExploreWirelessWithoutLosingTheWatch(){
        PcStart.choose(context,true)
        BackgroundWatch.set(context,true)
        context.getSharedPreferences("ui-state",0).edit().putBoolean("pcStartWatchOn",true).commit()
        runtime.wifiConnected=false;runtime.wireless=false;runtime.pcStart=true;runtime.pcHelper=false
        val views=show("existing-pc")
        views.filterIsInstance<TextView>().single{it.text=="Wi-Fi로 연결할게요"}.performClick()
        val a=controller!!.get()
        assertTrue(shadowOf(a).nextStartedActivity.getBooleanExtra(LocalAdbSetupActivity.WIRELESS_SETUP,false))
        assertTrue(a.isFinishing)
        assertTrue(PcStart.chosen(context)&&BackgroundWatch.enabled(context)&&runtime.pcStart)
    }
    @Test fun backAfterExplicitWatchEnableKeepsExistingPcAndWatch(){
        PcStart.choose(context,true)
        BackgroundWatch.set(context,false)
        runtime.wifiConnected=false;runtime.wireless=false;runtime.pcStart=true;runtime.pcHelper=false
        val views=show("existing-pc-off")
        views.filterIsInstance<TextView>().single{it.text=="백그라운드 감시 켜기"}.performClick()
        controller!!.get().onBackPressedDispatcher.onBackPressed()
        assertTrue(PcStart.chosen(context)&&BackgroundWatch.enabled(context)&&runtime.pcStart)
    }
    /** A PC start chosen before (e.g. after a restart): back leaves setup and keeps the PC way. */
    @Test fun backOnAnEarlierPcStartLeavesSetup(){
        android.provider.Settings.Global.putInt(context.contentResolver,android.provider.Settings.Global.ADB_ENABLED,1)
        BackgroundWatch.set(context,true)
        runtime.wifiConnected=false;runtime.wireless=false;runtime.pcStart=true;runtime.pcHelper=false
        show("05d-pc-again")
        val activity=controller!!.get()
        assertEquals(SetupStage.PC_START,SetupFlow.stage(session.facts))
        activity.onBackPressedDispatcher.onBackPressed();shadowOf(Looper.getMainLooper()).idle()
        assertTrue(activity.isFinishing);assertTrue(runtime.pcStart)
    }
    /** Codex U2: finishing setup from the PC leaves Home a note that the cable may go and USB debugging stays on. */
    @Test fun pcStartFinishLeavesTheCableNoteForHome(){
        android.provider.Settings.Global.putInt(context.contentResolver,android.provider.Settings.Global.ADB_ENABLED,1)
        val ui=context.getSharedPreferences("ui-state",0);ui.edit().remove("setupNotice").commit()
        runtime.wifiConnected=false;runtime.wireless=false;runtime.pcStart=true;runtime.pcHelper=true
        show("05c-pc-finish");queue.next();shadowOf(Looper.getMainLooper()).idle()
        assertEquals(SetupStage.READY,SetupFlow.stage(session.facts))
        assertEquals(PcStart.DONE,ui.getString("setupNotice",null))
    }
    /** USB debugging already on: confirming the 5-second risk dialog must continue by itself (no Settings visit
     *  re-renders the screen). Previously the pending choice was not part of the render key and setup stalled. */
    @Test fun usbChoiceWithUsbAlreadyOnContinuesAfterConfirm(){
        android.provider.Settings.Global.putInt(context.contentResolver,android.provider.Settings.Global.ADB_ENABLED,1)
        runtime.managementChoiceResolved=false;runtime.paired=true;runtime.connectEndpoint=LocalAdbDiscovery.Endpoint("saved",42000)
        val views=show("13b-usb-choice-usb-on")
        compose.mainClock.autoAdvance=false
        card(views,"알아서 관리하기").performClick()
        shadowOf(Looper.getMainLooper()).idle();compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("켜기 (5초)").assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(5100)
        compose.onNodeWithText("켜기").assertIsEnabled().performClick()
        shadowOf(Looper.getMainLooper()).idle()
        // The notice queues the request. Only a successful completion enables watch.
        assertFalse(BackgroundWatch.enabled(context));assertFalse(queue.tasks.isEmpty())
        queue.next();shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1,runtime.managementCalls)
        assertTrue(BackgroundWatch.enabled(context))
        // USB was already on, so Developer options is not opened.
        assertNull(shadowOf(controller!!.get()).nextStartedActivity?.takeIf{it.action==android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS})
    }
    /** USB debugging off: the choice opens Developer options; turning USB debugging on there and coming back finishes it. */
    @Test fun usbChoiceFinishesAfterTurningUsbOnInDeveloperOptions(){
        android.provider.Settings.Global.putInt(context.contentResolver,android.provider.Settings.Global.ADB_ENABLED,0)
        runtime.managementChoiceResolved=false;runtime.paired=true;runtime.connectEndpoint=LocalAdbDiscovery.Endpoint("saved",42000)
        val views=show("13c-usb-choice-usb-off")
        compose.mainClock.autoAdvance=false
        card(views,"알아서 관리하기").performClick()
        shadowOf(Looper.getMainLooper()).idle();compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("켜기 (5초)").assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(5100)
        compose.onNodeWithText("켜기").assertIsEnabled().performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(BackgroundWatch.enabled(context));assertEquals(0,runtime.managementCalls)
        // The user turns USB debugging on in Developer options and returns.
        android.provider.Settings.Global.putInt(context.contentResolver,android.provider.Settings.Global.ADB_ENABLED,1)
        // Setup re-checks the connection after a visit to Settings, then shows step 9 again and finishes the choice.
        controller!!.pause().resume();shadowOf(Looper.getMainLooper()).idle()
        repeat(10){if(queue.tasks.isNotEmpty()){queue.next();shadowOf(Looper.getMainLooper()).idle()}}
        assertTrue(BackgroundWatch.enabled(context));assertEquals(1,runtime.managementCalls)
    }
    @Test @Config(qualifiers="en-rUS-w412dp-h915dp-xxhdpi",fontScale=1.5f) fun englishRecommendationFitsScrollableSharedLayout(){
        runtime.managementChoiceResolved=false;runtime.paired=true;runtime.connectEndpoint=LocalAdbDiscovery.Endpoint("saved",42000)
        val views=show("14-recommended-management-en-large")
        assertTrue(views.filterIsInstance<TextView>().any{it.text=="How should we manage the dot?"})
        assertTrue(views.filterIsInstance<TextView>().any{it.text=="Manage manually"})
        assertTrue(views.filterIsInstance<Button>().isEmpty())
        // Long titles at a large font: the debugging moves under the title instead of squeezing it.
        listOf("Only when you open the app","Automatic background watch").forEach{assertEquals(android.widget.LinearLayout.VERTICAL,((card(views,it) as ViewGroup).getChildAt(0) as android.widget.LinearLayout).orientation)}
    }
    @Test @Config(qualifiers="en-rUS-w412dp-h915dp-xxhdpi") fun englishStepNineAtNormalFont(){
        runtime.managementChoiceResolved=false;runtime.paired=true;runtime.connectEndpoint=LocalAdbDiscovery.Endpoint("saved",42000)
        val views=show("14b-recommended-management-en")
        listOf("Only when you open the app","Automatic background watch").forEach{card(views,it)}
    }
    @Test fun greyedOutWirelessSwitchLeadsToAutoBlockerGuide(){
        runtime.paired=true;runtime.wireless=false;val views=show("09-wireless-off-auto-blocker-hint")
        val hint=views.filterIsInstance<android.widget.TextView>().single{it.text.toString().startsWith("무선 디버깅 버튼이 회색으로 잠겨 있나요?")}
        hint.performClick();shadowOf(Looper.getMainLooper()).idle()
        compose.onNodeWithText("보안 설정 열기").assertIsEnabled();compose.onNodeWithText("닫기").assertIsEnabled()
    }
    @Test fun pairedWirelessOffDoesNotShowAnyCodeFields(){runtime.paired=true;runtime.wireless=false;val views=show("02-paired-wireless-off");assertEquals(listOf("무선 디버깅 열기"),views.filterIsInstance<Button>().map{it.text.toString()});assertTrue(views.filterIsInstance<EditText>().isEmpty())}
    @Test fun advertisementReadyKeepsSettingsNotificationAsPrimaryAction(){runtime.pairEndpoint=LocalAdbDiscovery.Endpoint("own",37000);val views=show("03-code-notification-ready");assertTrue(views.filterIsInstance<Button>().isEmpty());assertTrue(views.filterIsInstance<EditText>().isEmpty());assertTrue(views.filterIsInstance<TextView>().any{it.text.contains("코드 입력")})}
    @Test fun deniedNotificationUsesInAppInputWithoutShowingPortWhenResolved(){runtime.notifications=false;context.getSharedPreferences("local-adb",0).edit().putBoolean("notificationAsked",true).commit();runtime.pairEndpoint=LocalAdbDiscovery.Endpoint("own",37000);val views=show("04-notification-denied");assertEquals(listOf("이 코드로 연결"),views.filterIsInstance<Button>().map{it.text.toString()});val input=views.filterIsInstance<EditText>().single();assertEquals("6자리 페어링 코드",input.hint);assertFalse(input.isSaveEnabled);assertEquals(0,controller!!.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)}
    @Test fun firstNotificationExplanationPrecedesSettings(){runtime.notifications=false;val views=show("05-notification-first");assertEquals(listOf("알림 허용"),views.filterIsInstance<Button>().map{it.text.toString()});assertTrue(views.filterIsInstance<TextView>().any{it.text=="알림 없이 계속"})}
    @Test fun welcomeKeepsStartActionAndSharedHeader(){
        context.getSharedPreferences("ui-state",0).edit().putBoolean("welcomed",false).commit()
        val views=show("06-setup-welcome")
        assertTrue(views.filterIsInstance<TextView>().any{it.text=="bluedotOFF"})
        assertEquals(listOf("시작하기"),views.filterIsInstance<Button>().map{it.text.toString()})
        assertEquals(1,views.filterIsInstance<ProgressBar>().single().progress)
        views.filterIsInstance<Button>().single().performClick()
        assertTrue(session.facts.welcomed)
        assertEquals(0,runtime.pairCalls)
        assertEquals(0,runtime.connectCalls)
    }
    @Test fun wifiStepAndSkipActionKeepTheirOriginalBehavior(){
        runtime.wifiConnected=false;val views=show("07-wifi-off")
        assertEquals(listOf("Wi-Fi 열기"),views.filterIsInstance<Button>().map{it.text.toString()})
        assertEquals(1,views.filterIsInstance<ProgressBar>().single().progress)
        assertTrue(views.filterIsInstance<EditText>().isEmpty())
    }
    @Test @Config(qualifiers="en-rUS-w412dp-h915dp-xxhdpi") fun englishSetupUsesSameProgressAndAction(){
        runtime.wireless=false;val views=show("08-setup-english")
        assertTrue(views.filterIsInstance<TextView>().any{it.text=="Connection   1 / 3   ›"})
        assertEquals(listOf(UiText.text(context,"무선 디버깅 열기")),views.filterIsInstance<Button>().map{it.text.toString()})
    }
    @Test @Config(qualifiers="ko-rKR-w412dp-h915dp-night-xxhdpi") fun darkSetupUsesSameMainPalette(){
        runtime.developer=false;val views=show("09-setup-dark")
        val button=views.filterIsInstance<Button>().single()
        assertEquals(BlueDotAppearance.scheme(context).onPrimary.toArgb(),button.currentTextColor)
        assertTrue(BlueDotAppearance.dark(context))
    }
    @Test @Config(fontScale=1.5f) fun largeTextRetainsScrollableGuideAndSingleAction(){
        runtime.developer=false;val views=show("10-setup-large-text")
        assertEquals(1,views.filterIsInstance<Button>().size)
        assertEquals(1,views.filterIsInstance<ScrollView>().size)
        assertTrue(views.filterIsInstance<ScrollView>().single().getChildAt(0).height>0)
    }
    @Test @Config(qualifiers="ko-rKR-w960dp-h750dp-xhdpi") fun wideSetupCapsBodyWidthAndKeepsAction(){
        runtime.developer=false;val views=show("11-setup-wide")
        val button=views.filterIsInstance<Button>().single()
        assertTrue(button.width<=BlueDotAppearance.SETUP_WIDTH*context.resources.displayMetrics.density)
        assertEquals("휴대전화 정보 열기",button.text.toString())
    }
    @Test fun manualInputSurvivesAnUnchangedSessionRefresh(){
        runtime.notifications=false;context.getSharedPreferences("local-adb",0).edit().putBoolean("notificationAsked",true).commit()
        runtime.pairEndpoint=LocalAdbDiscovery.Endpoint("own",37000)
        val views=show("12-manual-input-empty");val input=views.filterIsInstance<EditText>().single()
        input.setText("123456");session.refresh();shadowOf(Looper.getMainLooper()).idle()
        assertEquals("123456",input.text.toString())
        assertFalse(input.isSaveEnabled)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS,input.importantForAutofill)
        input.text.clear()
    }
}
