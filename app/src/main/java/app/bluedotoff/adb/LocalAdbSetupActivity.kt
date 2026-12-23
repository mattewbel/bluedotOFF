package app.bluedotoff.adb

import androidx.core.content.edit
import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.compose.ui.graphics.toArgb
import app.bluedotoff.BlueDotAppearance
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.*
import app.bluedotoff.core.*

/** One actual step and one primary action; technical diagnostics are kept in advanced options. */
class LocalAdbSetupActivity:androidx.activity.ComponentActivity() {
    companion object { const val WIRELESS_SETUP="app.bluedotoff.WIRELESS_SETUP"; private const val PC_CHOSEN_HERE="app.bluedotoff.PC_CHOSEN_HERE"
        /** Opened from Settings → 연결 방식: Back on the Shizuku step returns to the previous mode and to Settings. */
        const val SHIZUKU_SWITCH="app.bluedotoff.SHIZUKU_SWITCH"
        /** Settings' switch to Shizuku, before this screen opens: notes what Back on the Shizuku step has to put back (the
         *  mode, PC start included (Gemini review), and the watch state with PC start's note (1.3.7 review)). */
        fun beginShizukuSwitch(c:android.content.Context){
            val ui=c.getSharedPreferences("ui-state",0)
            ui.edit().putBoolean("shizukuFromPc",PcStart.chosen(c)).remove("shizukuWatchWasOff").remove("shizukuNoteWas").apply()
            ShizukuStart.choose(c,true)
            if(!app.bluedotoff.BackgroundWatch.enabled(c)){
                app.bluedotoff.BackgroundWatch.set(c,true)
                ui.edit().putBoolean("shizukuWatchWasOff",true).putBoolean("shizukuNoteWas",ui.getBoolean("pcStartWatchOn",false)).putBoolean("pcStartWatchOn",true).apply()
            }
        }
        const val SHIZUKU_INTRO="Shizuku로 연결하면 백그라운드 감시 방법으로만 동작해요. bluedotOFF를 업데이트해도 Shizuku가 켜져 있으면 감시를 다시 시작하고, 휴대폰을 다시 시작하면 Shizuku가 다시 켜진 뒤에 시작해요." }
    private lateinit var session:SetupSession
    // Scoped to the PC choice on this screen. Do not use a watch marker from an earlier visit to undo it.
    private var beforePc:Bundle?=null
    private lateinit var box:LinearLayout
    private val colors by lazy { BlueDotAppearance.scheme(this) }
    private var lastKey=""
    private var advanced=false
    private var foreground=false
    private var navigating=false
    private var permissionDialog=false
    private var notificationSettingsOpened=false
    private var batterySettingsOpened=false
    private var securitySettingsOpened=false
    private var notificationReminder:AutoCloseable?=null
    private var code:EditText?=null
    private val changed:()->Unit={runOnUiThread{render()}}
    private fun dp(value:Int)=(value*resources.displayMetrics.density).toInt()
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        permissionDialog=state?.getBoolean("permissionDialog")?:false
        usbChoicePending=state?.getBoolean("usbChoicePending")?:false
        notificationSettingsOpened=state?.getBoolean("notificationSettingsOpened")?:false
        batterySettingsOpened=state?.getBoolean("batterySettingsOpened")?:false
        securitySettingsOpened=state?.getBoolean(AutoBlocker.SETUP_VISIT)?:false
        advanced=app.bluedotoff.BuildConfig.DEBUG&&intent.getBooleanExtra("diagnostics",false)
        val wirelessSetup=state?.getBoolean(WIRELESS_SETUP,intent.getBooleanExtra(WIRELESS_SETUP,false))?:intent.getBooleanExtra(WIRELESS_SETUP,false)
        intent.putExtra(WIRELESS_SETUP,wirelessSetup)
        // Local Intent changes are lost when Android restores the task in a new process.
        state?.let{intent.putExtra(PC_CHOSEN_HERE,it.getBoolean(PC_CHOSEN_HERE,intent.getBooleanExtra(PC_CHOSEN_HERE,false)))}
        beforePc=state?.getBundle("beforePc")
        session=SetupSession.acquire(this,wirelessSetup)
        val gutter=dp(if(resources.configuration.screenWidthDp>=760)BlueDotAppearance.WIDE_GUTTER else BlueDotAppearance.PAGE_GUTTER)
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(colors.surface.toArgb())}
        root.addView(LinearLayout(this).apply {
            orientation=LinearLayout.HORIZONTAL
            setPadding(gutter,0,gutter,0);minimumHeight=dp(BlueDotAppearance.HEADER_HEIGHT)
            addView(TextView(this@LocalAdbSetupActivity).apply {
                setText(app.bluedotoff.R.string.brand_name);textSize=24f;letterSpacing=-0.033f;includeFontPadding=false;setTextColor(colors.onSurface.toArgb())
            },LinearLayout.LayoutParams(0,-2,1f))
            addView(View(this@LocalAdbSetupActivity).apply {
                background=GradientDrawable().apply{shape=GradientDrawable.OVAL;setColor(BlueDotAppearance.dotBlue.toArgb())}
                contentDescription=app.bluedotoff.UiText.text(this@LocalAdbSetupActivity,"bluedotOFF 아이콘")
            },LinearLayout.LayoutParams(dp(18),dp(18)))
        },LinearLayout.LayoutParams(-1,-2))
        box=object:LinearLayout(this){
            override fun onMeasure(widthSpec:Int,heightSpec:Int){
                val width=View.MeasureSpec.getSize(widthSpec).coerceAtMost(dp(BlueDotAppearance.SETUP_WIDTH))
                super.onMeasure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),heightSpec)
            }
        }.apply{orientation=LinearLayout.VERTICAL;setPadding(0,dp(24),0,dp(48))}
        val frame=FrameLayout(this).apply {
            setPadding(gutter,0,gutter,0)
            addView(box,FrameLayout.LayoutParams(-1,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }
        root.addView(ScrollView(this).apply{isFillViewport=true;addView(frame)},LinearLayout.LayoutParams(-1,0,1f))
        root.setOnApplyWindowInsetsListener { view,insets ->
            val bars=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val keyboard=insets.getInsets(WindowInsets.Type.ime())
            view.setPadding(bars.left,bars.top,bars.right,maxOf(bars.bottom,keyboard.bottom))
            insets
        }
        setContentView(root)
        window.insetsController?.setSystemBarsAppearance(
            if(BlueDotAppearance.dark(this))0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        root.requestApplyInsets()
        onBackPressedDispatcher.addCallback(this,object:androidx.activity.OnBackPressedCallback(true){
            override fun handleOnBackPressed(){backFromSetup()}
        })
        session.attach(changed)
        // Consent is still pending on rotation. Closing this screen must not complete Welcome.
        introPending=if(state==null)intent.getStringExtra("introMethod") in listOf("pc","shizuku")
            else state.getBoolean("introPending")
        if(introPending)when(intent.getStringExtra("introMethod")){
            "pc"->noWifi()
            "shizuku"->if(ShizukuStart.installed(this))offerShizuku() else finish()
        }
    }
    override fun onStart(){super.onStart();app.bluedotoff.ForegroundState.started()}
    override fun onStop(){
        app.bluedotoff.ForegroundState.stopped()
        val app=applicationContext
        if(!isChangingConfigurations && WirelessWork.setupOwned(app)){
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if(WirelessWork.setupOwned(app))WirelessWork.release(app)
            },2000L)
        }
        super.onStop()
    }
    override fun onResume(){super.onResume();foreground=true;PairingNotifications.cancelHint(this);if(notificationSettingsOpened){notificationSettingsOpened=false;session.notificationsResult()};if(!permissionDialog){if(batterySettingsOpened){batterySettingsOpened=false;session.batterySettingsReturned()}else session.resume()};render()}
    override fun onPause(){foreground=false;session.paused();super.onPause()}
    private var introPending=false
    private fun cancelIntro(){if(introPending)finish()}
    private fun acceptIntro(){
        if(!introPending)return
        introPending=false
        getSharedPreferences("ui-state",0).edit{putBoolean("welcomed",true)}
    }
    override fun onSaveInstanceState(state:Bundle){state.putBundle("beforePc",beforePc);state.putBoolean("introPending",introPending);state.putBoolean("permissionDialog",permissionDialog);state.putBoolean("usbChoicePending",usbChoicePending);state.putBoolean("notificationSettingsOpened",notificationSettingsOpened);state.putBoolean("batterySettingsOpened",batterySettingsOpened);state.putBoolean(AutoBlocker.SETUP_VISIT,securitySettingsOpened);state.putBoolean(WIRELESS_SETUP,intent.getBooleanExtra(WIRELESS_SETUP,false));state.putBoolean(PC_CHOSEN_HERE,intent.getBooleanExtra(PC_CHOSEN_HERE,false));super.onSaveInstanceState(state)}
    override fun onDestroy(){notificationReminder?.close();code?.text?.clear();session.detach(changed);if(isFinishing&&!isChangingConfigurations)session.close();super.onDestroy()}
    private fun add(view:View){
        box.addView(view,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(BlueDotAppearance.SECTION_GAP)})
    }
    private fun rounded(color:Int)=GradientDrawable().apply{setColor(color);cornerRadius=dp(BlueDotAppearance.BUTTON_RADIUS).toFloat()}
    private fun text(value:String,size:Float=16f){add(TextView(this).apply{
        text=app.bluedotoff.UiText.text(this@LocalAdbSetupActivity,value);textSize=size;includeFontPadding=false
        setTextColor(if(size>=28f)colors.onSurface.toArgb() else colors.onSurfaceVariant.toArgb())
        setLineHeight(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,if(size>=28f)36f else if(size==14f)20f else 24f,resources.displayMetrics).toInt())
    })}
    private fun button(label:String,action:()->Unit){add(primaryButton(label,action))}
    private fun primaryButton(label:String,action:()->Unit)=Button(this).apply{
        text=app.bluedotoff.UiText.text(this@LocalAdbSetupActivity,label);isAllCaps=false;textSize=14f
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL);includeFontPadding=false
        minHeight=dp(BlueDotAppearance.BUTTON_HEIGHT);minimumHeight=minHeight
        setPadding(dp(24),dp(16),dp(24),dp(16));setTextColor(colors.onPrimary.toArgb());backgroundTintList=null
        background=RippleDrawable(ColorStateList.valueOf(colors.onPrimary.copy(alpha=0.16f).toArgb()),rounded(colors.primary.toArgb()),null)
        setOnClickListener{action()}
    }
    /** Identical choice surfaces keep manual management as easy to find as either automatic mode. */
    private fun choice(title:String,way:String,body:String,action:()->Unit){add(object:LinearLayout(this){
        override fun getAccessibilityClassName():CharSequence=Button::class.java.name
    }.apply{
        orientation=LinearLayout.VERTICAL;setPadding(dp(20),dp(16),dp(20),dp(16));isClickable=true;isFocusable=true
        background=RippleDrawable(ColorStateList.valueOf(colors.primary.copy(alpha=0.12f).toArgb()),GradientDrawable().apply{setColor(this@LocalAdbSetupActivity.colors.surfaceContainerLow.toArgb());setStroke(dp(1),this@LocalAdbSetupActivity.colors.outlineVariant.toArgb());cornerRadius=dp(16).toFloat()},null)
        fun label(value:String,size:Float,color:androidx.compose.ui.graphics.Color,medium:Boolean)=TextView(this@LocalAdbSetupActivity).apply{
            text=app.bluedotoff.UiText.text(this@LocalAdbSetupActivity,value);textSize=size;includeFontPadding=false;setTextColor(color.toArgb())
            if(medium)typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            setLineHeight(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,if(size>=16f)24f else 20f,resources.displayMetrics).toInt())
        }
        // Title and the debugging it uses share one line when both fit (baselines aligned); otherwise the debugging
        // goes under the title, so long titles (English, large fonts) are not squeezed into a narrow column.
        addView(object:LinearLayout(this@LocalAdbSetupActivity){
            override fun onMeasure(widthSpec:Int,heightSpec:Int){
                val free=View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED)
                val (name,kind)=getChildAt(0) to getChildAt(1);name.measure(free,free);kind.measure(free,free)
                val wanted=if(name.measuredWidth+dp(12)+kind.measuredWidth<=View.MeasureSpec.getSize(widthSpec))HORIZONTAL else VERTICAL
                if(orientation!=wanted){
                    orientation=wanted
                    name.layoutParams=LayoutParams(if(wanted==HORIZONTAL)0 else -1,-2,if(wanted==HORIZONTAL)1f else 0f)
                    kind.layoutParams=LayoutParams(-2,-2).apply{if(wanted==HORIZONTAL)marginStart=dp(12) else topMargin=dp(4)}
                }
                super.onMeasure(widthSpec,heightSpec)
            }
        }.apply{
            orientation=LinearLayout.HORIZONTAL
            addView(label(title,16f,this@LocalAdbSetupActivity.colors.onSurface,true),LinearLayout.LayoutParams(0,-2,1f))
            addView(label(way,14f,this@LocalAdbSetupActivity.colors.primary,true),LinearLayout.LayoutParams(-2,-2).apply{marginStart=dp(12)})
        },LinearLayout.LayoutParams(-1,-2))
        addView(label(body,14f,colors.onSurfaceVariant,false),LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
        setOnClickListener{action()}
    })}
    /** Step 9, USB option: the same risk notice as Settings (confirm unlocks after 5 seconds), then USB debugging, then the
     *  same permission as automatic management - it starts watching again after a restart or an update. */
    private var usbChoicePending=false
    private fun chooseUsbWatch(){
        app.bluedotoff.ScopeDialogs.watch(this){usbChoicePending=true;render()
            if(!app.bluedotoff.adb.WatchClient.usbEnabled(this))app.bluedotoff.SettingsEntrypoints.developerOptions(this)}
    }
    /** Runs once step 9 is showing again (setup re-checks the connection after a visit to Settings) and USB debugging is on. */
    private fun finishUsbChoice(){
        if(!usbChoicePending||!app.bluedotoff.adb.WatchClient.usbEnabled(this))return
        usbChoicePending=false
        session.enableManagement(requestWatch=true)
    }
    private fun link(label:String,action:()->Unit){add(TextView(this).apply{
        text=app.bluedotoff.UiText.text(this@LocalAdbSetupActivity,label);textSize=14f;includeFontPadding=false
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL);minHeight=dp(48);gravity=Gravity.CENTER_VERTICAL
        setPadding(dp(12),dp(12),dp(12),dp(12));setTextColor(colors.primary.toArgb())
        background=RippleDrawable(ColorStateList.valueOf(colors.primary.copy(alpha=0.12f).toArgb()),null,rounded(android.graphics.Color.WHITE))
        isClickable=true;setOnClickListener{action()}
    })}
    /** PC start: Windows or Mac, side by side; the picked one is filled. */
    private fun pcChoice(mac:Boolean){add(LinearLayout(this).apply{
        orientation=LinearLayout.HORIZONTAL
        for((label,isMac) in listOf("Windows" to false,"Mac" to true))addView(TextView(this@LocalAdbSetupActivity).apply{
            val on=isMac==mac
            text=label;textSize=14f;gravity=Gravity.CENTER;minHeight=dp(48);isSelected=on;isClickable=true;isFocusable=true
            typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
            setTextColor(if(on)colors.onPrimary.toArgb() else colors.onSurface.toArgb())
            background=rounded(if(on)colors.primary.toArgb() else colors.surfaceContainerHigh.toArgb())
            setOnClickListener{PcStart.setMac(this@LocalAdbSetupActivity,isMac);render()}
        },LinearLayout.LayoutParams(0,-2,1f).apply{if(isMac)marginStart=dp(8)})
    })}
    private fun progress(stage:SetupStage){
        // The detailed checklist still tracks every OS prompt separately.
        val step=setupGroup(stage)
        val total=3
        val group=when(step){1->"기기 연결";2->"관리 방법";else->"앱 선택"}
        add(LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            minimumHeight=dp(48)
            val label=app.bluedotoff.UiText.text(this@LocalAdbSetupActivity,group)
            val progressText=getString(app.bluedotoff.R.string.setup_progress,label,step,total)
            contentDescription=app.bluedotoff.UiText.text(this@LocalAdbSetupActivity,"연결 준비 단계 보기")
            stateDescription=progressText.substringBefore("›").trimEnd()
            isClickable=true;isFocusable=true
            background=RippleDrawable(ColorStateList.valueOf(colors.primary.copy(alpha=0.12f).toArgb()),null,rounded(android.graphics.Color.WHITE))
            setOnClickListener{app.bluedotoff.ScopeDialogs.steps(this@LocalAdbSetupActivity,SetupProgress.steps(session.facts))}
            addView(TextView(this@LocalAdbSetupActivity).apply{
                text=progressText
                textSize=14f;includeFontPadding=false
                typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL);setTextColor(colors.primary.toArgb())
            })
            addView(object:ProgressBar(this@LocalAdbSetupActivity,null,android.R.attr.progressBarStyleHorizontal){
                private val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(canvas:android.graphics.Canvas){
                    val gap=dp(3).toFloat();val segment=(width-gap*(total-1))/total.toFloat()
                    repeat(total){i->
                        paint.color=when{ i+1==step->BlueDotAppearance.dotBlue.toArgb();i+1<step->colors.primary.toArgb();else->colors.outlineVariant.toArgb()}
                        val left=i*(segment+gap);canvas.drawRoundRect(left,0f,left+segment,height.toFloat(),dp(2).toFloat(),dp(2).toFloat(),paint)
                    }
                }
            }.apply{max=total;progress=step;isIndeterminate=false;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LinearLayout.LayoutParams(-1,dp(6)).apply{topMargin=dp(12)})
        })
    }
    private fun input(view:EditText){
        view.textSize=16f;view.setTextColor(colors.onSurface.toArgb());view.setHintTextColor(colors.onSurfaceVariant.toArgb())
        view.backgroundTintList=ColorStateList.valueOf(colors.primary.toArgb());view.minHeight=dp(56)
        view.setPadding(dp(12),dp(12),dp(12),dp(12));add(view)
    }
    private fun render(){
        if(isDestroyed||!::box.isInitialized||permissionDialog)return
        val f=session.facts;val p=SetupFlow.presentation(f)
        if(p.stage==SetupStage.READY&&foreground&&!navigating&&!advanced){navigating=true;getSharedPreferences("ui-state",0).let{if(f.pcStart&&!f.shizuku&&!it.contains("setupNotice"))it.edit().putString("setupNotice",PcStart.DONE).apply()};returnHome();return}
        // The pending USB choice must re-render: with USB debugging already on, that render is where step 9 finishes.
        val key="${p.stage}|${p.total}|${f.autoBlocked}|${session.notifications}|${session.manualInput}|${session.needsPort}|${session.inputError}|$advanced|${session.diagnosticResult}|${session.managementError}|${session.scanProgress}|$usbChoicePending|${f.pcStart&&WatchClient.usbEnabled(this)}|${f.pcStart&&app.bluedotoff.BackgroundWatch.enabled(this)}|${f.pcStart&&PcStart.mac(this)}|${if(f.shizuku)WatchClient.transportEnabled(this) else null}|${if(f.shizuku)ShizukuStart.state(this) else null}|$shizukuRun"
        if(lastKey==key)return;lastKey=key;code?.text?.clear();code=null;box.removeAllViews()
        progress(p.stage)
        text(if(p.stage==SetupStage.AUTOMATIC_MANAGEMENT)"어떻게 관리할까요?" else p.title,28f)
        if(f.autoBlocked&&p.stage==SetupStage.WIRELESS_DEBUGGING_OFF)listOf(GuideStep.AUTO_BLOCKER,GuideStep.AUTO_BLOCKER_OFF).forEach{add(app.bluedotoff.GuideArtwork(this,GuideSelection(it)))}
        else if(!f.pcStart || p.stage!=SetupStage.NOTIFICATION_PERMISSION)
            OnboardingGuide.current(p.stage,session.notifications,session.manualInput)?.let{image->
            add(app.bluedotoff.GuideArtwork(this,image))
        }
        if(session.manualInput&&p.stage in listOf(SetupStage.WAIT_FOR_PAIRING_ADVERTISEMENT,SetupStage.PAIRING_NOTIFICATION_READY,SetupStage.GUIDE_PAIRING_CODE_PAGE)){
            add(TextView(this).apply{
                text=app.bluedotoff.UiText.text(this@LocalAdbSetupActivity,"분할 화면으로 두 앱을 함께 열어주세요")
                textSize=18f;typeface=Typeface.create("sans-serif-medium",Typeface.BOLD);setTextColor(colors.onTertiaryContainer.toArgb())
                background=rounded(colors.tertiaryContainer.toArgb());setPadding(dp(16),dp(16),dp(16),dp(16))
            })
        }
        if(p.stage==SetupStage.AUTOMATIC_MANAGEMENT){
            text("자동으로 관리하는 두 방법은 시스템 설정을 바꿀 권한이 필요해요. 이 휴대폰에서 허용한 다른 PC의 디버깅 승인도 만료되지 않아요.",14f)
        } else text(if(session.manualInput&&p.stage in listOf(SetupStage.WAIT_FOR_PAIRING_ADVERTISEMENT,SetupStage.PAIRING_NOTIFICATION_READY,SetupStage.GUIDE_PAIRING_CODE_PAGE))"① 설정을 열고 최근 앱을 띄우세요.\n② 설정 아이콘을 눌러 ‘분할 화면으로 열기’를 고르세요.\n③ 아래에 bluedotOFF를 띄우세요." else p.body)
        if(p.action!=SetupAction.NONE&&p.stage!=SetupStage.AUTOMATIC_MANAGEMENT){if(session.manualInput&&p.stage==SetupStage.WAIT_FOR_PAIRING_ADVERTISEMENT)link(p.button){act(p.action)}else button(p.button){act(p.action)}}
        // Without automatic management the app cannot see Auto Blocker; a greyed-out switch is the sign the user sees.
        if(p.stage==SetupStage.WIRELESS_DEBUGGING_OFF&&!f.autoBlocked)add(TextView(this).apply{
            text=app.bluedotoff.UiText.text(this@LocalAdbSetupActivity,"무선 디버깅 버튼이 회색으로 잠겨 있나요? 눌러서 해결 방법 보기")
            textSize=16f;typeface=Typeface.create("sans-serif-medium",Typeface.BOLD);setTextColor(colors.onTertiaryContainer.toArgb())
            background=rounded(colors.tertiaryContainer.toArgb());setPadding(dp(16),dp(16),dp(16),dp(16));isClickable=true;setOnClickListener{autoBlockerHelp()}
        })
        val scan=session.scanProgress.takeIf{p.stage in listOf(SetupStage.VERIFYING,SetupStage.FINAL_CHECK)}
        if(scan!=null){
            text(if(scan.finishing)"${scan.total}개 앱 확인 완료 · 마무리 중…" else "${scan.completed} / ${scan.total}개 앱 확인 · ${scan.percent}%")
            add(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{
                max=100;progress=if(scan.finishing)100 else scan.percent;isIndeterminate=false;progressTintList=ColorStateList.valueOf(colors.primary.toArgb())
                progressBackgroundTintList=ColorStateList.valueOf(colors.secondaryContainer.toArgb())
            })
            if(scan.finishing)text("앱 확인을 마쳤어요. 기록과 연결 종료를 확인하고 있어요.",14f)
        }else if(p.stage in listOf(SetupStage.PAIRING,SetupStage.CONNECTING,SetupStage.VERIFYING,SetupStage.FINAL_CHECK,SetupStage.ENABLING_MANAGEMENT))add(ProgressBar(this).apply{indeterminateTintList=ColorStateList.valueOf(colors.primary.toArgb())})
        if(p.stage==SetupStage.AUTOMATIC_MANAGEMENT){
            if(session.managementError.isNotBlank())text(session.managementError,14f)
            choice("알아서 관리하기","USB 디버깅","앱을 닫아도 다시 숨겨요. 휴대폰을 다시 켜면 연결을 시도해요."){chooseUsbWatch()}
            text("USB 디버깅을 켜 두면 일부 은행·결제 앱이 안 열릴 수 있어요.",14f)
            text("보안 위험 자동 차단이 USB 디버깅을 끄면 감시가 멈춰요.",14f)
            choice("앱을 열 때만 관리","무선 디버깅","앱을 열면 다시 숨겨요. 연결할 때 무선 디버깅을 잠시 켜요."){usbChoicePending=false;act(p.action)}
            text("앱을 나가면 무선 디버깅을 꺼요. 다른 연결도 끊길 수 있어요.",14f)
            choice("직접 관리하기","","내가 직접 적용하고 복원해요. 자동 관리는 켜지 않아요."){
                usbChoicePending=false
                if(app.bluedotoff.BackgroundWatch.enabled(this@LocalAdbSetupActivity))app.bluedotoff.BackgroundWatch.set(this@LocalAdbSetupActivity,false)
                session.skipManagement()
            }
            text("나중에 설정에서 바꿀 수 있어요.",14f)
            if(usbChoicePending&&app.bluedotoff.adb.WatchClient.usbEnabled(this))box.post{finishUsbChoice()}
            if(usbChoicePending)text("개발자 옵션에서 ‘USB 디버깅’을 켠 뒤 이 화면으로 돌아오세요. 켜져 있으면 자동으로 다음 단계로 넘어가요.",14f)
        }
        // 1.2.1: Wi-Fi stays the way to start; the PC is only for users who have no Wi-Fi at all (owner 2026-10-20).
        if(p.stage==SetupStage.WIFI_NOT_CONNECTED)link("Wi-Fi가 없나요? PC로 시작하기"){noWifi()}
        if(p.stage==SetupStage.PC_START){
            // What blocks the command right now comes first (Codex U3): the helper is refused without the watch or USB debugging.
            if(!app.bluedotoff.BackgroundWatch.enabled(this)){text("백그라운드 감시가 꺼져 있어서 PC 명령이 동작하지 않아요.",14f);button("백그라운드 감시 켜기"){startPc()}}
            val ready=PcStart.prepare(this)
            if(!ready)text("시작 명령 파일을 만들지 못했어요. 휴대폰 저장공간을 확인한 뒤 이 화면을 다시 열어주세요.",14f)
            // Only the picked PC's steps and command (owner 2026-10-21): half the text, nothing to skip over.
            val mac=PcStart.mac(this)
            text("사용할 PC를 고르세요",14f)
            pcChoice(mac)
            PcStart.steps(mac).forEachIndexed{i,step->
                text("${i+1}. "+app.bluedotoff.UiText.text(this,step))
                // Step 2 leads to the switch itself (owner 2026-10-21); developer options are on here (setup step 3 comes first).
                if(i==1){if(WatchClient.usbEnabled(this))text("✓ "+app.bluedotoff.UiText.text(this,"USB 디버깅이 켜졌어요"),14f) else link("USB 디버깅 켜러 가기"){app.bluedotoff.SettingsEntrypoints.developerOptions(this)}}
            }
            if(ready){
                add(TextView(this).apply{
                    text=PcStart.command(mac);textSize=14f;typeface=Typeface.MONOSPACE;setTextIsSelectable(true);setTextColor(colors.onSurface.toArgb())
                    background=rounded(colors.surfaceContainerHigh.toArgb());setPadding(dp(16),dp(16),dp(16),dp(16))
                })
                button("PC로 안내 보내기"){PcStart.share(this,mac)}
                link("명령 복사"){PcStart.copy(this,mac)}
            }
            link("명령이 안 될 때"){app.bluedotoff.ScopeDialogs.pcHelp(this)}
            text(PcStart.AGAIN,14f)
            link("Wi-Fi로 연결할게요"){stopPc()}
        }
        if(p.stage==SetupStage.SHIZUKU_OFFER)link("bluedotOFF로 직접 연결할게요"){session.chooseShizuku(false)}
        if(p.stage==SetupStage.SHIZUKU_START)shizukuStart()
        if(p.stage==SetupStage.BATTERY_OPTIMIZATION)link("나중에"){session.skipBatteryChoice()}
        if(p.stage==SetupStage.NOTIFICATION_PERMISSION)link("알림 없이 계속"){if(session.facts.pcStart)session.skipNotifications() else recommendNotifications()}
        if(p.stage==SetupStage.NEARBY_PERMISSION)link("직접 입력으로 연결"){session.skipNearby()}
        if(p.stage in listOf(SetupStage.WAIT_FOR_PAIRING_ADVERTISEMENT,SetupStage.PAIRING_NOTIFICATION_READY,SetupStage.GUIDE_PAIRING_CODE_PAGE)){
            if(session.manualInput){
                text("설정 → 무선 디버깅에서 ‘페어링 코드로 기기 페어링’을 누르세요. 창을 닫지 말고 아래에 숫자를 입력하세요.")
                if(session.notifications&&(!session.requiresNearbyPermission||session.broad))link("알림에서 코드 입력으로 돌아가기"){
                    if(!session.returnToNotificationPairing())android.widget.Toast.makeText(this,app.bluedotoff.UiText.text(this,"알림을 쓸 수 없어요. 이 화면에서 입력해 주세요."),android.widget.Toast.LENGTH_LONG).show()
                }
                var port:EditText?=null
                if(session.needsPort){port=EditText(this).apply{hint=app.bluedotoff.UiText.text(this@LocalAdbSetupActivity,"페어링 포트");inputType=InputType.TYPE_CLASS_NUMBER;isSaveEnabled=false};input(port)}
                code=EditText(this).apply{hint=app.bluedotoff.UiText.text(this@LocalAdbSetupActivity,"6자리 페어링 코드");inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD;isSaveEnabled=false;importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS}
                input(code!!)
                if(session.inputError)text("6자리 숫자와 코드 화면의 포트를 확인해주세요.")
                button("이 코드로 연결"){val input=code!!.text;session.submit(input,manualPort=port?.text?.toString()?.toIntOrNull());input.clear()}
            }else link("알림이 보이지 않나요? 앱에서 코드 입력"){session.openManual()}
            link("연결 준비 취소"){session.close();finish()}
        }
        if(p.stage==SetupStage.CONNECTION_RECOVERY&&!f.pcStart)link("한 번만 다시 페어링"){session.beginPairing()}
        link(if(advanced)"고급 옵션 닫기" else "문제가 있나요? 고급 옵션"){advanced=!advanced;render()}
        if(advanced){
            if(p.stage==SetupStage.READY)button("홈으로 돌아가기"){returnHome()}
            text("네트워크 권한은 이 휴대폰의 연결에만 사용해요. 직접 켜는 업데이트 확인 말고는 인터넷을 쓰지 않아요.",14f)
            link("이 앱의 알림 설정"){openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName))}
            link("무선 디버깅 화면 열기"){wirelessSettings()}
            link("연결할 기기 선택"){session.chooseConnection()}
            link("새 코드로 다시 페어링"){session.beginPairing()}
            if(app.bluedotoff.BuildConfig.DEBUG){
                link("읽기 전용 전체 검증"){session.debugReadOnly(false)}
                link("연결 중단 검사 (읽기 전용)"){session.debugReadOnly(true)}
                link("대량 연결 검증 (읽기 전용)"){session.debugBatchReadOnly()}
                if(session.diagnosticResult.isNotBlank())text(session.diagnosticResult,14f)
            }
            link("이 앱의 페어링 초기화"){
                app.bluedotoff.ScopeDialogs.alert(this,"이 앱의 연결 정보 초기화","bluedotOFF의 키만 삭제해요. Android 설정의 페어링된 기기 목록은 직접 관리할 수 있어요. 등록 앱의 표시 설정은 바뀌지 않아요.",
                    "초기화" to {if(!LocalAdbSession.busy){AdbHostIdentity(this).reset();session.beginPairing()}},"취소" to {})
            }
        }
    }
    private fun openSecuritySettings(){if(app.bluedotoff.SettingsEntrypoints.autoBlocker(this))securitySettingsOpened=true}
    private fun autoBlockerHelp(){app.bluedotoff.ScopeDialogs.autoBlocker(this,::openSecuritySettings)}
    /** "PC로 시작" runs the background watch (the helper is that watch): one notice says so with the watch risks. */
    private fun noWifi(){
        app.bluedotoff.ScopeDialogs.watch(this,"Wi-Fi 없이 PC로 시작할까요?","보통은 Wi-Fi로 시작해요. 다른 휴대폰의 핫스팟에 연결해도 될 수 있어요. Wi-Fi가 전혀 없다면 PC와 USB 케이블로 시작할 수 있어요. PC로 시작하면 백그라운드 감시 방법으로만 동작하고, 휴대폰을 다시 시작하거나 bluedotOFF를 업데이트할 때마다 PC에서 명령을 다시 실행해야 해요.","PC로 시작",onCancel=::cancelIntro){acceptIntro();startPc()}
    }
    /** 1.3.6 Shizuku mode: the watch risk notice (as for PC start), then the steps Shizuku needs. */
    private fun offerShizuku(){
        app.bluedotoff.ScopeDialogs.watch(this,"Shizuku로 연결할까요?",SHIZUKU_INTRO,"Shizuku로 연결",shizuku=true,onCancel=::cancelIntro){acceptIntro();chooseShizuku()}
    }
    private fun chooseShizuku(){
        // Turning the watch back on in Shizuku mode is not a new choice: backing out keeps the mode (1.3.7 review).
        if(!ShizukuStart.chosen(this)){intent.removeExtra(WIRELESS_SETUP);intent.putExtra(PC_CHOSEN_HERE,true)}
        val ui=getSharedPreferences("ui-state",0)
        if(!app.bluedotoff.BackgroundWatch.enabled(this)){app.bluedotoff.BackgroundWatch.set(this,true);ui.edit().putBoolean("pcStartWatchOn",true).apply()}
        shizukuRun=0;session.chooseShizuku(true)
    }
    /** 0 idle, 1 starting, 2 failed (the user retries). */
    private var shizukuRun=0
    /** What Shizuku still needs comes first; once it is ready the watch starts by itself (once; a failure waits for the user). */
    private fun shizukuStart(){
        if(!app.bluedotoff.BackgroundWatch.enabled(this)){text("백그라운드 감시가 꺼져 있어서 Shizuku로 시작할 수 없어요.",14f);button("백그라운드 감시 켜기"){chooseShizuku()};link("bluedotOFF로 직접 연결할게요"){stopShizuku()};return}
        when(ShizukuStart.state(this)){
            ShizukuStart.State.MISSING->text("Shizuku가 설치되어 있지 않아요. Shizuku를 설치하고 켠 뒤 이 화면을 다시 열어주세요.",14f)
            ShizukuStart.State.OFF->{text("Shizuku를 먼저 켜 주세요. Shizuku 앱에서 시작한 뒤 이 화면으로 돌아오면 이어서 진행해요.",14f);button("Shizuku 열기"){ShizukuStart.open(this)}}
            ShizukuStart.State.ROOT->text("루트 권한으로 실행 중인 Shizuku는 지원하지 않아요. Shizuku를 무선 디버깅으로 시작해주세요.",14f)
            ShizukuStart.State.NOT_ALLOWED->{text("Shizuku에서 bluedotOFF를 허용해주세요.",14f);button("Shizuku에서 허용"){ShizukuStart.request(this)}}
            ShizukuStart.State.READY->when{
                !WatchClient.transportEnabled(this)->{text("Shizuku로 시작하려면 USB 또는 무선 디버깅을 켜주세요.",14f);link("디버깅 설정 열기"){app.bluedotoff.SettingsEntrypoints.developerOptions(this)}}
                shizukuRun==2->{text("Shizuku로 시작하지 못했어요. 다시 시도해주세요.",14f);button("다시 시도"){startShizukuWatch()}}
                else->{add(ProgressBar(this).apply{indeterminateTintList=ColorStateList.valueOf(colors.primary.toArgb())});if(shizukuRun==0)box.post{startShizukuWatch()}}
            }
        }
        text("USB 또는 무선 디버깅 중 하나는 켜 두세요. 둘 다 꺼지면 감시가 멈춰요. 감시를 새로 시작할 때는 Shizuku도 켜져 있어야 해요.",14f)
        link("bluedotOFF로 직접 연결할게요"){stopShizuku()}
    }
    private fun startShizukuWatch(){
        if(shizukuRun==1)return
        shizukuRun=1;lastKey="";render()
        val c=applicationContext
        Thread{
            val wanted={ShizukuStart.chosen(c)&&!isFinishing&&!isDestroyed}
            var ok=false
            for(attempt in 0..1){
                var running:kotlinx.coroutines.Job?=null
                ok=runCatching{WatchClient.ensureStarted(c,userAction=true,onWait={if(it is WatchClient.StartWait.InFlight)running=it.finished},stillWanted=wanted)}.getOrDefault(false)
                // A start begun before this screen was recreated (fold, rotation) or by another path (Home's wireless try) is
                // still running: wait for it, then start through Shizuku once more if it did not bring the watch (1.3.7 review).
                val job=running?:break
                kotlinx.coroutines.runBlocking{job.join()}
                ok=WatchClient.available(c)
                if(ok||!wanted())break
            }
            runOnUiThread{shizukuRun=if(ok)0 else 2;lastKey="";session.refresh();render()}
        }.start()
    }
    /** Back to the standalone connection: the watch is turned off again only if choosing Shizuku turned it on. */
    private fun stopShizuku(){
        val here=intent.getBooleanExtra(PC_CHOSEN_HERE,false)||intent.getBooleanExtra(SHIZUKU_SWITCH,false)
        // Already in Shizuku mode (not chosen on this screen): the mode stays until the wireless setup has passed (Codex review).
        if(!here){openWirelessSetup();return}
        intent.removeExtra(PC_CHOSEN_HERE)
        val ui=getSharedPreferences("ui-state",0)
        val pc=ui.getBoolean("shizukuFromPc",false)
        if(intent.getBooleanExtra(SHIZUKU_SWITCH,false)){
            // Settings' switch puts back only what it changed: the watch it turned on and PC start's note (1.3.7 review).
            if(ui.getBoolean("shizukuWatchWasOff",false)){app.bluedotoff.BackgroundWatch.set(this,false);if(!ui.getBoolean("shizukuNoteWas",false))ui.edit().remove("pcStartWatchOn").apply()}
        }else if(ui.getBoolean("pcStartWatchOn",false)){app.bluedotoff.BackgroundWatch.set(this,false);ui.edit().remove("pcStartWatchOn").apply()}
        ui.edit().remove("shizukuFromPc").remove("shizukuWatchWasOff").remove("shizukuNoteWas").apply()
        session.chooseShizuku(false)
        if(pc)session.choosePcStart(true)
        if(intent.getBooleanExtra(SHIZUKU_SWITCH,false))finish()
    }
    private fun openWirelessSetup(){
        startActivity(Intent(this,LocalAdbSetupActivity::class.java).putExtra(WIRELESS_SETUP,true))
        finish()
    }
    private fun startPc(){
        // Re-enabling the watch or returning to an existing PC route is not a new choice to undo.
        intent.removeExtra(WIRELESS_SETUP)
        val ui=getSharedPreferences("ui-state",0)
        val watching=app.bluedotoff.BackgroundWatch.enabled(this)
        val shizuku=ShizukuStart.chosen(this)
        if(beforePc==null && (!PcStart.chosen(this)||shizuku)){
            intent.putExtra(PC_CHOSEN_HERE,true)
            beforePc=Bundle().apply {
                putBoolean("shizuku",shizuku)
                putBoolean("watch",watching)
                putBoolean("note",ui.getBoolean("pcStartWatchOn",false))
            }
        }
        if(!watching){app.bluedotoff.BackgroundWatch.set(this,true);ui.edit().putBoolean("pcStartWatchOn",true).apply()}
        session.choosePcStart(true)
    }
    private fun returnHome(){
        // Keep the working PC choice until this wireless setup has actually passed its checks.
        if(intent.getBooleanExtra(WIRELESS_SETUP,false)&&!session.facts.pcStart&&session.facts.verified){
            WirelessWork.changeRoute(this,confirmedDirect=true){
                getSharedPreferences("ui-state",0).edit().putBoolean("pcStart",false).putBoolean("shizukuStart",false).remove("pcStartWatchOn").remove("shizukuFromPc").commit()
            }
        }
        // A finished visit has nothing left to back out of (1.3.7 review).
        getSharedPreferences("ui-state",0).edit().remove("shizukuFromPc").remove("shizukuWatchWasOff").remove("shizukuNoteWas").apply()
        if(securitySettingsOpened&&session.facts.verified&&!session.facts.pcStart&&!app.bluedotoff.BackgroundWatch.enabled(this))
            getSharedPreferences("ui-state",0).edit().putBoolean(AutoBlocker.SETUP_VISIT,true).apply()
        session.close(keepScan=true)
        startActivity(Intent(this,app.bluedotoff.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));finish()
    }
    /** Back to Wi-Fi: the watch is turned off again only if "PC로 시작" turned it on. */
    private fun stopPc(){
        // Keep a working PC configuration until returnHome commits a verified wireless setup.
        if(!intent.getBooleanExtra(PC_CHOSEN_HERE,false)){openWirelessSetup();return}
        val prior=beforePc?:Bundle.EMPTY
        beforePc=null
        intent.removeExtra(PC_CHOSEN_HERE)
        if(!prior.getBoolean("watch")){
            val ui=getSharedPreferences("ui-state",0)
            if(ui.getBoolean("pcStartWatchOn",false))app.bluedotoff.BackgroundWatch.set(this,false)
            if(!prior.getBoolean("note"))ui.edit().remove("pcStartWatchOn").apply()
        }
        if(prior.getBoolean("shizuku")){
            ShizukuStart.choose(this,true)
            openWirelessSetup()
        }else session.choosePcStart(false)
    }
    private fun chooseScope(){
        // Owner choice (2026-10-17): one explicit "이 범위로 시작". Choosing a scope here changes no app, so the
        // repeated confirmation was dropped; lowering an applied scope still asks first (MainActivity).
        app.bluedotoff.ScopeDialogs.choose(this,ApplicationScope.NORMAL,firstSetup=true){scope->session.chooseScope(scope)}
    }
    private fun act(action:SetupAction){when(action){
        SetupAction.START->session.welcome()
        SetupAction.NOTIFICATIONS->requestNotifications()
        SetupAction.DEVICE_INFO->{PairingNotifications.developerHint(this);app.bluedotoff.SettingsEntrypoints.softwareInformation(this)}
        SetupAction.WIFI_SETTINGS->app.bluedotoff.SettingsEntrypoints.wifi(this)
        SetupAction.WIRELESS_SETTINGS->wirelessSettings()
        SetupAction.NEARBY->{if(session.requiresNearbyPermission){permissionDialog=true;requestPermissions(arrayOf("android.permission.ACCESS_LOCAL_NETWORK"),71)}else session.skipNearby()}
        SetupAction.AUTOMATIC_MANAGEMENT->{usbChoicePending=false;session.enableManagement()}
        SetupAction.BATTERY_OPTIMIZATION->{batterySettingsOpened=true;if(!app.bluedotoff.BatteryOptimization.open(this))batterySettingsOpened=false}
        SetupAction.APPLICATION_SCOPE->chooseScope()
        SetupAction.RETRY_PAIRING->session.beginPairing()
        SetupAction.RETRY_CONNECTION,SetupAction.RESUME->session.retryConnection()
        SetupAction.CHOOSE_CONNECTION->session.chooseConnection()
        SetupAction.SECURITY_SETTINGS->openSecuritySettings()
        SetupAction.SHIZUKU->offerShizuku()
        SetupAction.NONE->Unit
    }}
    override fun onRequestPermissionsResult(r:Int,p:Array<String>,g:IntArray){
        super.onRequestPermissionsResult(r,p,g);permissionDialog=false
        if(r==70){session.notificationsResult();lastKey="";render();return}
        if(r==71){
            if(!session.broad)session.skipNearby()else session.permissionsChanged()
            lastKey="";render()
        }
    }
    private fun backFromSetup(){
        if(permissionDialog)return
        val facts=session.facts
        // Cancel a new route until verification, including developer settings and helper checks.
        // Back from an established route only closes setup.
        when {
            !facts.pcStart && SetupFlow.stage(facts)==SetupStage.NOTIFICATION_PERMISSION && !session.notifications->recommendNotifications()
            // Advanced options keep READY visible. Back finishes the verified route like Home.
            SetupFlow.stage(facts)==SetupStage.READY->returnHome()
            facts.shizuku && intent.getBooleanExtra(SHIZUKU_SWITCH,false)->stopShizuku()
            facts.pcStart && !facts.verified && intent.getBooleanExtra(PC_CHOSEN_HERE,false)->
                if(facts.shizuku)stopShizuku() else stopPc()
            else->finish()
        }
    }
    private fun recommendNotifications(){
        if(notificationReminder!=null)return
        notificationReminder=app.bluedotoff.ScopeDialogs.alert(this,"알림을 켜면 더 쉽게 연결할 수 있어요",
            "알림에서 코드를 입력하면 설정 화면을 나갈 필요가 없어요. 알림 없이 계속하려면 설정과 이 앱을 분할 화면으로 함께 열어야 해요.",
            "알림 허용" to {requestNotifications()},"분할 화면으로 계속" to {session.skipNotifications()},"돌아가기" to {},onClose={notificationReminder=null})
    }
    private fun requestNotifications(){
        if(session.notifications){session.notificationsResult();return}
        val prefs=getSharedPreferences("ui-state",0)
        if(checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED ||
            prefs.getBoolean("notificationRequested",false)&&!shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)){
            notificationSettingsOpened=true
            openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName))
        }else{
            permissionDialog=true;session.notificationsAsked();prefs.edit().putBoolean("notificationRequested",true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),70)
        }
    }
    private fun openSettings(intent:Intent){runCatching{startActivity(intent)}.onFailure{startActivity(Intent(Settings.ACTION_SETTINGS))}}
    private fun wirelessSettings(){
        if(session.needsNearbyBeforeSettings){session.refresh();lastKey="";render();return}
        // Prepare while visible; returning from Settings is not a prerequisite.
        session.prepareSettingsHandoff()
        val direct=Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS")
        if(direct.resolveActivity(packageManager)!=null)openSettings(direct)
        else openSettings(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(":settings:fragment_args_key","toggle_adb_wireless").putExtra(":settings:show_fragment_args",Bundle().apply{putString(":settings:fragment_args_key","toggle_adb_wireless")}))
    }
}

// Map the actual question rather than its position. PC and Shizuku may skip management entirely.
internal fun setupGroup(stage: SetupStage): Int = when(stage) {
    SetupStage.AUTOMATIC_MANAGEMENT, SetupStage.ENABLING_MANAGEMENT, SetupStage.BATTERY_OPTIMIZATION -> 2
    SetupStage.APPLICATION_SCOPE, SetupStage.FINAL_CHECK, SetupStage.READY -> 3
    else -> 1
}
