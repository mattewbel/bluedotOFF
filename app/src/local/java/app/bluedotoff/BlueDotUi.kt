@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package app.bluedotoff

import android.animation.ValueAnimator
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Home
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.text
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import app.bluedotoff.core.*
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput

// Full-bleed illustration inside Home's normal text gutters. No negative touch margins.
private fun Modifier.edgeArtwork()=layout { measurable, constraints ->
    val gutter=BlueDotAppearance.PAGE_GUTTER.dp.roundToPx()
    val content=measurable.measure(constraints.offset(horizontal=gutter*2))
    layout(constraints.maxWidth,content.height){ content.placeRelative(-gutter,0) }
}

private val DotBlue = BlueDotAppearance.dotBlue
fun TargetState.label(): String = when(this) {
    TargetState.APPLIED -> "숨김 적용됨"
    TargetState.NOT_APPLIED -> "적용 안 됨"
    TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE,TargetState.PENDING_SHOW -> "확인 필요"
    TargetState.NEEDS_REAPPLY_BOOT -> "재부팅 · 재적용 필요"
    TargetState.NEEDS_REAPPLY_UPDATE -> "업데이트 · 재적용 필요"
    TargetState.NEEDS_REAPPLY_POLICY -> "표시 설정 변경 · 재적용 필요"
    TargetState.NEEDS_RECHECK_FIRMWARE -> "휴대폰 업데이트 · 다시 확인 필요"
    TargetState.UNSUPPORTED_STATE -> "권한 상태 확인 필요"
    TargetState.MISSING_TARGET -> "삭제된 앱 · 조치 필요 없음"
    TargetState.SHARED_UID_BLOCKED -> "다른 앱과 묶임 · 적용 불가"
    TargetState.SHARED_UID_CHANGED -> "앱 묶음 변경 · 확인 필요"
    TargetState.NEEDS_REVIEW -> "확인 필요"
    TargetState.SHIZUKU_REQUIRED -> "연결 후 확인 필요"
    TargetState.FAILED_SAFE -> "다시 확인 필요"
    TargetState.FAILED_ROLLBACK -> "확인 필요 · 변경 잠김"
    TargetState.INACTIVE_INSTALL -> "새 설치 · 새로 등록 필요"
}
private fun Snapshot.blockReason(): String = rejectionReason()

private fun Entry.reviewReason(): String? = when {
    error.isNotBlank() -> UiText.error(error)
    !enabled || restoreRequested -> null
    state == TargetState.APPLIED && !settlingVerified -> "숨김이 유지되는지 다시 확인해야 해요."
    state in listOf(TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE,TargetState.PENDING_SHOW,TargetState.NEEDS_REVIEW) ->
        "작업 결과를 확인하지 못했어요. 등록 기록은 그대로예요."
    else -> null
}

@Composable
fun BlueDotApp(model: UiModel, navigate: (Page)->Unit, select: (String)->Unit, hide: (String)->Unit, restore: (String)->Unit, hideAll: ()->Unit, restoreAll: ()->Unit, openBackend: ()->Unit, setupBackend: ()->Unit, authorize: ()->Unit, refresh: ()->Unit, allowNotifications: ()->Unit, dismissNotifications: ()->Unit, begin: ()->Unit, loadApps: ()->Unit, clearNotice: ()->Unit, togglePick:(String)->Unit={}, addSelected:()->Unit={}, queryChanged:(String)->Unit={},filterChanged:(AppFilter)->Unit={},editHome:()->Unit={},toggleHome:(String)->Unit={},restoreSelected:()->Unit={},contentShown:()->Unit={},pickerRevision:Long=0L,historyViewChanged:(HistoryView)->Unit={},pickerViewChanged:(PickerView)->Unit={},wirelessExit:()->Unit={},toggleAll:()->Unit={},managementChanged:(Boolean)->Unit={},removeManagementPermission:()->Unit={},sharedInspect:(String)->Unit={},sharedAccept:()->Unit={},sharedDismiss:()->Unit={},scopeChange:()->Unit={},reapplyNeeded:(List<String>)->Unit={},notificationChanged:(Boolean)->Unit={},recheck:()->Unit={},bigGroupsAccept:()->Unit={},bigGroupsDismiss:()->Unit={},restorePickAll:(List<String>)->Unit={},rejectedDismiss:()->Unit={},showPick:(String)->Unit={},showPickAll:(List<String>)->Unit={},showSelected:()->Unit={},refreshHistory:()->Unit={},autoReapplyChanged:(Boolean)->Unit={},openShow:()->Unit={},beforeUninstall:()->Unit={},uninstallDismiss:()->Unit={},openAppInfo:()->Unit={},copyDiagnostics:()->Unit={},backgroundWatchChanged:(Boolean)->Unit={},openDeveloperOptions:()->Unit={},openBattery:(Boolean)->Unit={},dismissFirmwareNotice:()->Unit={},updateOfferAnswer:(Boolean)->Unit={},updateCheckChanged:(Boolean)->Unit={},checkUpdateNow:()->Unit={},openUpdate:(String)->Unit={},skipUpdate:(String)->Unit={},pcStart:()->Unit={},wifiSetup:()->Unit={},watchAfterUsb:()->Unit={},openSecurity:()->Unit={},useShizuku:()->Unit={},openReapplyReview:(()->Unit)?=null,closeReapplyReview:()->Unit={},confirmReapplyReview:(Set<String>)->Unit={},excludeManagement:(String)->Unit={},resumeManagement:(String)->Unit={},openExcluded:()->Unit={},
    introMethod:(String)->Unit={begin()},dismissUpgrade:()->Unit={},clearPick:()->Unit={}) {
    // The preview is an explicit request for this visit. Don't reopen an old request on a
    // different page, after an intervening operation, or after restoring the activity.
    var requestedUpdate by remember { mutableStateOf<String?>(null) }
    val preview=requestedUpdate?.takeIf { tag->
        !model.busy && model.gate==Gate.READY && model.reapplyReview==null &&
            (model.page==Page.HOME && tag==model.updateCard ||
                model.page==Page.SETTINGS && model.updateCheck && tag==model.latestVersion)
    }
    if(requestedUpdate!=null && preview==null)SideEffect{requestedUpdate=null}
    // Keep the offset across Help, Exclusions and their detail pages without retaining dialogs.
    val settingsScroll = rememberScrollState()
    val homeState=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val requestPreview:(String)->Unit = { requestedUpdate=it }
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val motion = ValueAnimator.areAnimatorsEnabled()
    LaunchedEffect(model.page,pickerRevision){if(model.page==Page.PICK&&model.discovered.isNotEmpty()&&model.pickerRows!=null){withFrameNanos{};contentShown()}}
    val tint by animateFloatAsState(model.blueRemaining, if(motion) tween(580) else snap(), label="blue tint")
    val home = LocalAppearance.current?.style ?: HomeStyle.CLASSIC
    val themed = model.gate == Gate.READY && home != HomeStyle.CLASSIC
    val base = BlueDotAppearance.scheme(context,dark,if(themed) 0f else tint)
    val scheme = if (!themed) base else homeColors(base,dark,home)
    val surface = if(themed)scheme.surface else BlueDotAppearance.scheme(context,dark,0f).surface
    // A restore that skipped apps keeps its card: the 5-second snackbar alone read as "everything was restored".
    val expires=model.completion?.let{done->
        done.error.isBlank()&&done.cleanupWarning.isBlank()&&done.results.isNotEmpty()&&done.results.all{it.handled}&&
            (!done.hide||done.results.any{it.skippedAlreadyOff!=null})
    }==true&&model.restoreSkipped==0
    var showSkipped by rememberSaveable{mutableStateOf(false)}
    var completionVisible by remember(model.completion){mutableStateOf(true)}
    LaunchedEffect(model.completion){
        val done=model.completion
        if(done!=null&&expires){
            val age=if(done.completedAt>0)(System.nanoTime()/1_000_000-done.completedAt).coerceAtLeast(0) else 0L
            delay((5000L-age).coerceAtLeast(0));completionVisible=false
        }
    }
    var showRestoreAll by remember { mutableStateOf(false) }
    var showRestoreMenu by remember { mutableStateOf(false) }
    var showReapplyNeeded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(model.reapplyCount,model.busy,model.page,model.gate){
        if(model.reapplyCount==0||model.busy||model.page!=Page.HOME||model.gate!=Gate.READY)showReapplyNeeded=false
    }
    val snackbars = remember { SnackbarHostState() }
    val snackScope = rememberCoroutineScope()
    var showAutoBlocker by rememberSaveable { mutableStateOf(false) }
    // Measured height of the bottom navigation, so notices sit above it on every screen size and font scale.
    var navHeight by remember { mutableStateOf(0) }
    // Height of a page's pinned bottom buttons (앱 추가, 복원, 숨김 풀기), so notices do not cover those either.
    var actionHeight by remember { mutableStateOf(0) }
    val reportActions=remember{{h:Int->actionHeight=h}}
    LaunchedEffect(model.notice,model.busy,model.blockerReminder) { if(model.notice==app.bluedotoff.adb.AutoBlocker.MESSAGE&&!model.busy){showAutoBlocker=true;clearNotice()} else if((model.notice.isNotBlank()||model.blockerReminder)&&!model.busy){
        val text=listOfNotNull(model.notice.takeIf{it.isNotBlank()}?.let{UiText.text(context,UiText.error(it))},
            if(model.blockerReminder)UiText.text(context,app.bluedotoff.adb.AutoBlocker.FINISHED) else null).joinToString("\n")
        clearNotice()
        // Shown for 5 s in its own scope: clearing or replacing the notice right after must not cut it short (it looked like ~1 s).
        snackScope.launch{snackbars.currentSnackbarData?.dismiss();val shown=launch{snackbars.showSnackbar(text,duration=SnackbarDuration.Indefinite)};kotlinx.coroutines.delay(5000);shown.cancel()}} }
    MaterialTheme(colorScheme=scheme) {
        BackHandler(enabled=model.busy&&!model.autoReapplying) {}
        BackHandler(enabled=model.page!=Page.HOME&&(!model.busy||model.autoReapplying)) { navigate(when(model.page){Page.DETAIL->model.detailBack;Page.SHOW,Page.HELP->model.pageBack;Page.EXCLUDED->Page.SETTINGS;else->Page.HOME}) }
        Surface(Modifier.fillMaxSize(),color=surface,contentColor=scheme.onSurface) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                if(model.busy&&!model.scopePreview&&!model.autoReapplying){
                    val restoring=!model.operationHide
                    if(restoring)Box(Modifier.fillMaxSize().background(DotBlue))
                    BlueWaterBackground(tint,if(restoring)Color(0xFF191C20)else DotBlue,Modifier.fillMaxSize(),moving=motion)
                }else if(!themed) BlueWaterBackground(tint,BlueDotAppearance.scheme(context,dark,1f).surface,Modifier.fillMaxSize())
                val wide=maxWidth>=760.dp || (themed && maxWidth>=600.dp && maxHeight<500.dp)
                val catHeader = themed && home==HomeStyle.CAT && model.page==Page.HOME && !wide && model.unbrokenSky()
                val seaHeader = themed && home==HomeStyle.SEA && model.page==Page.HOME && !wide && model.unbrokenSky()
                val sky=if(seaHeader) seaLight(remember(model){homeScene(model)},dark,motion) else null
                val headerInk=sky?.ink?.value ?: if(catHeader) Color(0xff201f25) else scheme.onSurface
                // Keep scroll/selection composition alive, but hide the page behind
                // the work overlay visually and from accessibility services.
                val pageVisibility=if(model.busy&&!model.scopePreview&&!model.autoReapplying)Modifier.alpha(0f).clearAndSetSemantics{} else Modifier
                Column(Modifier.fillMaxSize().then(pageVisibility).padding(horizontal=if(wide)BlueDotAppearance.WIDE_GUTTER.dp else BlueDotAppearance.PAGE_GUTTER.dp)) {
                    if(model.page==Page.HOME||model.gate!=Gate.READY)Row(Modifier.fillMaxWidth()
                        .then(when {
                            sky!=null -> Modifier.edgeArtwork().seaHeader(sky).padding(horizontal=BlueDotAppearance.PAGE_GUTTER.dp)
                            catHeader -> Modifier.edgeArtwork().background(catSky(dark)).padding(horizontal=BlueDotAppearance.PAGE_GUTTER.dp)
                            else -> Modifier
                        })
                        .heightIn(min=if(seaHeader)68.dp else BlueDotAppearance.HEADER_HEIGHT.dp),verticalAlignment=Alignment.CenterVertically) {
                        var dotOff by remember{mutableStateOf(false)}
                        val dotScale by animateFloatAsState(if(dotOff)0f else 1f,tween(240),label="logoDot")
                        LaunchedEffect(dotOff){if(dotOff){kotlinx.coroutines.delay(800);dotOff=false}}
                        if(themed){
                            val mark=Modifier.padding(end=8.dp).size(22.dp)
                                .graphicsLayer{scaleX=dotScale;scaleY=dotScale}
                                .clickable{dotOff=true}.semantics { contentDescription=UiText.text(context,"bluedotOFF 아이콘") }
                            if(seaHeader||catHeader)IllustratedMark(headerInk,mark) else PeekingMark(mark)
                        }
                        Text(androidx.compose.ui.res.stringResource(R.string.brand_name),color=if(catHeader||seaHeader)headerInk else Color.Unspecified,style=if(themed)MaterialTheme.typography.titleLarge.copy(fontWeight=androidx.compose.ui.text.font.FontWeight.Bold) else MaterialTheme.typography.headlineSmall,letterSpacing=(-0.8).sp,modifier=Modifier.weight(1f))
                        if(model.page==Page.HELP) TextButton(onClick={navigate(Page.HOME)},enabled=!model.busy){Text("홈")}
                        if(themed) {
                            val standard=LocalDensity.current.fontScale<=1.12f &&
                                androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp>=366
                            val contrast=if(catHeader||seaHeader)scheme.copy(primary=headerInk,
                                onSurface=headerInk,onSurfaceVariant=headerInk) else scheme
                            MaterialTheme(colorScheme=contrast){
                                if(!model.journalProblem&&model.visibleEntries.isNotEmpty()){
                                    if((home!=HomeStyle.CAT||wide) && !model.lastCheckFailed && standard)
                                        Box(Modifier.weight(1f)){CheckLine(model,recheck)}
                                    else RefreshButton(model.rechecking,!model.busy&&model.canOperate,recheck)
                                }
                                if(catHeader && standard)IconButton(onClick={navigate(Page.SETTINGS)}, enabled=!model.busy){
                                    Icon(androidx.compose.material.icons.Icons.Outlined.Settings,
                                        UiText.text(context,"설정"),Modifier.size(23.dp),tint=headerInk)
                                }
                            }
                        } else Box(Modifier.padding(start=12.dp).size(18.dp).graphicsLayer{scaleX=dotScale;scaleY=dotScale}.background(DotBlue,CircleShape)
                            .clickable(interactionSource=remember{androidx.compose.foundation.interaction.MutableInteractionSource()},indication=null){dotOff=true}
                            .semantics { contentDescription=UiText.text(context,"bluedotOFF 아이콘") })
                    }
                    if(!(model.page==Page.HOME||model.gate!=Gate.READY))Spacer(Modifier.height(16.dp))
                    // Automatic re-apply and quiet checks never push the page down (owner 2026-10-22): Home shows them in its
                    // last-check line, History on its refresh icon, every other page as one thin bar over the top edge.
                    if(model.page!=Page.HOME&&model.page!=Page.HISTORY&&model.gate==Gate.READY){
                        val auto=model.busy&&model.autoReapplying
                        val quiet=model.rechecking&&!model.busy&&!(model.page==Page.PICK&&model.loadingApps)
                        val fraction=if(auto)model.progress?.let{it.percent/100f} else model.scanProgress?.let{it.percent/100f}
                        if(delayedShown(auto||quiet))Box(Modifier.fillMaxWidth().height(0.dp)){
                            val bar=Modifier.fillMaxWidth().wrapContentHeight(align=Alignment.Top,unbounded=true)
                            if(fraction!=null)LinearProgressIndicator(progress={fraction},modifier=bar) else LinearProgressIndicator(bar)
                        }
                    }
                    if(!model.busy&&(!expires||completionVisible))model.completion?.takeUnless{it.hide&&it.error.isBlank()&&it.cleanupWarning.isBlank()&&it.results.isNotEmpty()&&it.results.all{r->r.success}}?.let{done->
                        Surface(Modifier.fillMaxWidth().padding(bottom=8.dp),shape=RoundedCornerShape(12.dp),color=MaterialTheme.colorScheme.secondaryContainer){
                            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                                val headline=done.summary()
                                Text(headline,style=MaterialTheme.typography.titleSmall)
                                if(done.results.any{it.skippedAlreadyOff!=null} && headline!=done.alreadyOffNotice())
                                    Text(done.alreadyOffNotice(),style=MaterialTheme.typography.bodySmall)
                                if(!done.hide&&!done.show&&model.restoreSkipped>0){
                                    Text("확인이 필요한 ${model.restoreSkipped}개 앱은 건너뛰었어요.",style=MaterialTheme.typography.bodySmall)
                                    if(model.otherCheckCount>0)TextButton(onClick={showSkipped=true}){Text("남은 앱 보기")}
                                }
                                if(done.error.isNotBlank() && UiText.error(done.error)!=headline)Text(UiText.error(done.error),style=MaterialTheme.typography.bodySmall)
                                // Leaving the screen stops the batch; the unfinished apps stay selected, so say so (1.1.5).
                                if(!done.auto&&done.error.contains("화면을 떠나")){val left=when{done.show->if(model.page==Page.SHOW)model.showPicked.size else 0;done.hide->if(model.page==Page.PICK)model.picked.size else 0;else->if(model.page==Page.RESTORE)model.homePicked.size else 0}
                                    if(left>0)Text("남은 ${left}개 앱은 선택된 그대로예요. 아래 버튼을 다시 누르면 이어서 진행해요.",style=MaterialTheme.typography.bodySmall)}
                                if(model.wirelessWarning.isNotBlank()){
                                    Text(UiText.error(model.wirelessWarning),style=MaterialTheme.typography.bodySmall)
                                    TextButton(onClick=wirelessExit){Text("무선 디버깅 열기")}
                                }
                            }
                        }
                    }
                    Box(Modifier.weight(1f)) { CompositionLocalProvider(LocalBottomActions provides reportActions) {
                    if(model.page==Page.HELP) HelpScreen(openBackend,setupBackend,{navigate(model.pageBack)},setupFirst=model.gate!=Gate.READY,pcOnly=model.pcOnly,shizuku=model.shizuku)
                    else if(model.gate!=Gate.READY) Wizard(model,openBackend,begin,{navigate(Page.HELP)},copyDiagnostics,introMethod)
                    else when(model.page) {
                        Page.HOME -> homeState.SaveableStateProvider("home"){HomeScreen(model,wide,{navigate(Page.PICK)},{showRestoreMenu=true},select,openBackend,{navigate(Page.HISTORY)},hide,editHome,toggleHome,restoreSelected,wirelessExit,{if(openReapplyReview!=null)openReapplyReview() else showReapplyNeeded=true},recheck,openDeveloperOptions=openDeveloperOptions,dismissFirmwareNotice=dismissFirmwareNotice,openUpdate=requestPreview,skipUpdate=skipUpdate,dismissUpgrade=dismissUpgrade,settings={navigate(Page.SETTINGS)},pcStart=pcStart,watchRetry={backgroundWatchChanged(true)},openSecurity=openSecurity,reviewChecks=openReapplyReview!=null,sky=sky)}
                        Page.HISTORY -> HistoryScreen(model,hide,openBackend,historyViewChanged,select,refreshHistory)
                        Page.RESTORE -> RestoreScreen(model,toggleHome,restorePickAll,restoreSelected,openBackend)
                        Page.SHOW -> ShowScreen(model,showPick,showPickAll,showSelected)
                        Page.PICK -> PickerScreen(model,togglePick,addSelected,queryChanged,loadApps,openBackend,filterChanged,pickerViewChanged,toggleAll,sharedInspect,clearPick,scopeChange)
                        Page.DETAIL -> DetailScreen(model,hide,restore,openBackend,{navigate(model.detailBack)},excludeManagement,resumeManagement)
                        Page.REAPPLY -> ReapplyScreen(model,hideAll,openBackend,select)
                        Page.SETTINGS -> SettingsScreen(model,settingsScroll,notificationChanged,openBackend,refresh,{navigate(Page.HELP)},wirelessExit,managementChanged,removeManagementPermission,scopeChange,openShow,beforeUninstall,copyDiagnostics,autoReapplyChanged,backgroundWatchChanged,openDeveloperOptions,openBattery,updateCheckChanged,checkUpdateNow,requestPreview,pcStart,wifiSetup,watchAfterUsb,useShizuku,openExcluded,dismissUpgrade)
                        Page.EXCLUDED -> ExcludedScreen(model,{navigate(Page.SETTINGS)},select,resumeManagement)
                        Page.HELP -> Unit
                    }
                    } }
                    if(model.gate==Gate.READY)Column(Modifier.onSizeChanged{navHeight=it.height}){
                    HorizontalDivider(color=MaterialTheme.colorScheme.onSurface.copy(alpha=0.12f))
                    // Transparent so the bar follows the blue/system page background instead of floating as a gray block.
                    NavigationBar(containerColor=Color.Transparent,tonalElevation=0.dp) {
                        listOf(Page.HOME to "홈",Page.HISTORY to "기록",Page.SETTINGS to "설정").forEach{(page,label)->
                            NavigationBarItem(selected=model.page==page,onClick={navigate(page)},enabled=!model.busy||model.autoReapplying,icon={NavIcon(page)},label={Text(label,maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelMedium.let{st->val scale=LocalDensity.current.fontScale;if(scale>1.5f)st.copy(fontSize=st.fontSize*(1.5f/scale))else st})})
                        }
                    }
                    }
                }
                if(model.busy&&!model.scopePreview&&!model.autoReapplying) Surface(Modifier.fillMaxSize(),color=Color.Transparent) {
                    Box(Modifier.fillMaxSize().padding(24.dp),contentAlignment=Alignment.Center){
                    Surface(shape=RoundedCornerShape(24.dp),color=surface,contentColor=scheme.onSurface,modifier=Modifier.widthIn(max=560.dp)){
                    Column(Modifier.padding(24.dp).semantics { liveRegion=LiveRegionMode.Polite },horizontalAlignment=Alignment.CenterHorizontally) {
                        val p=model.progress
                        CircularProgressIndicator();Spacer(Modifier.height(24.dp))
                        Text(if(model.managementBusy)"관리 상태를 저장하고 있어요" else when(p?.phase){BatchPhase.CONNECTING->"연결을 준비하고 있어요";BatchPhase.CLOSING->"결과를 저장하고 연결을 마무리하고 있어요";else->if(model.operationHide)"적용하고 안전하게 확인하고 있어요" else if(model.operationShow)"숨김을 풀고 안전하게 확인하고 있어요" else "복원하고 안전하게 확인하고 있어요"},style=MaterialTheme.typography.titleMedium)
                        if(p!=null){Spacer(Modifier.height(20.dp));LinearProgressIndicator(progress={p.percent/100f},modifier=Modifier.fillMaxWidth());Spacer(Modifier.height(12.dp));Text(if(p.phase==BatchPhase.CLOSING)"${p.completed} / ${p.total}개 확인 · 마무리 중…" else "${p.completed} / ${p.total}개 확인 · ${p.percent}%",style=MaterialTheme.typography.titleLarge)}
                        if(!model.managementBusy){Spacer(Modifier.height(12.dp));Text("끝날 때까지 이 화면을 열어 두세요. 앱을 나가면 남은 앱은 바꾸지 않아요.",textAlign=androidx.compose.ui.text.style.TextAlign.Center,color=scheme.onSurfaceVariant)}
                        if(model.operationHide&&!model.managementBusy)Text("일부 앱은 Android가 파란 위치 표시를 다시 켤 수 있어요. 적용 직후에도 풀릴 수 있으니, 필요하면 홈에서 다시 적용해주세요.",Modifier.padding(top=12.dp),style=MaterialTheme.typography.bodySmall,color=scheme.onSurfaceVariant,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                    }
                    }
                    }
                }
                // Follows the system theme (Material's default is the inverse colour) and closes on a tap.
                val navPad=if(model.gate==Gate.READY)with(LocalDensity.current){(navHeight+actionHeight).toDp()} else 16.dp
                SnackbarHost(snackbars,modifier=Modifier.align(Alignment.BottomCenter).padding(start=16.dp,end=16.dp,top=16.dp,bottom=navPad)){data->
                    val shape=RoundedCornerShape(14.dp)
                    // The content form adds no outer padding of its own, so the border sits on the box itself.
                    Snackbar(modifier=Modifier.padding(12.dp).clip(shape).border(1.dp,MaterialTheme.colorScheme.outlineVariant,shape).clickable(onClickLabel=UiText.text(context,"닫기")){data.dismiss()},
                        shape=shape,containerColor=MaterialTheme.colorScheme.surfaceContainerHighest,contentColor=MaterialTheme.colorScheme.onSurface){Text(data.visuals.message,translate=false)}
                }
            }
        }
        if(showAutoBlocker&&!model.busy) PanelAlert(onDismissRequest={showAutoBlocker=false},title={Text(app.bluedotoff.adb.AutoBlocker.TITLE)},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(16.dp)){Text(app.bluedotoff.adb.AutoBlocker.MESSAGE);GuideCard(GuideSelection(GuideStep.AUTO_BLOCKER));GuideCard(GuideSelection(GuideStep.AUTO_BLOCKER_OFF))}},
            confirmButton={DialogAction(onClick={showAutoBlocker=false;openSecurity()}){Text("보안 설정 열기")}},dismissButton={DialogCancel(onClick={showAutoBlocker=false}){Text("닫기")}})
        if(preview!=null){
            val close = { requestedUpdate=null }
            UpdatePreview(model,preview,close){close();openUpdate(preview)}
        }
        if(preview==null&&model.notificationOffer&&model.gate==Gate.READY&&!model.busy&&!model.journalProblem) PanelAlert(onDismissRequest=dismissNotifications,title={Text("재적용 알림")},text={Text("휴대폰 재시작이나 등록 앱 업데이트로 숨김이 풀릴 수 있을 때 알려드려요. 광고나 상시 알림은 없어요. 알림 없이도 핵심 기능은 쓸 수 있어요.")},confirmButton={DialogAction(onClick=allowNotifications){Text("알림 허용")}},dismissButton={DialogCancel(onClick=dismissNotifications){Text("나중에")}})
        if(preview==null&&!model.journalProblem&&model.updateOffer&&!model.notificationOffer&&model.gate==Gate.READY&&!model.busy) UpdateOfferDialog(updateOfferAnswer)
        if(model.rejectedGroupList.isNotEmpty()&&model.bigGroups.isEmpty()&&!model.busy) PanelAlert(onDismissRequest=rejectedDismiss,title={Text("선택하지 않은 앱 묶음")},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("아래 묶음은 안전하게 함께 바꿀 수 있는지 확인하지 못해서 선택하지 않았어요. 다른 앱 선택에는 영향이 없어요.")
                model.rejectedGroupList.forEach{g->Column{
                    Text(if(g.size>1)"${g.label} 외 ${g.size-1}개 앱" else g.label,style=MaterialTheme.typography.titleSmall,translate=g.size>1)
                    Text(g.reason,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }}
            }},confirmButton={DialogAction(onClick=rejectedDismiss){Text("확인")}})
        if(model.bigGroups.isNotEmpty()&&!model.busy) PanelAlert(onDismissRequest=bigGroupsDismiss,title={Text("큰 앱 묶음을 함께 선택할까요?")},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("아래 묶음은 여러 앱이 위치 설정 하나를 함께 써요. 하나만 고를 수 없어서, 선택하면 묶음 전체가 함께 숨겨지고 함께 복원돼요.")
                model.bigGroups.forEach{g->Column{
                    Text("${g.label} 외 ${g.names.size-1}개 앱",style=MaterialTheme.typography.titleSmall)
                    if(g.system)Text("Android 시스템 앱 포함",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
                }}
            }},
            confirmButton={DialogAction(onClick=bigGroupsAccept){Text("함께 선택")}},dismissButton={DialogCancel(onClick=bigGroupsDismiss){Text("선택 안 함")}})
        model.sharedOffer?.let{offer->
            PanelAlert(onDismissRequest=sharedDismiss,title={Text("위치 설정을 함께 쓰는 앱")},text={
                Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
                    Text("아래 앱은 위치 표시 설정을 공유해요. 하나만 따로 바꿀 수 없고, 함께 숨기거나 함께 복원해요.")
                    if(offer.loading)CircularProgressIndicator()
                    offer.members.forEach{s->Surface(shape=RoundedCornerShape(12.dp),color=MaterialTheme.colorScheme.surfaceContainerHigh){Column(Modifier.fillMaxWidth().padding(12.dp)){Text(s.label,translate=false,style=MaterialTheme.typography.titleSmall);Text(s.identity.packageName,translate=false,style=MaterialTheme.typography.bodySmall)}}}
                    if(offer.error.isNotBlank())Text(UiText.error(offer.error),color=MaterialTheme.colorScheme.error)
                    if(!offer.loading&&offer.error.isBlank())Text("앱의 위치 권한은 그대로예요. 묶음 전체의 원래 표시 상태를 저장하고, 구성원이 바뀌면 더 이상 바꾸지 않아요.",style=MaterialTheme.typography.bodySmall)
                }
            },confirmButton={if(!offer.loading&&offer.error.isBlank())DialogAction(onClick=sharedAccept){Text(if(!offer.hide)"함께 복원" else if(offer.direct)"함께 재적용" else "묶음 전체 선택")}},dismissButton={DialogCancel(onClick=sharedDismiss){Text("취소")}})
        }
        if(model.reapplyReview!=null&&model.page==Page.HOME&&!model.busy)HomeReapplySheet(model.reapplyReview,closeReapplyReview,{openReapplyReview?.invoke()},confirmReapplyReview)
        if(showSkipped&&model.otherCheckCount>0)CheckNeededDialog(model,{showSkipped=false}){pkg->showSkipped=false;select(pkg)}
        if(showReapplyNeeded&&model.gate==Gate.READY&&!model.busy&&model.reapplyCount>0) ReapplyNeededDialog(model,{showReapplyNeeded=false},{packages->showReapplyNeeded=false;reapplyNeeded(packages)},{showReapplyNeeded=false;openBackend()})
        if(showRestoreMenu) PanelAlert(onDismissRequest={showRestoreMenu=false},title={Text("앱 복원")},
            text={Text("숨긴 앱을 원래 표시 상태로 되돌려요. 위치 권한과 사용 기록은 그대로예요. 앱을 지우기 전에는 모두 복원해 주세요.")},
            confirmButton={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                DialogAction(onClick={showRestoreMenu=false;editHome()}){Text("골라서 복원")}
                OutlinedButton(onClick={showRestoreMenu=false;if(model.canOperate)showRestoreAll=true else openBackend()},modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),shape=RoundedCornerShape(BlueDotAppearance.BUTTON_RADIUS.dp)){Text(if(model.canOperate)"모두 복원" else "연결 후 모두 복원")}
            }},
            dismissButton={DialogCancel(onClick={showRestoreMenu=false}){Text("취소")}})
        if(model.showUninstallReadError&&!model.busy)UninstallJournalAlert(uninstallDismiss)
        else model.uninstallCheck?.takeIf{!model.busy}?.let{result->
            val left=maxOf(result,model.outstandingBeforeUninstall)
            if(model.journalProblem)UninstallJournalAlert(uninstallDismiss)
            else if(model.excludedBeforeUninstall>0)UninstallExclusionAlert(model,uninstallDismiss,openExcluded)
            else PanelAlert(onDismissRequest=uninstallDismiss,title={Text("앱 삭제 전 복원")},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(if(left==0&&!model.usbDebugging&&!model.connected)"숨긴 앱을 모두 원래 상태로 되돌렸고, USB 디버깅과 무선 디버깅도 꺼져 있어요. 이제 bluedotOFF를 삭제해도 돼요. 앱을 삭제하면 권한과 연결 정보도 함께 지워져요."
                else if(left==0&&model.shizuku)"숨긴 앱을 모두 원래 상태로 되돌렸어요. 이제 bluedotOFF를 삭제해도 돼요. 앱을 삭제하면 권한과 연결 정보도 함께 지워져요. USB 디버깅과 무선 디버깅은 Shizuku가 쓸 수 있어서 그대로 뒀어요."
                else if(left==0)"숨긴 앱을 모두 원래 상태로 되돌렸어요. 이제 bluedotOFF를 삭제해도 돼요. 앱을 삭제하면 권한과 연결 정보도 함께 지워져요. USB 디버깅이나 무선 디버깅이 켜져 있다면 개발자 옵션에서 꺼주세요." else "${left}개 앱을 지금 복원하지 못했어요. 홈의 ‘등록한 앱’에서 상태를 확인한 뒤 다시 눌러주세요. 이 앱들이 남아 있는 동안에는 bluedotOFF를 삭제하지 마세요.")
                if(left>0&&!model.backgroundWatch&&!model.autoManagement)
                    Text("감시와 무선 디버깅 자동 관리가 꺼져 있어요. 계속 사용하려면 설정에서 필요한 기능을 다시 켜 주세요.")
            }},
            confirmButton={if(left==0)DialogAction(onClick={uninstallDismiss();openAppInfo()}){Text("앱 정보 열기")} else DialogAction(onClick=uninstallDismiss){Text("확인")}},
            dismissButton={if(left==0)DialogCancel(onClick=uninstallDismiss){Text("닫기")}})}
        if(showRestoreAll){
            val cancel={showRestoreAll=false}
            val count=model.managedRestoreCount
            when{
                model.journalProblem->UninstallJournalAlert(cancel)
                count==0->PanelAlert(onDismissRequest=cancel,title={Text("앱 복원")},
                    text={Text("복원할 수 있는 앱이 없어요. 홈의 ‘등록한 앱’에서 상태를 확인해 주세요.")},
                    confirmButton={DialogAction(onClick=cancel){Text("확인")}})
                else->RestoreAllDialog(count,cancel,{showRestoreAll=false;restoreAll()},model.excludedBeforeUninstall)
            }
        }
    }
}

@Composable private fun Wizard(m:UiModel,open:()->Unit,begin:()->Unit,help:()->Unit,diagnostics:()->Unit={},introMethod:(String)->Unit) {
    var more by rememberSaveable { mutableStateOf(false) }
    var demoHidden by rememberSaveable { mutableStateOf(false) }
    val step=if(m.gate==Gate.CHECKING)3 else 1
    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.TopCenter) {
    Column(Modifier.widthIn(max=BlueDotAppearance.SETUP_WIDTH.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top=24.dp,bottom=48.dp),verticalArrangement=Arrangement.spacedBy(BlueDotAppearance.SECTION_GAP.dp)) {
        if(m.gate==Gate.WELCOME)Text("연결 → 앱 선택 → 숨기기",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
        else Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text(homeText(if(step==3)"앱 선택" else "기기 연결")+"   $step / 3",translate=false,color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth().height(6.dp),horizontalArrangement=Arrangement.spacedBy(3.dp)){
                repeat(3){i->Box(Modifier.weight(1f).fillMaxHeight().background(when{i+1==step->BlueDotAppearance.dotBlue;i+1<step->MaterialTheme.colorScheme.primary;else->MaterialTheme.colorScheme.outlineVariant},RoundedCornerShape(2.dp)))}
            }
        }
        Text(when(m.gate){Gate.WELCOME->"믿는 앱의\n파란 점만 숨겨요";Gate.UNSUPPORTED->"이 기기는 지원하지 않아요";Gate.NOT_RUNNING->"연결을 확인해 주세요";Gate.CHECKING->when{m.watchStarting->"백그라운드 감시를 다시 켜고 있어요";m.checkingRegistered->"등록한 앱의 상태를 확인하고 있어요";else->"기기를 확인하고 있어요"};else->"기기를 확인하고 있어요"},style=MaterialTheme.typography.headlineMedium.copy(lineBreak=androidx.compose.ui.text.style.LineBreak.Heading))
        ActionLabel(when(m.gate){Gate.WELCOME->"위치 권한은 그대로예요. 숨기면 위치 사용을 알아차리기 어려워요.";Gate.UNSUPPORTED->"Samsung One UI 9 이상, Android 17 이상 기기에서 쓸 수 있어요. 지원하지 않는 기기에서는 아무것도 바꾸지 않아요.";Gate.NOT_RUNNING->if(m.shizuku||m.pcOnly)m.compatibility else "연결 설정에서 무선 디버깅을 켜고 기기를 연결해 주세요. 돌아오면 자동으로 확인해요.";Gate.CHECKING->when{m.watchStarting->"감시가 켜지면 앱 상태를 한 번 확인해요.";m.checkingRegistered->"앱 목록은 그대로 사용하고, 등록한 앱의 현재 상태만 확인해요. 설정은 변경하지 않아요.";else->"기기와 앱 상태를 확인만 해요. 아무것도 바꾸지 않아요."};else->"기기와 앱 상태를 확인만 해요. 아무것도 바꾸지 않아요."},style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(m.gate==Gate.CHECKING){
            val scan=m.scanProgress
            if(scan==null)CircularProgressIndicator()
            else{
                LinearProgressIndicator(progress={if(scan.finishing)1f else scan.percent/100f},modifier=Modifier.fillMaxWidth())
                Text(if(scan.finishing)"${scan.total}개 앱 확인 완료 · 마무리 중…" else "${scan.completed} / ${scan.total}개 앱 확인 · ${scan.percent}%",style=MaterialTheme.typography.titleMedium)
                if(scan.finishing)Text("앱 확인을 마쳤어요. 기록과 연결 종료를 확인하고 있어요.",style=MaterialTheme.typography.bodySmall)
            }
        }
        when(m.gate){
            Gate.WELCOME->{
                Surface(shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.surfaceContainer){
                    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=12.dp)){
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Text("예시 · 날씨 앱이 위치 사용 중",Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                            if(!demoHidden)Box(Modifier.size(14.dp).background(DotBlue,CircleShape))
                        }
                        Row(Modifier.fillMaxWidth().toggleable(value=demoHidden,role=androidx.compose.ui.semantics.Role.Switch,onValueChange={demoHidden=it}),verticalAlignment=Alignment.CenterVertically){
                            Text("파란 점 숨겨 보기",Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                            Switch(checked=demoHidden,onCheckedChange=null)
                        }
                    }
                }
                ActionLabel("다시 시작하거나 업데이트한 뒤에는 파란 점이 잠시 보일 수 있어요.",style=MaterialTheme.typography.bodyMedium.copy(lineBreak=androidx.compose.ui.text.style.LineBreak.Paragraph))
                Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                    ActionLabel("내가 요청한 연결만 허용하세요. 휴대폰 설정을 바꿀 수 있는 권한이에요.",style=MaterialTheme.typography.bodyMedium.copy(lineBreak=androidx.compose.ui.text.style.LineBreak.Paragraph),color=MaterialTheme.colorScheme.onSurfaceVariant)
                    Primary("Wi-Fi로 시작하기",begin)
                    TextButton(onClick={more=!more},modifier=Modifier.fillMaxWidth()){
                        Text(if(more)"다른 연결 방법 접기" else "다른 연결 방법")
                    }
                    if(more){
                        if(m.shizukuInstalled)Secondary("Shizuku로 연결",{introMethod("shizuku")})
                        Secondary("USB 케이블로 PC와 연결",{introMethod("pc")})
                        Text("PC로 시작하면 휴대폰을 다시 켤 때 PC가 또 필요해요.",style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Gate.NOT_RUNNING->Primary("연결 설정 열기",open)
            else->Unit
        }
        Column{
            if(m.gate==Gate.WELCOME)FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){TextButton(onClick=help){Text("설정 도움말")};LanguageLink()}
            else TextButton(onClick=help){Text("설정 도움말")}
            // Settings is out of reach before a connection: an unsupported or unconnected device can still report itself.
            if(m.gate==Gate.UNSUPPORTED||m.gate==Gate.NOT_RUNNING)TextButton(onClick=diagnostics){Text("진단 정보 복사 및 보내기")}
        }
    }
    }
}

@Composable private fun UpdateSummary(m:UiModel, alreadyShowsOff:Boolean=false) {
    if(m.journalProblem){
        Text("복원 기록을 확인하지 못했어요",color=MaterialTheme.colorScheme.error)
        return
    }
    val count=m.visibleEntries.count{it.enabled}
    Text("등록한 앱 · ${count}개",style=MaterialTheme.typography.bodyMedium)
    if(m.backgroundWatch||!alreadyShowsOff)Text(if(m.backgroundWatch)"감시 설정 · 켜짐" else "감시 설정 · 꺼짐",style=MaterialTheme.typography.bodyMedium)
    Text(if(m.autoReapply)"앱을 열 때 자동 재적용 · 켜짐" else "앱을 열 때 자동 재적용 · 꺼짐",style=MaterialTheme.typography.bodyMedium)
}
@Composable internal fun UpdatePreview(m:UiModel,tag:String,close:()->Unit,proceed:()->Unit){
    PanelAlert(onDismissRequest=close,title={Text("업데이트 전에 확인해 주세요")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("bluedotOFF $tag",style=MaterialTheme.typography.titleMedium,translate=false)
            Text("기존 앱을 삭제하지 말고 그 위에 새 버전을 설치하세요.")
            UpdateSummary(m)
            Text("앱이나 데이터를 지우지 마세요. 원래 설정으로 되돌릴 기록도 사라져요.",color=MaterialTheme.colorScheme.error)
            Text("이전 버전에서는 새 기록을 읽지 못할 수 있어요.",style=MaterialTheme.typography.bodySmall)
            Text("다시 시작하거나 업데이트한 뒤에는 파란 점이 잠시 보일 수 있어요.",style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={DialogAction(onClick=proceed){Text("GitHub에서 보기")}},
      dismissButton={DialogCancel(onClick=close){Text("나중에")}})
}
internal fun UiModel.showUpgrade(o:HomeOverview,width:Int,height:Int,fontScale:Float,shown:Boolean=false):Boolean =
    afterUpdate && width>=340 && height>=520 && (fontScale<1.75f || width>=480) &&
        gate==Gate.READY && !journalProblem && !firmwareNotice && !lastCheckFailed &&
        !readRetryInterrupted && !scopePending && !scopePreview && !pairingExpired && !busy &&
        (!o.refreshing || shown && rechecking && !autoReapplying) && !o.retrying &&
        o.direct.isEmpty() && o.manual==0 && reapplyReview==null &&
        !blockerReminder && !watchStarting && (!backgroundWatch || watchRunning) &&
        updateCard==null && compatibility!=SetupFlow.OS_CHANGED &&
        !app.bluedotoff.adb.AutoBlocker.isGuide(compatibility)

@Composable internal fun UpgradeSummary(m:UiModel,updated:Boolean,done:()->Unit){
    val c=MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=24.dp,vertical=16.dp),
        verticalArrangement=Arrangement.spacedBy(14.dp)){
        Text("bluedotOFF v${BuildConfig.VERSION_NAME}",style=MaterialTheme.typography.titleSmall,color=c.primary,translate=false)
        Text(if(updated)"앱 업데이트 완료" else "설정 요약",Modifier.semantics{heading()},
            style=MaterialTheme.typography.headlineSmall.copy(lineBreak=LineBreak.Heading))
        if(m.journalProblem)Text("복원 기록을 확인하지 못했어요",color=c.error)
        else{
            val count=m.visibleEntries.count{it.enabled}
            if(updated && count>0)Text("기존 설정을 불러왔어요.",style=MaterialTheme.typography.bodyMedium)
            HorizontalDivider()
            @Composable fun Setting(label:String,value:String){
                Row(Modifier.fillMaxWidth().semantics(mergeDescendants=true){},
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)){
                    ActionLabel(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium.copy(lineBreak=LineBreak.Heading),color=c.onSurfaceVariant)
                    Text(value,style=MaterialTheme.typography.titleSmall)
                }
            }
            Setting("등록한 앱","${count}개")
            Setting("앱을 열 때 자동 재적용",if(m.autoReapply)"켜짐" else "꺼짐")
            Setting("백그라운드 감시",if(m.backgroundWatch)"켜짐" else "꺼짐")
        }
        if(m.backgroundWatch&&!m.watchRunning&&!m.journalProblem){
            Text(if(m.watchStarting)"감시를 연결하고 있어요. 잠시 파란 점이 보일 수 있어요."
                else "백그라운드 감시 연결을 확인하지 못했어요",
                style=MaterialTheme.typography.bodyMedium,color=c.onSurfaceVariant)
        }
        Button(onClick=done,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){
            Text(if(updated)"확인했어요" else "닫기")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun SettingsSummarySheet(m:UiModel,updated:Boolean,close:()->Unit,done:()->Unit){
    ModalBottomSheet(onDismissRequest=close,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        UpgradeSummary(m,updated,done)
    }
}

// Keep short Korean words (including count + unit) intact without changing
// the accessible name, copy in other languages or the user's font scale.
@Composable private fun ActionLabel(label:String,modifier:Modifier=Modifier,style:androidx.compose.ui.text.TextStyle,
                                    textAlign:androidx.compose.ui.text.style.TextAlign?=null,color:Color=Color.Unspecified){
    val plain=homeText(label)
    val shown=plain.replace(Regex("(?<=[가-힣0-9])(?=[가-힣])"),"\u2060")
    val accessible=if(plain==shown)modifier else modifier.semantics {
        text=androidx.compose.ui.text.AnnotatedString(plain)
    }
    androidx.compose.material3.Text(shown,accessible,style=style,textAlign=textAlign,color=color)
}

@Composable private fun UpdateRow(open:()->Unit,dismiss:()->Unit){
    val c=MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp),color=c.surfaceContainer){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f).clickable(role=androidx.compose.ui.semantics.Role.Button,onClick=open)
                .padding(start=16.dp,top=12.dp,bottom=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Text(homeText("앱 업데이트 완료")+" · v${BuildConfig.VERSION_NAME}",
                    style=MaterialTheme.typography.titleSmall.copy(lineBreak=LineBreak.Heading),translate=false)
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("설정 요약 보기",Modifier.weight(1f,fill=false),style=MaterialTheme.typography.labelLarge,color=c.primary)
                    Text("  ›",Modifier.clearAndSetSemantics{},translate=false,color=c.primary)
                }
            }
            IconButton(onClick=dismiss,modifier=Modifier.size(48.dp)){
                Icon(androidx.compose.material.icons.Icons.Default.Close,homeText("업데이트 안내 닫기"),
                    modifier=Modifier.size(20.dp),tint=c.onSurfaceVariant)
            }
        }
    }
}


@Composable private fun HomeScreen(m:UiModel,wide:Boolean,add:()->Unit,restoreMenu:()->Unit,select:(String)->Unit,open:()->Unit,history:()->Unit,hide:(String)->Unit,edit:()->Unit,toggle:(String)->Unit,restoreSelected:()->Unit,wirelessExit:()->Unit,showNeeded:()->Unit,recheck:()->Unit={},openDeveloperOptions:()->Unit={},dismissFirmwareNotice:()->Unit={},openUpdate:(String)->Unit={},skipUpdate:(String)->Unit={},pcStart:()->Unit={},watchRetry:()->Unit={},openSecurity:()->Unit={},reviewChecks:Boolean=false,dismissUpgrade:()->Unit={},settings:()->Unit={},sky:SeaLight?=null) {
    val overview=remember(m){HomeOverview(m)}
    val config=androidx.compose.ui.platform.LocalConfiguration.current
    var rowShown by remember(m.afterUpdate){mutableStateOf(false)}
    val showUpgrade=m.showUpgrade(overview,config.screenWidthDp,config.screenHeightDp,LocalDensity.current.fontScale,rowShown)
    SideEffect {rowShown=showUpgrade}
    var summaryOpen by rememberSaveable { mutableStateOf(false) }
    if(summaryOpen && m.afterUpdate) SettingsSummarySheet(m,true,{summaryOpen=false}){
        summaryOpen=false
        dismissUpgrade()
    }

    val style=LocalAppearance.current?.style ?: HomeStyle.CLASSIC
    val modern=style!=HomeStyle.CLASSIC
    val firstChoice=LocalAppearance.current?.firstChoice==true
    val offerFirst=firstChoice && !m.journalProblem && !m.busy && !overview.refreshing && !overview.retrying &&
        !m.pairingExpired && !m.readRetryInterrupted && !m.lastCheckFailed && !m.firmwareNotice &&
        !(m.backgroundWatch&&!m.watchRunning) && (m.connected||m.automaticReady) &&
        overview.direct.isEmpty() && overview.manual==0 && m.reapplyReview==null
    val context=LocalContext.current
    val watchPrefs=remember(context){context.getSharedPreferences("ui-state",0)}
    var watchUnconfirmed by remember(context,m.watchDebuggingReady){mutableStateOf(WatchNotification.awaitingContact(context,m.watchDebuggingReady))}
    var watchNoticeBlocked by remember(context){mutableStateOf(WatchNotification.noticeWasBlockedForCurrentStop(context))}
    DisposableEffect(watchPrefs,m.watchDebuggingReady){
        val listener=android.content.SharedPreferences.OnSharedPreferenceChangeListener{_,key->
            if(key=="watchStopNotified"||key=="watchRunning")watchUnconfirmed=WatchNotification.awaitingContact(context,m.watchDebuggingReady)
            if(key==null||key.startsWith("watchStop")||key=="watchRunning")watchNoticeBlocked=WatchNotification.noticeWasBlockedForCurrentStop(context)
        }
        watchPrefs.registerOnSharedPreferenceChangeListener(listener)
        watchUnconfirmed=WatchNotification.awaitingContact(context,m.watchDebuggingReady)
        watchNoticeBlocked=WatchNotification.noticeWasBlockedForCurrentStop(context)
        onDispose{watchPrefs.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    var showCheck by rememberSaveable{mutableStateOf(false)}
    var watchInfo by rememberSaveable{mutableStateOf(false)}
    if(watchInfo&&(!m.watchRunning||!m.backgroundWatch||m.journalProblem))SideEffect{watchInfo=false}
    if(showCheck&&overview.direct.isEmpty())SideEffect{showCheck=false}
    if(watchInfo&&m.watchRunning&&m.backgroundWatch&&!m.journalProblem){
        PanelAlert(onDismissRequest={watchInfo=false},title={Text("백그라운드 감시")},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text("감시가 연결됐어요.")
                Text(UiText.text(context,"연결 방식")+" · "+when{m.shizuku->"Shizuku";m.pcOnly->"PC";else->"Wi-Fi"},translate=false)
                if(overview.waiting>0)Text("앱 ${overview.waiting}개 자동 확인 중")
                Text("잠긴 앱과 관리에서 제외한 앱은 자동으로 바꾸지 않아요.")
            }
        },confirmButton={DialogAction(onClick={watchInfo=false}){Text("확인")}},
        dismissButton={DialogCancel(onClick={watchInfo=false;settings()}){Text("설정")}})
    }
    if(showCheck&&overview.direct.isNotEmpty())CheckNeededDialog(m,{showCheck=false},overview.direct,
        review=if(reviewChecks&&!overview.refreshing&&!m.busy&&m.otherCheckCount>0)({showCheck=false;showNeeded()}) else null
    ){pkg->showCheck=false;select(pkg)}
    val attention=overview.manual>0||overview.direct.isNotEmpty()
    val watchTime=style==HomeStyle.CAT && !wide && m.backgroundWatch && m.watchRunning &&
        overview.total>0 && m.lastCheckedAt>0 && !m.lastCheckFailed && !m.rechecking && !m.busy && LocalDensity.current.fontScale<=1.12f &&
        androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp>=366
    /** The whole card opens History; "숨기기" is its own button and only hides (owner + Codex 2026-10-22). The saved
     *  card has the same rows as the live one, so the card keeps its size when the check finishes. */
    @Composable fun RecentPanel(label:String,time:Long?,saved:Boolean,hideApp:(()->Unit)?,pkg:String?=null) {
        val ctx=LocalContext.current;val muted=MaterialTheme.colorScheme.onSurfaceVariant
        Surface(onClick=history,shape=RoundedCornerShape(18.dp),
            color=if(modern)Color.Transparent else MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(if(modern)10.dp else 16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                // The link moves below the title when both don't fit: squeezed beside it, German split
                // "Standortnutzu-ng" mid-word on the Fold7 cover screen (owner 2026-10-28).
                FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    Text("최근 위치 사용 앱",Modifier.align(Alignment.CenterVertically).padding(end=12.dp),style=MaterialTheme.typography.labelLarge,color=muted)
                    Row(Modifier.align(Alignment.CenterVertically)){
                        Text("기록 보기",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                        Text(" ›",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary,translate=false)
                    }
                }
                Row(Modifier.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    if(modern&&pkg!=null)AppIcon(pkg,label,32)
                    Column(Modifier.weight(1f)){
                        Text(label,style=MaterialTheme.typography.titleMedium,translate=false)
                        Text(UiText.text(ctx,accessAge(time))+if(saved)" · "+UiText.text(ctx,"마지막 확인 기준") else "",style=MaterialTheme.typography.bodyMedium,color=muted,translate=false)
                    }
                    hideApp?.let{Secondary("숨기기",it,enabled=m.canOperate&&!m.busy,fill=false)}
                }
            }
        }
    }
    // Keep the current History policy. Only show real, available entries, never pad with samples.
    @Composable fun IllustratedRecent(apps:List<DiscoveredApp>){
        val cat=style==HomeStyle.CAT
        val first=apps.firstOrNull() ?: return
        val canHide=m.canActFromHistory(first) && m.entries.none{it.enabled &&
            it.identity.packageName==first.packageName && it.state==TargetState.APPLIED && it.settlingVerified}
        val colors=MaterialTheme.colorScheme
        val muted=colors.onSurfaceVariant
        val title=homeText("최근 위치 사용 앱")
        val open=homeText("기록 보기")
        val short=!cat && !canHide && first.label.length<=7 && title.length<=10 &&
            LocalDensity.current.fontScale<=1.1f && androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp>=370
        val link=Modifier.clip(RoundedCornerShape(12.dp)).clickable(
            role=androidx.compose.ui.semantics.Role.Button,onClickLabel=open,onClick=history)
        Column(Modifier.fillMaxWidth().then(if(canHide)Modifier else link)
            .padding(vertical=if(cat)4.dp else 0.dp)){
            if(!short)FlowRow(Modifier.fillMaxWidth().then(if(canHide)link.heightIn(min=48.dp) else Modifier.heightIn(min=39.dp)),
                horizontalArrangement=Arrangement.SpaceBetween){
                Text(title,Modifier.align(Alignment.CenterVertically).padding(end=10.dp),
                    style=MaterialTheme.typography.titleMedium.copy(fontWeight=androidx.compose.ui.text.font.FontWeight.Bold),
                    translate=false)
                Row(Modifier.align(Alignment.CenterVertically)){
                    Text(open,color=muted,style=MaterialTheme.typography.labelLarge,translate=false)
                    Text("  ›",Modifier.clearAndSetSemantics{},color=muted,translate=false)
                }
            }
            apps.forEachIndexed { index,app ->
                val age=homeText(accessAge(app.access.latest))
                Row(Modifier.fillMaxWidth().heightIn(min=if(short)54.dp else if(canHide)48.dp else 42.dp).padding(vertical=3.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    if(short){
                        androidx.compose.foundation.Canvas(Modifier.size(20.dp)){
                            val u=size.width/20f
                            val pin=androidx.compose.ui.graphics.Path().apply{
                                moveTo(10*u,18*u)
                                cubicTo(7*u,15*u,3.9f*u,12*u,3.9f*u,8*u)
                                cubicTo(3.9f*u,0f,16.1f*u,0f,16.1f*u,8*u)
                                cubicTo(16.1f*u,12*u,13*u,15*u,10*u,18*u); close()
                            }
                            drawPath(pin,muted,style=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u))
                            drawCircle(muted,2.1f*u,androidx.compose.ui.geometry.Offset(10*u,8*u))
                        }
                        Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall,translate=false)
                    }
                    if(short)AppIcon(app.packageName,app.label,25)
                    if(short){
                        Text("${app.label} · $age",Modifier.weight(.95f),
                            textAlign=androidx.compose.ui.text.style.TextAlign.End,
                            color=muted,style=MaterialTheme.typography.bodyMedium,translate=false)
                        Text("›",Modifier.clearAndSetSemantics{},color=muted,translate=false)
                    } else {
                        Row(Modifier.weight(1f).then(if(canHide)link.heightIn(min=48.dp) else Modifier),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                            AppIcon(app.packageName,app.label,32)
                            Column(Modifier.weight(1f)){
                                Text(app.label,style=MaterialTheme.typography.titleSmall,translate=false)
                                if(index==0&&canHide) Text(age,color=muted,style=MaterialTheme.typography.bodySmall,translate=false)
                            }
                            if(index!=0||!canHide)Text(age,color=muted,style=MaterialTheme.typography.bodyMedium,translate=false)
                        }
                        if(index==0&&canHide)Secondary("숨기기",{hide(app.packageName)},enabled=m.canOperate&&!m.busy,fill=false)
                    }
                }
            }
        }
    }
    @Composable fun RecentCard() {
        if(style==HomeStyle.CAT||style==HomeStyle.SEA){
            val apps=remember(m,style){m.appHistory.take(if(style==HomeStyle.CAT)3 else 1)}
            if(apps.isNotEmpty()){
                IllustratedRecent(apps)
                return
            }
        }
        // Before this run has read the location history, or when reading it failed: the last card seen, display only.
        if(m.recentHistoryApp==null&&!(m.historyAvailable&&m.discovered.isNotEmpty()))m.savedRecent?.let{a->RecentPanel(a.label,a.time,true,null)}
        m.recentHistoryApp?.let{a->
            val canHide=m.canActFromHistory(a)&&m.entries.none{it.enabled&&it.identity.packageName==a.packageName&&it.state==TargetState.APPLIED&&it.settlingVerified}
            RecentPanel(a.label,a.access.latest,false,if(canHide)({hide(a.packageName)}) else null,a.packageName)
        }
    }
    @Composable fun AttentionRow(label:String,action:String,onClick:()->Unit) {
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clip(RoundedCornerShape(12.dp)).clickable(role=androidx.compose.ui.semantics.Role.Button,onClick=onClick).padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.onSurface)
            Text(action,Modifier.padding(start=12.dp),style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.primary)
            Text(" ›",style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.primary)
        }
    }
    @Composable fun Hero(viewport:androidx.compose.ui.unit.Dp?=null) {
        Column(Modifier.padding(top=if(modern)0.dp else 10.dp,bottom=if(!modern)20.dp else if(style==HomeStyle.STATUS)8.dp else 0.dp),verticalArrangement=Arrangement.spacedBy(if(modern)11.dp else 18.dp)) {
            if(m.journalProblem){
                Surface(shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.errorContainer,contentColor=MaterialTheme.colorScheme.onErrorContainer){
                    Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                        Text(overview.headline,style=MaterialTheme.typography.titleLarge)
                        Text("등록한 앱 수와 숨김 상태를 알 수 없어 변경을 멈췄어요.")
                        Text("앱이나 데이터를 지우지 마세요. 원래 설정으로 되돌릴 기록도 사라져요.",style=MaterialTheme.typography.bodyMedium)
                        Primary("기록 다시 확인",recheck,enabled=!m.busy&&!m.rechecking)
                        TextButton(onClick=settings){Text("설정에서 진단 정보 보기")}
                    }
                }
                return
            }
            if(!m.busy)PendingWorkLink(m,select)
            if(m.firmwareNotice)Surface(shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.tertiaryContainer,contentColor=MaterialTheme.colorScheme.onTertiaryContainer,border=BorderStroke(1.dp,MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha=0.18f))){
                Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text("확인되지 않은 시스템 안내",style=MaterialTheme.typography.titleMedium)
                    Text("휴대폰 업데이트나 기종 차이로, 개발자가 확인한 시스템과 일부가 달라요. bluedotOFF는 계속 쓸 수 있지만, 이 휴대폰에서 파란 위치 표시가 사라지는지는 아직 확인되지 않았어요. 적용 후에도 파란 점이 보이면 GitHub에 알려주세요. 위치 권한과 사용 기록은 그대로이고, 언제든 원래 상태로 복원할 수 있어요.",style=MaterialTheme.typography.bodyMedium)
                    TextButton(onClick=dismissFirmwareNotice){Text("확인했어요")}
                }
            }
            m.updateCard?.let{tag->Surface(shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.secondaryContainer,contentColor=MaterialTheme.colorScheme.onSecondaryContainer){
                Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text("새 버전 받기",style=MaterialTheme.typography.titleMedium)
                    Text("bluedotOFF ${tag}이 나왔어요. GitHub 출시 페이지에서 받을 수 있어요.",style=MaterialTheme.typography.bodyMedium)
                    FlowRow{TextButton(onClick={openUpdate(tag)}){Text("출시 페이지 열기")};TextButton(onClick={skipUpdate(tag)}){Text("이 버전 건너뛰기")}}
                }
            }}
            // After a phone update the structure check can fail: that is not a connection problem, so no "연결 준비" here.
            val osChanged=m.compatibility==SetupFlow.OS_CHANGED
            val refused=m.compatibility==app.bluedotoff.adb.AutoBlocker.MESSAGE
            val connectionGuide=app.bluedotoff.adb.AutoBlocker.isGuide(m.compatibility)&&m.wifiConnected&&!m.connected
            val showConnection=osChanged || (!m.connected && (!m.automaticReady || connectionGuide))
            // Ordinary setup help belongs with the last known result. Keep explicit refusals and
            // incompatible-system warnings prominent on every theme.
            val inlineConnection=showConnection && !osChanged && !refused
            val illustratedGuide=inlineConnection && (style==HomeStyle.CAT || style==HomeStyle.SEA)
            // Fitting the actions must not depend on whether last time's result was successful.
            val offlineArt=illustratedGuide && style==HomeStyle.SEA && !connectionGuide && m.canShowLastSea(overview)
            val compactGuide=illustratedGuide && viewport!=null && LocalDensity.current.fontScale>=1.25f
            if(showConnection && !inlineConnection)Surface(shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.tertiaryContainer,contentColor=MaterialTheme.colorScheme.onTertiaryContainer,border=BorderStroke(1.dp,MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha=0.18f))){
                Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text(if(osChanged)"휴대폰 업데이트로 내부 구조가 바뀌었어요" else if(refused)app.bluedotoff.adb.AutoBlocker.TITLE else "설정을 변경하려면 연결이 필요해요",style=MaterialTheme.typography.titleMedium)
                    Text(m.compatibility,style=MaterialTheme.typography.bodyMedium)
                    if(connectionGuide)FlowRow{
                        val actions=listOf("연결 준비" to open,"보안 설정 열기" to openSecurity)
                        (if(refused)actions.asReversed() else actions).forEach{(label,action)->
                            TextButton(onClick=action,enabled=!m.busy&&!m.rechecking){Text(label)}
                        }
                    }else if(!osChanged)TextButton(onClick=open){Text("연결 준비")}
                }
            }
            // The key step failed: Android may have dropped the pairing (7 days after it was made, Fold7 2026-10-29), but a short
            // network drop fails the same step (GPT rc11 review), so it says try again first, then pair once more.
            if(m.pairingExpired&&m.gate==Gate.READY)Surface(shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.secondaryContainer,contentColor=MaterialTheme.colorScheme.onSecondaryContainer){
                Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text("저장된 페어링으로 연결하지 못했어요",style=MaterialTheme.typography.titleMedium)
                    Text("Android가 오래된 페어링을 지웠거나 연결이 잠깐 끊겼을 수 있어요. 잠시 뒤 다시 시도해도 같으면 한 번만 다시 페어링해 주세요.",style=MaterialTheme.typography.bodyMedium)
                    // Its own retry: the ⟳ on the check line is missing with no registered apps and off without automatic
                    // management (GPT rc12 review). A retry that cannot connect at all (e.g. wireless debugging off) shows that advice instead.
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        TextButton(onClick=recheck,enabled=!m.busy&&!m.rechecking){Text("다시 시도")}
                        TextButton(onClick=open){Text("다시 페어링")}
                    }
                }
            }
            // Background watch is chosen but not running: say why and what brings it back (USB debugging first).
            // Not while it is being started again (opening the app restarts it), nor when the pairing expired (said above).
            if(m.backgroundWatch&&!m.watchRunning&&!m.pairingExpired&&!(m.watchStarting&&m.watchDebuggingReady)&&m.gate==Gate.READY)Surface(shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.secondaryContainer,contentColor=MaterialTheme.colorScheme.onSecondaryContainer){
                Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text(if(watchUnconfirmed)"백그라운드 감시 연결을 확인하지 못했어요" else "백그라운드 감시가 멈춰 있어요",style=MaterialTheme.typography.titleMedium)
                    if(!watchUnconfirmed&&watchNoticeBlocked)Text("감시가 멈췄을 때 알림을 보내지 못했어요.",style=MaterialTheme.typography.bodyMedium)
                    // Already open on Wi-Fi: "open bluedotOFF on Wi-Fi" is done, so offer the start itself (owner 2026-10-29).
                    // Shizuku mode: what Shizuku needs comes first; there is no Wi-Fi way (owner 2026-11-29).
                    val retry=m.watchDebuggingReady&&if(m.shizuku)m.shizukuIssue.isEmpty() else m.wifiConnected&&!m.pcOnly
                    if(!watchUnconfirmed)Text(when{retry->"감시를 다시 켜지 못했어요.";m.shizuku&&m.watchDebuggingReady->m.shizukuIssue;m.shizuku->"Shizuku와 USB 디버깅 또는 무선 디버깅 중 하나를 켜고 bluedotOFF를 열어주세요. 조건이 없으면 다른 연결 방식으로 자동 전환하지 않아요.";else->WatchNotification.advice(m.watchDebuggingReady,m.autoManagement,m.pcOnly,false)},style=MaterialTheme.typography.bodyMedium)
                    if(retry)TextButton(onClick=watchRetry){Text("감시 다시 켜기")}
                    if(!m.watchDebuggingReady)TextButton(onClick=openDeveloperOptions){Text(if(m.shizuku)"USB 또는 무선 디버깅 켜기" else "USB 디버깅 켜기")}
                    // Without Wi-Fi a Wi-Fi user is stuck here too, so everyone gets the PC way (owner 2026-10-21).
                    if(!m.shizuku||m.shizukuInstalled)TextButton(onClick=pcStart){Text(if(m.shizuku)"Shizuku 열기" else if(m.pcOnly)"PC로 시작하는 방법" else "Wi-Fi가 없나요? PC로 시작하기")}
                }
            }
            if(modern)Box(if(!wide && style!=HomeStyle.STATUS)Modifier.edgeArtwork() else Modifier.fillMaxWidth()){
                IllustratedStatus(style,m,overview,sky,offlineArt,if(compactGuide) viewport else null)
            }
            if(!modern||overview.retrying||m.readRetryInterrupted)Column(verticalArrangement=Arrangement.spacedBy(8.dp),modifier=Modifier.semantics{liveRegion=LiveRegionMode.Polite}){
                if(!modern)Text(overview.headline,Modifier.fillMaxWidth(),style=if(LocalDensity.current.fontScale>=1.5f)MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium)
                if(!modern)overview.summary?.let{Text(it,style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                if(overview.retrying){
                    if(overview.waiting>0&&overview.current&&overview.total>0)
                        LinearProgressIndicator(progress={overview.confirmed.toFloat()/overview.total},modifier=Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    if(m.readRetrying)Text("앱 상태를 다시 확인하고 있어요",style=MaterialTheme.typography.bodyMedium)
                    else if(overview.direct.isNotEmpty()||overview.manual>0)Text("앱 ${overview.waiting}개 자동 확인 중",style=MaterialTheme.typography.bodyMedium)
                    Text(when{
                        m.readRetrying->"이 화면을 열어 두세요. 잠시 후 다시 확인해요."
                        m.backgroundWatch&&m.watchRunning->"앱을 닫아도 감시가 계속 확인해요."
                        else->"잠시 후 자동으로 다시 확인해요."
                    },style=MaterialTheme.typography.bodySmall)
                }
                if(overview.total>0&&m.readRetryInterrupted)Text("확인하지 못한 앱이 있어요. 다시 확인해 주세요.",style=MaterialTheme.typography.bodySmall)
            }
            if(attention)Column{
                if(overview.direct.isNotEmpty())AttentionRow("직접 확인할 앱 ${overview.direct.size}개","이유 보기",{showCheck=true})
                if(overview.manual>0&&overview.direct.isNotEmpty())HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
                if(overview.manual>0){
                    if(modern&&style!=HomeStyle.STATUS)Button(onClick=showNeeded,enabled=!m.busy,
                        modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),contentPadding=PaddingValues(12.dp),shape=RoundedCornerShape(16.dp)){
                        Spacer(Modifier.width(18.dp))
                        ActionLabel("다시 적용할 앱 ${overview.manual}개",Modifier.weight(1f),
                            textAlign=androidx.compose.ui.text.style.TextAlign.Center,
                            style=MaterialTheme.typography.titleMedium.copy(fontWeight=androidx.compose.ui.text.font.FontWeight.Bold))
                        Text("›",Modifier.width(18.dp).clearAndSetSemantics{},fontSize=23.sp,translate=false)
                    }
                    else if(modern)Primary("다시 적용할 앱 ${overview.manual}개",showNeeded,enabled=!m.busy)
                    else AttentionRow("다시 적용할 앱 ${overview.manual}개","재적용",showNeeded)
                }
            }
            if(overview.total>0&&!modern)CheckLine(m,recheck)
            if(overview.total>0&&modern&&!watchTime&&(m.lastCheckFailed||(style==HomeStyle.CAT&&!wide)||LocalDensity.current.fontScale>1.12f||androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp<366))
                CheckLine(m,recheck,withRefresh=false)
            if(inlineConnection){
                Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    @Composable fun GuideTitle(){
                        ArtworkText("설정을 변경하려면 연결이 필요해요",MaterialTheme.colorScheme.onSurface,
                            androidx.compose.ui.text.style.TextAlign.Start,MaterialTheme.typography.titleSmall.copy(lineBreak=LineBreak.Heading))
                    }
                    @Composable fun Connect(){
                        val enabled=!connectionGuide||(!m.busy&&!m.rechecking)
                        FilledTonalButton(onClick=open,enabled=enabled,
                            modifier=if(compactGuide) Modifier.heightIn(min=48.dp) else Modifier,
                            contentPadding=if(compactGuide) PaddingValues(horizontal=14.dp,vertical=8.dp) else ButtonDefaults.ContentPadding
                        ){Text("연결 준비")}
                        if(connectionGuide)TextButton(onClick=openSecurity,enabled=enabled){Text("보안 설정 열기")}
                    }
                    if(compactGuide){
                        GuideTitle()
                        // Share a line only if both fit. Long instructions can still wrap.
                        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                            verticalArrangement=Arrangement.spacedBy(4.dp)){
                            if(!connectionGuide) Text(m.compatibility,Modifier.align(Alignment.CenterVertically).padding(end=8.dp),
                                style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            Connect()
                        }
                        // The optional troubleshooting paragraph is long. Keep both
                        // destinations together, with the complete explanation directly below.
                        if(connectionGuide) Text(m.compatibility,style=MaterialTheme.typography.bodyMedium,
                            color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }else FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                        verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Column(Modifier.align(Alignment.CenterVertically).padding(end=10.dp),
                            verticalArrangement=Arrangement.spacedBy(3.dp)){
                            GuideTitle()
                            Text(m.compatibility,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        FlowRow(Modifier.align(Alignment.CenterVertically),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            Connect()
                        }
                    }
                    if(LocalDensity.current.fontScale<1.5f)
                        HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
                }
            }
            if(showUpgrade)UpdateRow({summaryOpen=true},dismissUpgrade)
            if(!modern&&m.backgroundWatch&&m.watchRunning)AttentionRow("백그라운드 감시 중","상태 보기",{watchInfo=true})
            // Owner choice (2026-10-17): when apps need attention the list comes first, so this card moves below it.
            if(!modern&&!m.welcomeHome(overview)&&(wide||!attention))RecentCard()
            if(!modern)Primary("앱 추가",add,enabled=!m.busy)
            if(offerFirst)FirstThemeChoice()
            if(!modern&&m.welcomeHome(overview)&&!wide)RecentCard()
            // Not with background watch: it connects over USB debugging, wireless debugging may be off (owner 2026-10-21).
            if(m.successToken>0&&!m.busy&&m.connected&&!m.autoManagement&&!m.backgroundWatch){Text("작업을 마쳤다면 무선 디버깅을 꺼두세요.",style=MaterialTheme.typography.bodySmall);TextButton(onClick=wirelessExit){Text("무선 디버깅 끄기")}}
            if(!modern&&m.visibleEntries.any{it.enabled})Secondary("앱 복원",restoreMenu,enabled=!m.busy)
        }
    }
    @Composable fun Registered() {
        if(m.journalProblem||m.visibleEntries.isEmpty())return
        if(modern){
            ThemeEntries(style,m,overview,select,edit){pkg,label,size->AppIcon(pkg,label,size)}
            return
        }
        Column(Modifier.fillMaxWidth().padding(top=20.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text("등록한 앱 · ${m.visibleEntries.count{it.enabled}}개",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f));if(m.visibleEntries.isNotEmpty())TextButton(onClick=edit){Text("편집")}}
            Spacer(Modifier.height(12.dp))
            Surface(shape=RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.surfaceContainerLow,border=BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant)) { Box { val list=rememberLazyListState();val rows=m.registeredDisplayEntries
                LazyColumn(Modifier.heightIn(max=460.dp).padding(start=12.dp,end=ScrollbarWidth),state=list) { items(rows,key={it.identity.packageName}) { e -> AppRow(e.identity.packageName,e.label,overview.status(e),{select(e.identity.packageName)});HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=0.55f)) } }
                ListScrollbar(list,rows.size,Modifier.matchParentSize()) } }
            if(m.visibleEntries.size>8)Text("총 ${m.visibleEntries.count{it.enabled}}개 앱 등록",Modifier.padding(top=12.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    @Composable fun ContextRows(showWatch:Boolean=true,showRecent:Boolean=true){
        if(m.journalProblem)return
        val watch=showWatch && modern&&m.backgroundWatch&&m.watchRunning
        val recent=showRecent && (m.recentHistoryApp!=null || !(m.historyAvailable&&m.discovered.isNotEmpty()) && m.savedRecent!=null)
        if(!watch&&!recent)return
        val status=style==HomeStyle.STATUS
        val colors=MaterialTheme.colorScheme
        Surface(shape=RoundedCornerShape(if(status)18.dp else 0.dp),
            color=if(status)colors.surfaceContainer else Color.Transparent){
            Column(Modifier.fillMaxWidth().padding(horizontal=if(status)5.dp else 0.dp)){
                if(watch)Row(Modifier.fillMaxWidth().heightIn(min=54.dp).clip(RoundedCornerShape(14.dp))
                    .clickable(role=androidx.compose.ui.semantics.Role.Button,onClickLabel=homeText("상태 보기")){watchInfo=true}
                    .padding(horizontal=if(status)10.dp else 1.dp,vertical=9.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    val cat=style==HomeStyle.CAT
                    val ink=if(status)colors.primary else colors.onSurface
                    val badge=if(cat)Modifier.size(36.dp).background(colors.secondaryContainer,CircleShape).padding(9.dp) else Modifier.size(20.dp)
                    androidx.compose.foundation.Canvas(badge){
                        val p=androidx.compose.ui.graphics.Path()
                        p.moveTo(0f,center.y);p.lineTo(size.width*.25f,center.y);p.lineTo(size.width*.39f,size.height*.14f)
                        p.lineTo(size.width*.58f,size.height*.85f);p.lineTo(size.width*.72f,center.y);p.lineTo(size.width,center.y)
                        drawPath(p,ink,style=androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                    }
                    FlowRow(Modifier.weight(1f),horizontalArrangement=Arrangement.SpaceBetween,verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Text("백그라운드 감시 중",Modifier.align(Alignment.CenterVertically).padding(end=10.dp),
                            style=(if(status)MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium).copy(lineBreak=LineBreak.Heading))
                        Row(Modifier.align(Alignment.CenterVertically),verticalAlignment=Alignment.CenterVertically){
                            if(watchTime){
                                val ctx=LocalContext.current
                                Text(UiText.text(ctx,"전체 확인")+" "+UiText.text(ctx,lastCheckAge(m.lastCheckedAt)),Modifier.weight(1f,fill=false),
                                    color=colors.onSurfaceVariant,style=MaterialTheme.typography.labelLarge,translate=false)
                            } else Text("상태 보기",Modifier.weight(1f,fill=false),color=if(status)colors.primary else colors.onSurfaceVariant,style=MaterialTheme.typography.labelLarge)
                            Text("›",Modifier.padding(start=8.dp).clearAndSetSemantics{},color=colors.onSurfaceVariant,translate=false)
                        }
                    }
                }
                if(watch&&recent)HorizontalDivider(Modifier.padding(start=if(style==HomeStyle.SEA)30.dp else 0.dp),color=colors.outlineVariant.copy(alpha=.58f))
                if(recent)RecentCard()
                if(!status)HorizontalDivider(color=colors.outlineVariant.copy(alpha=.65f))
            }
        }
    }
    @Composable fun HomeActions(){
        val restore=m.visibleEntries.any{it.enabled}
        val enlarged=LocalDensity.current.fontScale>=1.25f
        @Composable fun Add(){
            Button(onClick=add,enabled=!m.busy,modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),
                colors=if(attention && style!=HomeStyle.STATUS)ButtonDefaults.filledTonalButtonColors() else ButtonDefaults.buttonColors(),
                contentPadding=PaddingValues(horizontal=10.dp,vertical=10.dp),shape=RoundedCornerShape(15.dp)){
                Icon(androidx.compose.material.icons.Icons.Filled.Add,null,Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text("앱 추가",style=if(style==HomeStyle.STATUS)MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium.copy(fontWeight=androidx.compose.ui.text.font.FontWeight.Bold))
            }
        }
        @Composable fun Restore(){
            FilledTonalButton(onClick=restoreMenu,enabled=!m.busy,modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),
                contentPadding=PaddingValues(horizontal=8.dp,vertical=10.dp),shape=RoundedCornerShape(15.dp)){
                if(style!=HomeStyle.STATUS){
                    val ink=LocalContentColor.current
                    androidx.compose.foundation.Canvas(Modifier.size(18.dp)){
                        val u=size.width/18f
                        val cap=androidx.compose.ui.graphics.StrokeCap.Round
                        fun line(x:Float,y:Float,a:Float,b:Float)=drawLine(ink,
                            androidx.compose.ui.geometry.Offset(x*u,y*u),androidx.compose.ui.geometry.Offset(a*u,b*u),1.7f*u,cap)
                        drawArc(ink,192f,306f,false,androidx.compose.ui.geometry.Offset(3f*u,2.75f*u),
                            androidx.compose.ui.geometry.Size(12.5f*u,12.5f*u),style=androidx.compose.ui.graphics.drawscope.Stroke(1.7f*u,cap=cap))
                        line(1.6f,5f,2.7f,8.5f);line(2.7f,8.5f,6f,7.5f)
                        line(9f,6.5f,9f,9.3f);line(9f,9.3f,11.5f,10.5f)
                    }
                    Spacer(Modifier.width(6.dp))
                }
                Text("앱 복원",style=if(style==HomeStyle.STATUS)MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium.copy(fontWeight=androidx.compose.ui.text.font.FontWeight.Bold))
            }
        }
        if(enlarged && restore && style!=HomeStyle.STATUS && !wide){
            LargeIllustratedActions({Add()},{Restore()})
        }
        else if(enlarged&&restore)Column(verticalArrangement=Arrangement.spacedBy(6.dp)){Add();Restore()}
        else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
            if(restore&&style!=HomeStyle.STATUS)Box(Modifier.weight(1f)){Restore()}
            Box(Modifier.weight(1.32f)){Add()}
            if(restore&&style==HomeStyle.STATUS)Box(Modifier.weight(1f)){Restore()}
        }
    }
    if(modern){
        val status=style==HomeStyle.STATUS
        val narrowHeight=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp<520
        val firstIllustration=!status && !wide && m.welcomeHome(overview)
        val cat=style==HomeStyle.CAT
        BoxWithConstraints(Modifier.fillMaxSize()){
        // A fixed footer can cover the guide when a review row or longer labels
        // need extra space. Let those buttons scroll with the page instead.
        val flowAfterGuide=!status && !wide && !m.connected &&
            LocalDensity.current.fontScale>=1.25f && (attention || !homeActionsFit(constraints.maxWidth))
        val inline=firstIllustration || flowAfterGuide || status || wide || narrowHeight ||
            (LocalDensity.current.fontScale>=1.5f && androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp<680)
        Column(Modifier.fillMaxSize()){
            if(wide){
                Row(Modifier.weight(1f).fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(26.dp)){
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom=18.dp)){
                        Hero();ContextRows()
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical=8.dp),
                        verticalArrangement=Arrangement.spacedBy(14.dp)){
                        if(!m.journalProblem)HomeActions()
                        Registered()
                    }
                }
            }else{
                val page=rememberScrollState()
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()){
                val viewport=maxHeight
                Column(Modifier.fillMaxWidth().verticalScroll(page).heightIn(min=viewport).padding(bottom=12.dp),
                    verticalArrangement=Arrangement.spacedBy(12.dp)){
                    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(if(status)10.dp else 0.dp)){
                        Hero(if(flowAfterGuide)minOf(viewport,580.dp) else viewport)
                        if(firstIllustration){
                            Spacer(Modifier.height(if(narrowHeight)10.dp else 22.dp))
                            Text("위치 권한이나 앱의 사용 기록은 바꾸지 않아요.",Modifier.fillMaxWidth(),
                                textAlign=androidx.compose.ui.text.style.TextAlign.Center,
                                color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(16.dp))
                            HomeActions()
                            Spacer(Modifier.height(14.dp))
                        }
                        if(!attention)ContextRows()
                        else if(!status)ContextRows(showRecent=false)
                        if(!firstIllustration && !m.journalProblem && inline){
                            if(!status)Spacer(Modifier.height(20.dp))
                            HomeActions()
                        }
                    }
                    Registered()
                    if(attention)ContextRows(showWatch=status)
                }
                }
            }
            if(!m.journalProblem&&!inline)Column(Modifier.fillMaxWidth().bottomActions()){
                HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=.65f))
                Box(Modifier.padding(vertical=8.dp)){HomeActions()}
            }
        }
        }
    } else if(wide) Row(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(44.dp)) { Box(Modifier.weight(1f)){Hero()};Box(Modifier.weight(1.15f)){if(m.welcomeHome(overview))RecentCard() else Registered()} }
    else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom=36.dp)) { Hero();Registered();if(attention)Box(Modifier.padding(top=20.dp)){RecentCard()} }
}

/** "표시 켜기": apps whose location indicator is OFF with no bluedotOFF record. Same layout as the restore page.
 *  Turning one on is not a restore (there is no recorded original); preinstalled apps may be OFF by Android's own choice,
 *  so "전체 선택" takes only the apps the user installed. */
@Composable private fun ShowScreen(m:UiModel,toggle:(String)->Unit,toggleAll:(List<String>)->Unit,show:()->Unit) {
    var query by rememberSaveable{mutableStateOf("")}
    var confirm by remember{mutableStateOf(false)}
    Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Text("숨김이 남은 앱",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
            Text("${m.showPicked.size}개 선택됨",color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
        }
        Text("bluedotOFF를 지웠다가 다시 설치하면, 예전에 숨긴 앱이 기록 없이 숨겨진 채 남을 수 있어요. 기록이 없어서 복원할 수 없으니, 대신 숨김을 풀 수 있어요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(m.loadingApps||m.rechecking)LinearProgressIndicator(Modifier.fillMaxWidth())
        val rows=m.leftOffApps.filter{a->query.isBlank()||a.label.contains(query.trim(),true)||a.packageName.contains(query.trim(),true)}
        val names=rows.filter{m.canShow(it)&&!it.preinstalled}.map{it.packageName}
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            val searchHeight=(32f+20f*LocalDensity.current.fontScale).coerceAtLeast(52f).dp
            OutlinedTextField(query,{query=it},modifier=Modifier.weight(1f).height(searchHeight),singleLine=true,placeholder={Text("앱 검색",style=MaterialTheme.typography.bodyMedium)},textStyle=MaterialTheme.typography.bodyMedium,shape=RoundedCornerShape(14.dp))
        }
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                Text("${rows.size}개",Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                val picked=names.count{it in m.showPicked}
                Text(if(query.isBlank())"전체 선택" else "검색 결과 모두 선택",Modifier.clickable(enabled=!m.busy&&names.isNotEmpty()){toggleAll(names)},style=MaterialTheme.typography.bodySmall)
                TriStateCheckbox(state=when{picked==0->androidx.compose.ui.state.ToggleableState.Off;picked==names.size->androidx.compose.ui.state.ToggleableState.On;else->androidx.compose.ui.state.ToggleableState.Indeterminate},onClick={toggleAll(names)},enabled=!m.busy&&names.isNotEmpty())
        }
        LazyColumn(Modifier.weight(1f)) {
            items(rows,key={it.packageName}){a->
                val can=m.canShow(a)
                Row(Modifier.fillMaxWidth().heightIn(min=56.dp).clickable(enabled=!m.busy&&can){toggle(a.packageName)}.padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    AppIcon(a.packageName,a.label,32)
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                        Text(a.label,translate=false,style=MaterialTheme.typography.titleSmall,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Text(when{m.sharesUid(a)->"다른 앱과 묶여 있어 여기서는 풀 수 없어요";!can->"지금 적용 범위에서는 풀 수 없어요";a.preinstalled->"기본 앱 · 원래 꺼져 있었을 수 있어요";else->"숨김 남음 · 기록 없음"},style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Checkbox(checked=a.packageName in m.showPicked,onCheckedChange={toggle(a.packageName)},enabled=!m.busy&&can)
                }
                HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=0.35f))
            }
        }
        if(rows.isEmpty()&&!m.loadingApps)Text(if(query.isBlank())"숨김이 남은 앱이 없어요." else "조건에 맞는 앱이 없어요.",style=MaterialTheme.typography.bodySmall)
        Column(Modifier.fillMaxWidth().bottomActions().padding(bottom=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("‘전체 선택’은 직접 설치한 앱만 골라요. 기본 앱은 원래 표시가 꺼져 있었을 수 있어서 하나씩 골라주세요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Primary("${m.showPicked.size}개 숨김 풀기",{confirm=true},enabled=m.showPicked.isNotEmpty()&&m.canOperate&&!m.busy)
        }
    }
    if(confirm)PanelAlert(onDismissRequest={confirm=false},title={Text("숨김 풀기")},
        text={Text("선택한 ${m.showPicked.size}개 앱의 숨김을 풀어요(파란 위치 표시 설정을 켜요). 시스템에서 표시를 제외하는 앱은 숨김을 풀어도 파란 위치 표시가 나타나지 않을 수 있어요. 위치 권한과 사용 기록은 그대로예요.")},
        confirmButton={DialogAction(onClick={confirm=false;show()}){Text("숨김 풀기")}},dismissButton={DialogCancel(onClick={confirm=false}){Text("취소")}})
}

@Composable private fun ExcludedScreen(m:UiModel,back:()->Unit,details:(String)->Unit,resume:(String)->Unit) {
    var pending by remember{mutableStateOf<String?>(null)}
    val entry=m.excludedEntries.firstOrNull{it.identity.packageName==pending}
    val groupNames=entry?.let{m.selectionGroup(it.identity.packageName).distinct()}.orEmpty()
    val groupTitle=groupNames.mapNotNull{pkg->m.entries.firstOrNull{it.identity.packageName==pkg}?.label}.distinct().ifEmpty{listOfNotNull(entry?.label)}.joinToString(" · ")
    if(entry!=null)PanelAlert(onDismissRequest={pending=null},title={Text("다시 관리할까요?")},text={Text("${groupTitle}의 관리 제외를 해제해요. 원래 기록을 보관하고 현재 상태를 다시 확인해요. 이 버튼 자체는 권한을 바꾸지 않아요.",Modifier.verticalScroll(rememberScrollState()))},confirmButton={DialogAction(enabled=!m.busy,onClick={pending=null;resume(entry.identity.packageName)}){Text("다시 관리")}},dismissButton={DialogCancel(onClick={pending=null}){Text("취소")}})
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top=16.dp,bottom=48.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
        BackLink(back)
        Text("제외한 앱",style=MaterialTheme.typography.headlineLarge)
        if(m.excludedEntries.isNotEmpty())Text("관리에서 제외해도 권한은 바뀌지 않아요. 원래 기록은 보관되며 복원이 확인된 것은 아니에요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(m.excludedEntries.isEmpty())Text("제외한 앱이 없어요.",style=MaterialTheme.typography.bodyMedium)
        m.excludedEntries.groupBy{m.selectionGroup(it.identity.packageName).distinct().sorted().joinToString("\u001f")}.values.forEach{group->
            val e=group.first()
            val packages=m.selectionGroup(e.identity.packageName).distinct()
            val title=packages.mapNotNull{pkg->m.entries.firstOrNull{it.identity.packageName==pkg}?.label}.distinct().ifEmpty{listOf(e.label)}.joinToString(" · ")
            Row(Modifier.fillMaxWidth().heightIn(min=56.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Column(Modifier.weight(1f).clickable{details(e.identity.packageName)}.padding(vertical=8.dp)){
                    Text(title,translate=false,style=MaterialTheme.typography.titleMedium)
                    Text("관리에서 제외됨",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick={pending=e.identity.packageName},enabled=!m.busy){Text("다시 관리")}
                TextButton(onClick={details(e.identity.packageName)}){Text("자세히")}
            }
            HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=0.45f))
        }
    }
}

/** Same layout as "앱 추가": search, select all, checkboxes, and one button at the bottom. Checked = restore. */
@Composable private fun RestoreScreen(m:UiModel,toggle:(String)->Unit,toggleAll:(List<String>)->Unit,restore:()->Unit,open:()->Unit={}) {
    var query by rememberSaveable{mutableStateOf("")}
    Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Text("앱 복원",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
            Text("${m.homePicked.size}개 선택됨",color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
        }
        val rows=m.registeredDisplayEntries.filter{e->query.isBlank()||e.label.contains(query.trim(),true)||e.identity.packageName.contains(query.trim(),true)}
        val names=rows.map{it.identity.packageName}
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            val searchHeight=(32f+20f*LocalDensity.current.fontScale).coerceAtLeast(52f).dp
            OutlinedTextField(query,{query=it},modifier=Modifier.weight(1f).height(searchHeight),singleLine=true,placeholder={Text("앱 검색",style=MaterialTheme.typography.bodyMedium)},textStyle=MaterialTheme.typography.bodyMedium,shape=RoundedCornerShape(14.dp))
        }
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                Text("${rows.size}개",Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                val picked=names.count{it in m.homePicked}
                Text(if(query.isBlank())"전체 선택" else "검색 결과 모두 선택",Modifier.clickable(enabled=!m.busy&&names.isNotEmpty()){toggleAll(names)},style=MaterialTheme.typography.bodySmall)
                TriStateCheckbox(state=when{picked==0->androidx.compose.ui.state.ToggleableState.Off;picked==names.size->androidx.compose.ui.state.ToggleableState.On;else->androidx.compose.ui.state.ToggleableState.Indeterminate},onClick={toggleAll(names)},enabled=!m.busy&&names.isNotEmpty())
        }
        LazyColumn(Modifier.weight(1f)) {
            items(rows,key={it.identity.packageName}){e->
                Row(Modifier.fillMaxWidth().heightIn(min=56.dp).clickable(enabled=!m.busy){toggle(e.identity.packageName)}.padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    AppIcon(e.identity.packageName,e.label,32)
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){Text(e.label,translate=false,style=MaterialTheme.typography.titleSmall,maxLines=2,overflow=TextOverflow.Ellipsis);Text(m.status(e),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                    Checkbox(checked=e.identity.packageName in m.homePicked,onCheckedChange={toggle(e.identity.packageName)},enabled=!m.busy)
                }
                HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=0.35f))
            }
        }
        if(rows.isEmpty())Text("조건에 맞는 앱이 없어요.",style=MaterialTheme.typography.bodySmall)
        Column(Modifier.fillMaxWidth().bottomActions().padding(bottom=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){Text("선택한 앱을 원래 표시 상태로 되돌려요. 위치 권한과 사용 기록은 그대로예요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant);// Without a connection the button leads to setup instead of sitting grey; the selection comes back afterwards.
            if(m.canOperate)Primary("${m.homePicked.size}개 복원",restore,enabled=m.homePicked.isNotEmpty()&&!m.busy) else Primary("연결 후 ${m.homePicked.size}개 복원",open,enabled=m.homePicked.isNotEmpty()&&!m.busy)}
    }
}

private fun pickerReason(a:DiscoveredApp,scope:ApplicationScope=ApplicationScope.GROUPS):String=when {
    scope!=ApplicationScope.NORMAL&&a.uidPeers.size>1->"다른 앱과 묶여 있어요 · 함께 선택돼요"
    scope==ApplicationScope.ALL&&a.block.isNotEmpty()->a.block
    a.check==CandidateCheck.NEEDS_CHECK->"앱의 권한과 설치 정보를 다시 확인해주세요."
    a.uidClass==UidClass.MULTI_PACKAGE_SHARED_UID->"다른 앱과 묶여 있어요 · 함께 선택돼요"
    a.uidClass==UidClass.SINGLETON_SHARED_USER->"이 기기에서 공유 권한 구조가 안전한지 확인하지 못했어요."
    a.uidClass in setOf(UidClass.CORE_UID,UidClass.PERSISTENT_CORE,UidClass.CRITICAL_PACKAGE)->"Android 핵심 시스템 앱이라 바꿀 수 없어요."
    a.block.contains("UID")->"앱의 권한과 설치 정보를 안전하게 확인하지 못했어요."
    a.block.isNotEmpty()->a.block
    else->"지금 설정에서는 안전하게 바꿀 수 있는지 확인할 수 없어요."
}
@Composable private fun PickerScreen(m:UiModel,toggle:(String)->Unit,add:()->Unit,queryChanged:(String)->Unit,load:()->Unit,open:()->Unit,filterChanged:(AppFilter)->Unit,viewChanged:(PickerView)->Unit,toggleAll:()->Unit,sharedInspect:(String)->Unit,clearPick:()->Unit,scopeChange:()->Unit) {
    Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        // Do not squeeze a translated title into a few characters beside a wide action.
        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text("앱 추가",Modifier.align(Alignment.CenterVertically).padding(end=8.dp),style=MaterialTheme.typography.titleLarge)
            if(m.picked.isEmpty())Text("0개 선택됨",Modifier.align(Alignment.CenterVertically),color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
            else TextButton(modifier=Modifier.align(Alignment.CenterVertically),onClick=clearPick,enabled=!m.busy&&!m.loadingApps){Text("선택 지우기")}
        }
        // Only the intersection of the original draft that is still picked is carried in.
        // Re-picking a dismissed choice is a new selection, even in the same session.
        var carry by remember { mutableStateOf(m.picked) }
        val previous=carry.intersect(m.picked)
        if(previous!=carry)SideEffect{carry=previous}
        val resumed=previous.isNotEmpty()
        val rows = if(m.filteringPicker)emptyList() else m.pickerApps
        val outside = if(m.picked.isEmpty()||m.filteringPicker)0 else (m.picked-rows.mapTo(hashSetOf()){it.packageName}).size
        if(m.picked.isNotEmpty())FlowRow(horizontalArrangement=Arrangement.spacedBy(12.dp)){
            if(resumed)Text("이전에 고른 앱 ${previous.size}개",style=MaterialTheme.typography.bodySmall)
            if((!resumed || previous.size!=m.picked.size) && outside<m.picked.size)
                Text("${m.picked.size}개 선택됨",style=MaterialTheme.typography.bodySmall)
            if(outside>0)Text("목록 밖에 ${outside}개 선택됨",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
        }
        val compact = LocalDensity.current.fontScale>=1.5f ||
            androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 560
        @Composable fun Filters() {
            if(m.picked.isNotEmpty())LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){items(m.displayApps.filter{it.packageName in m.picked},key={it.packageName}){a->SuggestionChip(onClick={toggle(a.packageName)},label={Text(a.label)})}}
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){AppFilter.entries.forEach{f->FilterChip(m.filter==f,{filterChanged(f)},label={Text(f.label)},
                colors=FilterChipDefaults.filterChipColors(selectedContainerColor=MaterialTheme.colorScheme.primary,
                    selectedLabelColor=MaterialTheme.colorScheme.onPrimary))}}
        }
        if(!compact)Filters()
        if(m.journalProblem){
            Text("복원 기록을 확인하지 못했어요",color=MaterialTheme.colorScheme.error)
            Text("앱이나 데이터를 지우지 마세요. 원래 설정으로 되돌릴 기록도 사라져요.")
            return
        }
        // On first registration, review the whole selection, including filtered-out group members.
        // A changed selection, disconnected backend or a new scan invalidates this preview.
        val needReview=m.entries.isEmpty() || resumed || outside>0
        var reviewing by remember(m.picked,m.approvedGroups,m.discovered,m.entries,m.canOperate,m.loadingApps,m.busy,m.journalProblem,m.query,m.filter,m.filteringPicker,needReview){mutableStateOf(false)}
        val canAdd=m.picked.isNotEmpty()&&!m.busy&&!m.loadingApps&&!m.filteringPicker
        if(reviewing&&needReview&&canAdd&&m.canOperate){
            // displayApps is the full inventory, pickerApps would omit hidden search results.
            val labels=m.displayApps.associate{it.packageName to it.label}
            val selected=m.picked.flatMap{m.selectionGroup(it)}.distinct()
            PanelAlert(onDismissRequest={reviewing=false},title={Text("선택한 앱 확인")},text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    Text("위치 권한은 그대로예요. 숨기면 위치 사용을 알아차리기 어려워요.")
                    selected.forEach{pkg->Text(labels[pkg]?:pkg,style=MaterialTheme.typography.titleSmall,translate=false)}
                }
            },confirmButton={DialogAction(onClick={reviewing=false;add()}){Text("앱 ${selected.size}개의 파란 점 숨기기")}},
            dismissButton={DialogCancel(onClick={reviewing=false}){Text("선택 바꾸기")}})
        }
        var missingHelp by rememberSaveable{mutableStateOf(false)}
        val unavailableNow=!m.canOperate||m.lastCheckFailed
        if(missingHelp)PanelAlert(onDismissRequest={missingHelp=false},title={Text("찾는 앱이 안 보여요")},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                if(unavailableNow)Text("지금은 앱 상태를 알 수 없어요. 위치 권한은 그대로 두고 연결부터 확인하세요.")
                else{
                    Text("목록에서 ‘전체’를 고르고 앱 이름을 검색하세요. 숨길 수 없는 앱은 아래에 이유가 나와요.")
                    Text("‘정확한 위치’를 이미 허용한 앱만 숨길 수 있어요. 새로 권한을 줄 필요는 없어요.")
                    Text("다른 앱과 묶여 있다면 설정에서 ‘선택할 수 있는 앱’을 확인하세요.")
                    FlowRow {
                        if(m.filter!=AppFilter.ALL || m.query.isNotBlank())TextButton(onClick={
                            missingHelp=false
                            queryChanged("")
                            filterChanged(AppFilter.ALL)
                        },enabled=!m.busy){Text("필터 초기화")}
                        TextButton(onClick={missingHelp=false;scopeChange()},enabled=!m.busy && !m.loadingApps){
                            Text("선택할 수 있는 앱")
                        }
                    }
                }
            }
        },confirmButton={DialogAction(onClick={missingHelp=false;if(unavailableNow)open()}){Text(if(unavailableNow)"연결 설정 열기" else "목록으로 돌아가기")}})
        val scopeNote=@Composable{
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalArrangement=Arrangement.Center){
                Text(m.applicationScope.listLabel,Modifier.align(Alignment.CenterVertically),style=MaterialTheme.typography.bodySmall)
                TextButton(onClick={missingHelp=true}){Text("찾는 앱이 안 보여요")}
            }
            Text(when{
                unavailableNow->"지금은 앱 상태를 알 수 없어요. 위치 권한은 그대로 두고 연결부터 확인하세요."
                m.applicationScope==ApplicationScope.ALL->"묶인 앱은 함께 바뀌어요. 시스템 앱을 고르면 다른 기능의 위치 표시도 달라질 수 있어요."
                else->"파란 점을 숨길 앱을 골라 주세요."
            },style=MaterialTheme.typography.bodySmall)
        }
        // With very large text the fixed header left room for one or two apps; the note then scrolls with the list.
        val noteScrolls=compact
        if(!noteScrolls)scopeNote()
        if(!m.canOperate&&m.discovered.isEmpty()){if(noteScrolls)scopeNote();Primary("연결 설정 열기",open);return}
        // Keep the search box and all filter targets stable as scanning finishes.
        Box(Modifier.fillMaxWidth().height(4.dp)){
            if(m.loadingApps)LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        var reason by remember{mutableStateOf<String?>(null)}
        val unmanagedNotSensitive=rows.any{m.leftOff(it)}
        // Only rows the user can act on: selectable apps and shared groups first, then already applied ones.
        // Apps that need checking or cannot be changed are left out; nothing can be done with them here.
        val available=rows.filter{m.canAct(it)||m.canPickGroup(it)}
            .sortedBy{if(m.canSelect(it)||m.canPickGroup(it))0 else 1}
        // While searching, a matching app that cannot be hidden is listed after them with the reason, so the
        // user does not think the search or the scan missed it. Nothing about it can be selected.
        // Picked apps are not "unavailable": a chosen shared group leaves the list and shows as chips above.
        val bulk=m.pickerBulk(rows)
        val canToggle=!m.busy&&!m.loadingApps&&!m.filteringPicker&&bulk.enabled
        val toggleState=when(bulk.state){
            SelectionState.NONE->androidx.compose.ui.state.ToggleableState.Off
            SelectionState.SOME->androidx.compose.ui.state.ToggleableState.Indeterminate
            SelectionState.ALL->androidx.compose.ui.state.ToggleableState.On
        }
        val unavailable=if(m.query.isBlank())emptyList() else available.toHashSet().let{shown->rows.filterNot{it in shown||it.packageName in m.picked}}
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            // Keep normal text-field padding while allowing larger accessibility text to grow.
            val searchHeight=(32f+20f*LocalDensity.current.fontScale).coerceAtLeast(52f).dp
            OutlinedTextField(m.query,queryChanged,modifier=Modifier.weight(1f).height(searchHeight),singleLine=true,placeholder={Text("앱 검색",style=MaterialTheme.typography.bodyMedium)},textStyle=MaterialTheme.typography.bodyMedium,shape=RoundedCornerShape(14.dp))
        }
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
            Text(if(m.filteringPicker||m.loadingApps)"확인 중…" else "${available.size+unavailable.size}개",Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
            Row(Modifier.heightIn(min=48.dp).triStateToggleable(state=toggleState,enabled=canToggle,
                role=androidx.compose.ui.semantics.Role.Checkbox,onClick=toggleAll),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.padding(horizontal=4.dp),contentAlignment=Alignment.Center){
                    val action=when{
                        bulk.clears->if(m.query.isBlank())"목록 선택 해제" else "검색 결과 선택 해제"
                        m.query.isBlank()->"전체 선택"
                        else->"검색 결과 모두 선택"
                    }
                    Text(action,style=MaterialTheme.typography.bodySmall,
                        color=if(canToggle)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TriStateCheckbox(state=toggleState,onClick=null,enabled=canToggle,modifier=Modifier.size(48.dp))
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            fun androidx.compose.foundation.lazy.LazyListScope.appRows(apps:List<DiscoveredApp>){items(apps,key={it.packageName}){a->
                val safe=m.canAct(a);val group=m.canPickGroup(a);val selectable=m.canSelect(a)||group
                Row(Modifier.fillMaxWidth().heightIn(min=56.dp).clickable(enabled=!m.busy&&!m.loadingApps&&(selectable||!safe)){if(group)sharedInspect(a.packageName)else if(selectable)toggle(a.packageName)else if(m.canInspectGroup(a))sharedInspect(a.packageName)else if(unavailableNow)missingHelp=true else reason=pickerReason(a,m.applicationScope)}.padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    AppIcon(a.packageName,a.label,32)
                    if(safe){
                        Text(a.label,translate=false,modifier=Modifier.weight(1f),style=MaterialTheme.typography.titleSmall,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Text(when{m.restorePending(a.packageName)->"등록한 앱";m.isApplied(a.packageName)->"숨김 적용됨";a.packageName in m.managedPackages->"등록한 앱";m.leftOff(a)->"숨김 남음 · 기록 없음";else->"적용 가능"},style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }else{
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){Text(a.label,translate=false,style=MaterialTheme.typography.titleSmall);Text(if(unavailableNow)"마지막 확인 기준" else pickerReason(a,m.applicationScope),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                    }
                    // Already hidden apps cannot be picked again: a check mark without a box, so it is not read as a selection
                    // (a checked box contradicted "0개 선택됨"). Same 48dp slot keeps the rows aligned.
                    val applied=m.isApplied(a.packageName)
                    if(applied)Box(Modifier.size(48.dp),contentAlignment=Alignment.Center){Icon(androidx.compose.material.icons.Icons.Filled.Check,contentDescription=null,tint=BlueDotAppearance.dotBlue,modifier=Modifier.size(24.dp))}
                    else Checkbox(checked=a.packageName in m.picked,onCheckedChange={if(group)sharedInspect(a.packageName)else toggle(a.packageName)},enabled=(selectable||a.packageName in m.picked)&&!m.busy&&!m.loadingApps)
                }
                HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=0.35f))
            }}
            if(compact)item(key="picker-filters"){Column(Modifier.fillMaxWidth()){Filters()}}
            if(available.isEmpty()&&unavailable.isEmpty()&&!m.loadingApps&&!m.filteringPicker&&!unavailableNow)
                item(key="picker-empty"){
                    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        Text("조건에 맞는 앱이 없어요.",Modifier.align(Alignment.CenterVertically).padding(vertical=8.dp),
                            style=MaterialTheme.typography.bodyMedium)
                        if(m.filter!=AppFilter.ALL || m.query.isNotBlank()) TextButton(onClick={
                            queryChanged("")
                            filterChanged(AppFilter.ALL)
                        },enabled=!m.busy){Text("필터 초기화")}
                    }
                }
            if(noteScrolls)item(key="scope-note"){Column(Modifier.padding(bottom=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){scopeNote()}}
            if(m.loadingApps)item(key="scan"){Text("앱 확인 중…",style=MaterialTheme.typography.bodySmall)}
            appRows(available)
            if(unavailable.isNotEmpty()){
                item(key="unavailable-header"){Text("숨길 수 없는 앱",Modifier.padding(top=16.dp,bottom=4.dp),style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                appRows(unavailable)
            }
        }
        reason?.let{message->PanelAlert(onDismissRequest={reason=null},title={Text("앱 확인 결과")},text={Text(message)},confirmButton={DialogAction(onClick={reason=null}){Text("확인")}})}
        Column(Modifier.fillMaxWidth().bottomActions().padding(bottom=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){Text(if(unmanagedNotSensitive)"‘숨김 남음 · 기록 없음’은 기록 없이 이미 숨겨진 앱이에요. 추가하면 다시 등록해서 계속 숨겨요. 기본 앱은 원래 꺼져 있었을 수 있어서 ‘전체 선택’에서 빠져요." else "선택한 앱을 등록하고 파란 위치 표시를 숨겨요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant);// Waits while the app list loads after a rotation: without it a leftover app would be registered with OFF (Codex review).
            Primary(if(needReview&&m.picked.isNotEmpty())"선택한 앱 확인" else "${m.picked.size}개 추가",
                {if(needReview){if(m.canOperate)reviewing=true else missingHelp=true}else add()},enabled=canAdd)}
    }
}

/** Bottom navigation icons share one 24dp frame so the three icons look the same size and the labels line up
 *  (text glyphs such as ◷ and ⚙ had different heights). Home is the blue dot, the app's symbol. */
@Composable private fun NavIcon(page:Page){
    val color=LocalContentColor.current
    Box(Modifier.size(24.dp),contentAlignment=Alignment.Center){
        when(page){
            Page.HOME->if((LocalAppearance.current?.style ?: HomeStyle.CLASSIC)==HomeStyle.CLASSIC)
                Box(Modifier.size(20.dp).background(DotBlue,CircleShape))
            else Icon(androidx.compose.material.icons.Icons.Outlined.Home,contentDescription=null)
            Page.HISTORY->androidx.compose.foundation.Canvas(Modifier.size(20.dp)){
                val w=2.dp.toPx()
                drawCircle(color,radius=size.minDimension/2-w/2,style=androidx.compose.ui.graphics.drawscope.Stroke(w))
                drawLine(color,center,androidx.compose.ui.geometry.Offset(center.x,center.y-size.height*0.27f),w,cap=androidx.compose.ui.graphics.StrokeCap.Round)
                drawLine(color,center,androidx.compose.ui.geometry.Offset(center.x+size.width*0.2f,center.y+size.height*0.08f),w,cap=androidx.compose.ui.graphics.StrokeCap.Round)
            }
            else->Icon(androidx.compose.material.icons.Icons.Outlined.Settings,contentDescription=null,modifier=Modifier.size(24.dp))
        }
    }
}
/** Small circular-arrow button; spins while the registered apps are being re-read. */
/** A check or re-apply that ends within 0.3 s shows nothing, so a short one does not flash (owner 2026-10-22). */
@Composable private fun delayedShown(active:Boolean):Boolean{
    var shown by remember{mutableStateOf(false)}
    // Counted on the screen's frame clock (a few frames once per check), which the UI tests can drive.
    LaunchedEffect(active){if(active){val start=androidx.compose.runtime.withFrameMillis{it};while(androidx.compose.runtime.withFrameMillis{it}-start<300){};shown=true}else shown=false}
    return shown
}
/** Home's one status line: the last check, or the running check or re-apply in the same place, so nothing above or
 *  below moves (owner 2026-10-22). Counts only when the total is known. */
@Composable private fun CheckLine(m:UiModel,recheck:()->Unit,withRefresh:Boolean=true){
    val ctx=LocalContext.current;val style=MaterialTheme.typography.bodySmall;val color=MaterialTheme.colorScheme.onSurfaceVariant
    val auto=m.busy&&m.autoReapplying
    val shown=delayedShown(auto||m.rechecking)
    val count=if(auto)m.progress?.let{it.completed to it.total} else m.scanProgress?.let{it.completed to it.total}
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically){
            if(shown){
                val label=if(auto)"자동 재적용 중" else if(count==null)(if(m.wirelessConnecting)"무선 디버깅에 연결하는 중…" else "앱 상태 확인 중…") else "앱 상태 확인 중"
                // Largest text on a narrow screen: a short word instead of a cut "앱 상태…", and with a count only the
                // count and the spinning ⟳ if even that word does not fit (DeepSeek review 2026-10-22).
                var level by remember(label){mutableStateOf(0)}
                val text=when(level){0->label;1->if(auto)"재적용 중" else if(count==null)(if(m.wirelessConnecting)"연결 중…" else "확인 중…") else "확인 중";else->null}
                text?.let{androidx.compose.material3.Text(UiText.text(ctx,it),Modifier.weight(1f,fill=false),style=style,color=color,maxLines=1,overflow=TextOverflow.Ellipsis,onTextLayout={r->if(r.hasVisualOverflow&&(level==0||count!=null))level++})}
                // Same-width digits, the done count padded to the total's width: 9 -> 10 does not move anything,
                // and this part is never cut by the ellipsis above.
                count?.let{(done,total)->Text("${if(text!=null)" · " else ""}${done.toString().padStart(total.toString().length,'\u2007')} / $total",style=style.copy(fontFeatureSettings="tnum"),color=color,maxLines=1,translate=false)}
            }else if(m.lastCheckedAt>0L)
                // Use a lower-case time phrase after the full check label.
                Text("${UiText.text(ctx,"전체 확인")} ${UiText.text(ctx,lastCheckAge(m.lastCheckedAt)).replaceFirstChar{it.lowercase()}}"+(if(m.lastCheckFailed)" · "+UiText.text(ctx,"최근 확인 실패") else ""),style=style,color=color,maxLines=if(m.lastCheckFailed)Int.MAX_VALUE else 1,overflow=TextOverflow.Ellipsis,translate=false)
            // No finished check yet (e.g. the watch stopped right after the update): not a lone ⟳.
            else Text(if(m.lastCheckFailed)"최근 확인 실패" else if(m.lastVerifiedAppliedCount>0)"마지막 확인 기준" else "아직 확인 전",style=style,color=color,maxLines=if(m.lastCheckFailed)Int.MAX_VALUE else 1,overflow=TextOverflow.Ellipsis)
        }
        if(withRefresh)RefreshButton(shown,!m.busy&&m.canOperate,recheck,modifier=Modifier.offset(x=if(LocalAppearance.current?.style in listOf(HomeStyle.STATUS, HomeStyle.SEA, HomeStyle.CAT))0.dp else 14.dp))
    }
}
@Composable private fun RefreshButton(spinning:Boolean,enabled:Boolean,onClick:()->Unit,label:String="다시 확인",modifier:Modifier=Modifier){
    val ctx=LocalContext.current;val color=MaterialTheme.colorScheme.primary
    IconButton(onClick=onClick,enabled=enabled&&!spinning,modifier=modifier.semantics{contentDescription=UiText.text(ctx,label)}){
        if(spinning)CircularProgressIndicator(Modifier.size(18.dp),color=color,trackColor=color.copy(alpha=.24f),strokeWidth=2.dp)
        else androidx.compose.foundation.Canvas(Modifier.size(20.dp).alpha(if(enabled)1f else 0.38f)){
            val stroke=2.dp.toPx();val r=size.minDimension/2f-stroke*1.5f;val c=center
            drawArc(color,startAngle=-60f,sweepAngle=290f,useCenter=false,topLeft=androidx.compose.ui.geometry.Offset(c.x-r,c.y-r),size=androidx.compose.ui.geometry.Size(r*2,r*2),style=androidx.compose.ui.graphics.drawscope.Stroke(stroke,cap=androidx.compose.ui.graphics.StrokeCap.Round))
            // Arrowhead at the arc start (-60 degrees), pointing along the turning direction.
            val a=Math.toRadians(-60.0);val tip=androidx.compose.ui.geometry.Offset(c.x+(r*Math.cos(a)).toFloat(),c.y+(r*Math.sin(a)).toFloat());val h=stroke*2.2f
            drawPath(androidx.compose.ui.graphics.Path().apply{moveTo(tip.x+h,tip.y-h*0.2f);lineTo(tip.x-h*0.2f,tip.y-h*1.2f);lineTo(tip.x-h*0.3f,tip.y+h*0.6f);close()},color)
        }
    }
}
/** Display only. Resume immediately and tick at the next relative minute, with no background timer. */
@Composable
internal fun lastCheckAge(time:Long,now:()->Long=System::currentTimeMillis):String {
    if(time<=0)return accessAge(time,now())
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var text by remember(time){mutableStateOf(accessAge(time,now()))}
    val clock by rememberUpdatedState(now)
    LaunchedEffect(time,lifecycle){
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
            while(true){
                val current=clock()
                text=accessAge(time,current)
                kotlinx.coroutines.delay(60_000L-(current-time).coerceAtLeast(0L)%60_000L)
            }
        }
    }
    return text
}

fun accessAge(time:Long?,now:Long=System.currentTimeMillis()):String {
    if(time==null)return "위치 기록 없음"
    val seconds=((now-time).coerceAtLeast(0)/1000)
    return when{seconds<60->"방금 전";seconds<3600->"${seconds/60}분 전";seconds<86400->"${seconds/3600}시간 전";else->"${seconds/86400}일 전"}
}
@Composable private fun pageTitle()=(if(LocalDensity.current.fontScale>1.6f)MaterialTheme.typography.titleLarge
    else MaterialTheme.typography.headlineMedium).copy(
    fontWeight=androidx.compose.ui.text.font.FontWeight.Bold,lineBreak=LineBreak.Heading)
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun HistoryScreen(m:UiModel,hide:(String)->Unit,open:()->Unit,viewChanged:(HistoryView)->Unit,select:(String)->Unit={},refresh:()->Unit={}) {
    val refreshing=m.rechecking||m.checkingRegistered||m.loadingApps||m.busy||m.reapplyHistoryLoading
    val reapply=m.historyView==HistoryView.REAPPLY
    val canRefresh=!refreshing&&(reapply||m.canOperate)
    Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Text(if(reapply)"재적용 기록" else "최근 위치 사용",Modifier.weight(1f).semantics{heading()},style=pageTitle())
            RefreshButton(refreshing,canRefresh,refresh)
            HistoryTools(m)
        }
        // One sliding row, not wrapped (owner 2026-10-22: two lines on the phone looked worse).
        val viewRow=rememberLazyListState();LaunchedEffect(m.historyView){viewRow.animateScrollToItem(HistoryView.entries.indexOf(m.historyView))}
        LazyRow(state=viewRow,horizontalArrangement=Arrangement.spacedBy(8.dp)){items(HistoryView.entries){view->FilterChip(selected=m.historyView==view,onClick={viewChanged(view)},label={Text(view.label)},shape=RoundedCornerShape(15.dp),colors=FilterChipDefaults.filterChipColors(selectedContainerColor=MaterialTheme.colorScheme.primary,selectedLabelColor=MaterialTheme.colorScheme.onPrimary))}}
        // With automatic management the app connects by itself when the tab opens; only manual users must connect first.
        if(!reapply&&!m.connected&&!m.automaticReady){Text(if(m.shizuku)"Shizuku를 켠 뒤 bluedotOFF를 다시 열어주세요." else if(m.pcOnly)"PC에서 bluedotOFF를 다시 시작해주세요." else "현재 기록을 확인하려면 무선 디버깅으로 연결해 주세요.");TextButton(onClick=open){Text("연결 설정 열기")}}
        // One progress line only: the app-wide "앱 상태 확인 중…" bar already covers a re-check, and the pull spinner
        // slides back once released (the header button keeps spinning), so no second bar or spinner over the list.
        // isRefreshing stays false, so the pull state is sent back explicitly (it would otherwise stay at the threshold).
        if(refreshing&&!m.rechecking)LinearProgressIndicator(Modifier.fillMaxWidth())
        // R-4: one app (search by name) and/or failures only; kept while switching tabs.
        var reapplyQuery by rememberSaveable{mutableStateOf("")};var failedOnly by rememberSaveable{mutableStateOf(false)}
        fun reapplyLabel(item:ReapplyHistoryItem)=if(item.label==item.packageName)m.entries.lastOrNull{it.identity.packageName==item.packageName}?.label
            ?:m.displayApps.firstOrNull{it.packageName==item.packageName}?.label?:item.label else item.label
        if(reapply&&m.reapplyHistory.isNotEmpty())Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            val searchHeight=(32f+20f*LocalDensity.current.fontScale).coerceAtLeast(52f).dp
            OutlinedTextField(reapplyQuery,{reapplyQuery=it},modifier=Modifier.weight(1f).height(searchHeight),singleLine=true,placeholder={Text("앱 검색",style=MaterialTheme.typography.bodyMedium)},textStyle=MaterialTheme.typography.bodyMedium,shape=RoundedCornerShape(14.dp))
            FilterChip(selected=failedOnly,onClick={failedOnly=!failedOnly},label={Text("실패만")})
        }
        val pull=androidx.compose.material3.pulltorefresh.rememberPullToRefreshState();val pullScope=rememberCoroutineScope()
        PullToRefreshBox(isRefreshing=false,onRefresh={if(canRefresh)refresh();pullScope.launch{pull.animateToHidden()}},modifier=Modifier.weight(1f),state=pull) {
        LazyColumn(Modifier.fillMaxSize()){
            if(!refreshing && (reapply && m.reapplyHistoryFailed ||
                !reapply && m.historyReadFailed && m.canOperate))item("history-read-failed"){
                Column(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text(if(reapply)"재적용 기록을 읽지 못했어요." else "사용 기록을 확인하지 못했어요.",
                        color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick=refresh,enabled=canRefresh,modifier=Modifier.heightIn(min=48.dp)){Text("다시 확인")}
                }
            }
            if(!reapply)item("explanation"){Text(if(m.historyView==HistoryView.APPS)"최근 위치를 쓴 앱이에요. 시스템 서비스까지 보려면 ‘전체 위치 사용’을 누르세요." else "시스템 서비스까지 포함한 위치 사용 기록이에요. 파란 위치 표시가 뜬 것과는 다를 수 있어요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
            if(reapply){
                m.reapplySummary?.takeIf{it.count>0||m.reapplyHistory.isNotEmpty()}?.let{summary->item("reapply-summary"){ReapplySummaryCard(summary)}}
                val q=reapplyQuery.trim()
                val retired=m.entries.filter{it.locationRetired&&!it.enabled&&!failedOnly&&(q.isEmpty()||it.label.contains(q,true)||it.identity.packageName.contains(q,true))}
                if(retired.isNotEmpty())item("location-retired"){
                    Column(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Text("관리 목록에서 제외한 앱",style=MaterialTheme.typography.titleSmall)
                        Text(retired.joinToString(" · "){it.label},translate=false,style=MaterialTheme.typography.bodyMedium)
                        Text("업데이트 후 위치 권한 요청이 없어졌어요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val rows=m.reapplyHistory.filter{(!failedOnly||!it.success)&&(q.isEmpty()||reapplyLabel(it).contains(q,true)||it.packageName.contains(q,true))}
                if(m.reapplyHistory.isEmpty()&&!m.reapplyHistoryFailed&&!m.reapplyHistoryLoading)item("reapply-empty"){Text("아직 재적용 기록이 없어요.",Modifier.fillMaxWidth().padding(vertical=24.dp),color=MaterialTheme.colorScheme.onSurfaceVariant)}
                else if(rows.isEmpty()&&!m.reapplyHistoryFailed&&!m.reapplyHistoryLoading)item("reapply-none"){Text("조건에 맞는 기록이 없어요.",Modifier.fillMaxWidth().padding(vertical=24.dp),color=MaterialTheme.colorScheme.onSurfaceVariant)}
                items(rows.sortedByDescending{it.at},key={it.id}){item->
                    val label=reapplyLabel(item)
                    // Like the location tab: a registered app opens its detail page (Back returns here).
                    val registered=m.entries.any{it.enabled&&it.identity.packageName==item.packageName}
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled=registered&&!m.busy,onClickLabel=UiText.text(LocalContext.current,"앱 정보 보기")){select(item.packageName)}.padding(vertical=14.dp,horizontal=4.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Text(label,translate=false,style=MaterialTheme.typography.titleSmall)
                        Text("${UiText.text(LocalContext.current,if(item.success)"재적용 완료" else "재적용 실패")} · ${UiText.text(LocalContext.current,item.source.label)} · ${UiText.text(LocalContext.current,accessAge(item.at))}",style=MaterialTheme.typography.bodySmall,color=if(item.success)MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                    }
                    HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=0.35f))
                }
            }else{
            if(m.historyApps.isEmpty()&&!m.loadingApps&&m.historyAvailable&&!m.historyReadFailed)item(key="location-empty"){Text("최근 위치 사용 기록이 없어요.",Modifier.fillMaxWidth().padding(vertical=24.dp),color=MaterialTheme.colorScheme.onSurfaceVariant)}
            items(m.historyApps,key={it.packageName}){a->
            val status=m.historyStatus(a)
            val applied=m.entries.any{it.enabled&&it.identity.packageName==a.packageName&&it.state==TargetState.APPLIED&&it.settlingVerified}
            val blue by animateFloatAsState(if(applied)0f else 1f,label="history dot")
            val dotColor=if(a.indicatorHint==FineIndicatorHint.SENSITIVE&&HistoryPolicy.relevant(a,emptySet()))DotBlue else MaterialTheme.colorScheme.onSurfaceVariant
            val needs=m.entries.any{it.identity.packageName==a.packageName&&it.enabled&&it.state in listOf(TargetState.NEEDS_REAPPLY_UPDATE,TargetState.NEEDS_REAPPLY_BOOT,TargetState.NEEDS_REAPPLY_POLICY)}
            // The whole row opens the app's detail page; the ripple shows the tap.
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled=!m.busy,onClickLabel=UiText.text(LocalContext.current,"앱 정보 보기")){select(a.packageName)}.padding(vertical=14.dp,horizontal=4.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                Box(Modifier.size(18.dp),contentAlignment=Alignment.Center){Box(Modifier.size(8.dp).alpha(blue).background(dotColor,CircleShape));if(applied)Text("✓",color=MaterialTheme.colorScheme.onSurface)}
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){
                    Text(a.label,translate=false,style=MaterialTheme.typography.titleSmall)
                    Text("${UiText.text(LocalContext.current,accessAge(a.access.latest))} 위치를 사용했어요 · ${UiText.text(LocalContext.current,if(a.access.fine!=null&&a.access.fine==a.access.latest)"정확한 위치" else "대략적인 위치")}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(if(applied&&m.connected&&a.packageName in m.freshPackages)"bluedotOFF 적용 중 ✓" else status,style=MaterialTheme.typography.bodySmall,color=if(applied)MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if(m.canActFromHistory(a)&&!applied)TextButton(onClick={hide(a.packageName)},enabled=m.canOperate&&!m.busy){Text(if(needs)"재적용" else "숨기기")}
                else Text("›",color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=0.35f))
            }
            }
        }
        }
    }
}
@Composable private fun DetailScreen(m:UiModel,hide:(String)->Unit,restore:(String)->Unit,open:()->Unit,back:()->Unit={},exclude:(String)->Unit={},resume:(String)->Unit={}) {
    val e=m.entries.lastOrNull{it.identity.packageName==m.selected}
    val s=m.candidates.firstOrNull{it.identity.packageName==m.selected}
    val pkg=m.selected ?: ""
    val grouped=e?.groupIdentities?.isNotEmpty()==true
    var excludeConfirm by remember(pkg){mutableStateOf(false)}
    var resumeConfirm by remember(pkg){mutableStateOf(false)}
    val managementTitle=m.selectionGroup(pkg).distinct().map{p->m.entries.firstOrNull{it.identity.packageName==p}?.label?:p}.joinToString(" · ")
    val canExclude=e?.let{ManagementExclusion.canExclude(it)&&!m.busy}==true
    if(excludeConfirm)PanelAlert(onDismissRequest={excludeConfirm=false},title={Text("관리에서 제외할까요?")},text={Text("$managementTitle 앱을 관리 목록에서 제외해요. 권한은 바뀌지 않고 원래 기록과 잠금은 보관돼요. 복원이 완료된 것으로 확인되는 건 아니에요.",Modifier.verticalScroll(rememberScrollState()))},confirmButton={DialogAction(enabled=canExclude,onClick={excludeConfirm=false;exclude(pkg)}){Text("제외")}},dismissButton={DialogCancel(onClick={excludeConfirm=false}){Text("취소")}})
    if(resumeConfirm)PanelAlert(onDismissRequest={resumeConfirm=false},title={Text("다시 관리할까요?")},text={Text("${managementTitle}의 관리 제외를 해제해요. 원래 기록을 보관하고 현재 상태를 다시 확인해요. 이 버튼 자체는 권한을 바꾸지 않아요.",Modifier.verticalScroll(rememberScrollState()))},confirmButton={DialogAction(enabled=!m.busy,onClick={resumeConfirm=false;resume(pkg)}){Text("다시 관리")}},dismissButton={DialogCancel(onClick={resumeConfirm=false}){Text("취소")}})
    val changedSinceVerification=e?.state==TargetState.APPLIED&&e.enabled&&s!=null&&s.bit!=0&&pkg in m.freshPackages&&!m.loadingDetail
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top=8.dp,bottom=60.dp),verticalArrangement=Arrangement.spacedBy(20.dp)) {
        BackLink(back)
        AppIcon(pkg,s?.label?:e?.label?:"앱",72)
        Text(s?.label?:e?.label?:"앱 정보를 확인해 주세요",translate=s==null&&e==null,style=MaterialTheme.typography.headlineLarge.copy(lineBreak=androidx.compose.ui.text.style.LineBreak.Heading))
        Text(if(e?.managementExcluded==true)"관리에서 제외됨" else if(changedSinceVerification&&e?.restoreRequested!=true)"재적용 필요" else e?.let{m.status(it)}?:"bluedotOFF 미적용",style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.onSurface)
        if(e?.restoreRequested==true)Text("복원 요청이 남아 있어요",style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.error)
        if(e?.managementExcluded==true){Text("관리에서 제외된 상태예요. 권한은 바뀌지 않았고 원래 기록과 잠금이 보관돼요. 원래 상태로 복원됐는지는 확인되지 않았어요.",style=MaterialTheme.typography.bodyMedium);Secondary("다시 관리",{resumeConfirm=true},enabled=!m.busy)}
        // A locked restore retry uses current comparisons; the original record is never discarded or relearned.
        e?.takeUnless{it.managementExcluded}?.reviewReason()?.let { reason ->
            val neutral = e.state == TargetState.FAILED_SAFE || e.error.isBlank()
            Surface(shape=RoundedCornerShape(16.dp),color=if(neutral)MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.errorContainer) {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    if(e.state==TargetState.FAILED_ROLLBACK)Text("이전 작업에서 저장된 내용",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onErrorContainer)
                    Text(reason,color=if(neutral)MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
        if(e?.managementExcluded!=true&&e?.enabled==true&&e.state==TargetState.FAILED_ROLLBACK)Text("이전 작업 결과를 확인하지 못해 변경을 잠갔어요. 현재 상태를 확인해 조건이 맞을 때만 원래 상태로 복원할 수 있어요. 앱 데이터를 지우거나 bluedotOFF를 삭제하지 마세요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        else if(e?.managementExcluded!=true&&e?.enabled==true&&e.state==TargetState.NEEDS_REVIEW)Text("안전을 위해 이 앱은 더 바꾸지 않도록 잠가 두었어요. 원래 상태 기록은 그대로 있어요. 앱 데이터를 지우거나 bluedotOFF를 삭제하지 말고, 설정 → 진단 정보 복사 및 보내기로 알려주세요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(e?.managementExcluded!=true&&e?.state==TargetState.FAILED_ROLLBACK)Text(lockedRestoreExplanation(e,s?.takeIf{pkg in m.freshPackages&&!m.loadingDetail&&!m.busy&&m.canOperate&&m.gate==Gate.READY},app.bluedotoff.adb.LocalAdbSession.diagnosticFirmwareKey),style=MaterialTheme.typography.bodyMedium)
        HorizontalDivider()
        Text("위치 권한",style=MaterialTheme.typography.labelLarge)
        Text(if(s==null)"기기를 연결하면 현재 상태를 확인할 수 있어요." else if(grouped&&!s.fineDeclared)"이 앱은 위치 권한을 직접 요청하지 않고, 묶음의 표시 설정을 함께 써요." else if(!s.fineGranted)"정확한 위치 허용 안 됨" else if(s.backgroundGranted)"정확한 위치 · 항상 허용" else "정확한 위치 · 사용 중 허용",style=MaterialTheme.typography.bodyLarge)
        if(e!=null)Text("최근 작업  ${DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(e.lastVerifiedTime))}",color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
        if(e?.originalBit==0)Text("등록할 때부터 표시가 꺼져 있던 앱이에요. 복원해도 꺼진 상태 그대로예요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(grouped)Text("공유 앱 묶음 · 함께 숨기고 함께 복원해요.",style=MaterialTheme.typography.bodyMedium)
        val blocked=s?.takeIf{!it.safe()&&!grouped}?.blockReason()
        if(blocked!=null)Text(blocked,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(e?.managementExcluded==true)Unit
        else if(!m.canOperate)Primary("연결 설정 열기",open)
        else if(e?.state==TargetState.FAILED_ROLLBACK)Secondary("원래 표시 상태로 복원",{restore(pkg)},enabled=detailLockedRestore(m,pkg,app.bluedotoff.adb.LocalAdbSession.diagnosticFirmwareKey)!=null)
        else if(e?.state in listOf(TargetState.SHARED_UID_CHANGED,TargetState.NEEDS_REVIEW))Text("안전한지 다시 확인해야 해서 더 이상 바꾸지 않았어요. 도움말의 복구 안내를 확인해 주세요.",color=MaterialTheme.colorScheme.error)
        else {
            if(m.loadingDetail)LinearProgressIndicator(Modifier.fillMaxWidth())
            val verifiedApplied=e?.let{it.enabled&&it.state==TargetState.APPLIED&&it.settlingVerified}==true&&!changedSinceVerification
            if(!verifiedApplied)Primary(if(e?.state==TargetState.INACTIVE_INSTALL)"새로 등록 · bluedotOFF 적용" else if(e?.enabled==true)"bluedotOFF 재적용" else "bluedotOFF 적용",{hide(pkg)},enabled=s!=null&&blocked==null&&pkg.isNotBlank()&&!m.loadingDetail&&!verifiedApplied)
            if(e?.enabled==true)Secondary(if(grouped)"묶음 원래 상태로 복원" else "원래 표시 상태로 복원",{restore(pkg)},enabled=s!=null&&blocked==null&&!m.loadingDetail)
        }
        if(canExclude)Secondary("관리에서 제외",{excludeConfirm=true},enabled=!m.busy)
        Text("위치 권한이나 앱의 사용 기록은 바꾸지 않아요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        var advanced by remember { mutableStateOf(false) }
        InlineLink(if(advanced)"상세 정보 접기" else "고급 정보"){advanced=!advanced}
        if(advanced)Text("Package: $pkg\nUID: ${s?.identity?.uid?:e?.identity?.uid?:"미확인"}\n${m.compatibility}\n원본 표시 bit: ${e?.originalBit?:"등록 전"}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(advanced&&e!=null)Text(singleRestoreComparison(e,s?.takeIf{pkg in m.freshPackages&&!m.loadingDetail},app.bluedotoff.adb.LocalAdbSession.diagnosticFirmwareKey),translate=false,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun ReapplyScreen(m:UiModel,apply:()->Unit,open:()->Unit,select:(String)->Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top=22.dp,bottom=48.dp),verticalArrangement=Arrangement.spacedBy(20.dp)) {
        Text("숨김 다시 적용",style=MaterialTheme.typography.headlineLarge)
        Text("등록 앱을 하나씩 다시 확인해요. 바꿀 수 없는 앱은 건너뛰고, 결과는 위쪽에 보여드려요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        m.registeredDisplayEntries.filter{it.enabled}.forEach { e->AppRow(e.identity.packageName,e.label,m.status(e),{select(e.identity.packageName)}) }
        Text(if(m.connected)"기기 연결 확인됨" else "기기 연결 필요",style=MaterialTheme.typography.titleSmall)
        if(m.canOperate)Primary("모두 재적용",apply,enabled=m.entries.any{it.enabled})else Primary("연결 설정 열기",open)
        Text("백그라운드 감시를 쓰지 않으면 재부팅이나 업데이트 때 저절로 설정을 바꾸지는 않아요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Third-party notices bundled in assets/licenses (Apache-2.0 asks distributions to include them). */
@Composable private fun OpenSourceLicenses(close:()->Unit) {
    val context=LocalContext.current
    val items=remember{listOf(
        Triple("AOSP ADB (pairing)","Apache License 2.0","licenses/AOSP-ADB-NOTICE.txt"),
        Triple("BoringSSL","Apache License 2.0","licenses/BoringSSL-LICENSE.txt"),
        Triple("fiat-crypto","Apache License 2.0","licenses/Fiat-Crypto-LICENSE.txt"),
        Triple("Shizuku API","MIT License","licenses/Shizuku-API-LICENSE.txt")
    ).map{(name,license,path)->Triple(name,license,runCatching{context.assets.open(path).bufferedReader().use{it.readText()}}.getOrDefault(""))}}
    var open by remember{mutableStateOf<String?>(null)}
    PanelAlert(onDismissRequest=close,title={Text("오픈소스 라이선스")},confirmButton={DialogAction(onClick=close){Text("닫기")}},text={
        Column(Modifier.heightIn(max=480.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("bluedotOFF는 아래 오픈소스를 사용해요. AndroidX와 Kotlin 표준 라이브러리도 Apache License 2.0으로 배포돼요.",style=MaterialTheme.typography.bodySmall)
            items.forEach{(name,license,body)->
                TextButton(onClick={open=if(open==name)null else name}){Text("$name · $license",translate=false)}
                if(open==name)Text(body,translate=false,style=MaterialTheme.typography.bodySmall.copy(fontFamily=androidx.compose.ui.text.font.FontFamily.Monospace))
            }
        }
    })
}

@Composable private fun UninstallJournalAlert(dismiss:()->Unit){
    PanelAlert(onDismissRequest=dismiss,title={Text("복원 기록을 확인하지 못했어요")},
        text={Text("앱 데이터를 지우거나 앱을 삭제하지 마세요. 기록이 사라지면 숨긴 앱을 원래대로 되돌릴 수 없어요. 설정 → 진단 정보 복사 및 보내기로 알려주세요.",Modifier.verticalScroll(rememberScrollState()))},
        confirmButton={DialogAction(onClick=dismiss){Text("확인")}})
}

@Composable private fun UninstallExclusionAlert(m:UiModel,dismiss:()->Unit,openExcluded:()->Unit){
    val count=m.excludedBeforeUninstall
    PanelAlert(onDismissRequest=dismiss,title={Text("앱 삭제 전 복원")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("관리에서 제외한 앱 ${count}개의 복원을 먼저 확인해 주세요.")
            Text("‘제외한 앱’에서 상태를 확인하고 필요한 앱은 ‘다시 관리’를 눌러 주세요. 다시 관리해도 바로 복원되지는 않아요.")
            Text(if(m.managedRestoreCount>0)"아직 bluedotOFF를 삭제하지 마세요. 다른 앱은 홈의 ‘앱 복원’에서 복원할 수 있어요." else "아직 bluedotOFF를 삭제하지 마세요.")
        }},
        confirmButton={DialogAction(onClick={dismiss();openExcluded()}){Text("제외한 앱 보기")}},
        dismissButton={DialogCancel(onClick=dismiss){Text("취소")}})
}

@Composable private fun SettingsScreen(m:UiModel,scroll:androidx.compose.foundation.ScrollState,notificationChanged:(Boolean)->Unit,open:()->Unit,refresh:()->Unit,help:()->Unit,wirelessExit:()->Unit,managementChanged:(Boolean)->Unit,removeManagementPermission:()->Unit,scopeChange:()->Unit,openShow:()->Unit={},beforeUninstall:()->Unit={},copyDiagnostics:()->Unit={},autoReapplyChanged:(Boolean)->Unit={},backgroundWatchChanged:(Boolean)->Unit={},openDeveloperOptions:()->Unit={},openBattery:(Boolean)->Unit={},updateCheckChanged:(Boolean)->Unit={},checkUpdateNow:()->Unit={},openUpdate:(String)->Unit={},pcStart:()->Unit={},wifiSetup:()->Unit={},watchAfterUsb:()->Unit={},useShizuku:()->Unit={},openExcluded:()->Unit={},dismissUpgrade:()->Unit={}) {
    var uninstallConfirm by remember{mutableStateOf(false)}
    val toRestore=m.outstandingBeforeUninstall
    val dismissUninstall={uninstallConfirm=false}
    if(uninstallConfirm&&m.journalProblem)UninstallJournalAlert(dismissUninstall)
    else if(uninstallConfirm&&m.excludedBeforeUninstall>0)UninstallExclusionAlert(m,dismissUninstall,openExcluded)
    else if(uninstallConfirm){
        // Always start a new five-second countdown after returning from either blocking condition.
        var wait by remember(toRestore){mutableStateOf(5)}
        LaunchedEffect(toRestore){while(wait>0){kotlinx.coroutines.delay(1000);wait--}}
        PanelAlert(onDismissRequest=dismissUninstall,title={Text("앱 삭제 전 복원")},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(if(toRestore>0)"등록한 ${toRestore}개 앱을 모두 원래 표시 상태로 되돌리고, 백그라운드 감시와 무선 디버깅 자동 관리를 꺼요." else "되돌릴 앱은 없어요. 백그라운드 감시와 무선 디버깅 자동 관리를 꺼요.")
                Text(if(m.shizuku)"끝나면 bluedotOFF를 삭제해도 되는지 알려드려요. Shizuku가 쓰는 USB 디버깅과 무선 디버깅은 그대로 둬요." else if(m.autoPermission)"모두 되돌리면 USB 디버깅과 무선 디버깅도 꺼요. 끝나면 bluedotOFF를 삭제해도 되는지 알려드려요." else "끝나면 bluedotOFF를 삭제해도 되는지 알려드려요. USB 디버깅과 무선 디버깅은 그다음 개발자 옵션에서 직접 꺼주세요.")}},
            confirmButton={DialogAction(onClick={uninstallConfirm=false;beforeUninstall()},enabled=wait==0&&!m.busy){Text(if(wait>0)"복원 시작 (${wait})" else "복원 시작")}},
            dismissButton={DialogCancel(onClick=dismissUninstall){Text("취소")}})
    }
    val context=LocalContext.current
    var autoConsent by remember{mutableStateOf(false)}
    var watchConsent by remember{mutableStateOf(false)}
    // Turning it off while the watch runs only loses the automatic restart after a reboot or update (owner 2026-10-21).
    var watchAutoOff by remember{mutableStateOf(false)}
    if(watchAutoOff)PanelAlert(onDismissRequest={watchAutoOff=false},title={Text("무선 디버깅 자동 관리")},
        text={Text("끄면 재부팅이나 업데이트 뒤 백그라운드 감시가 자동으로 다시 켜지지 않아요. 그때는 Wi-Fi에서 무선 디버깅을 켜고 bluedotOFF를 열어야 해요.")},
        confirmButton={DialogAction(onClick={watchAutoOff=false;managementChanged(false)}){Text("끄기")}},
        dismissButton={DialogCancel(onClick={watchAutoOff=false}){Text("취소")}})
    // Turning automatic management on while the watch runs (owner 2026-10-21): it needs one wireless pairing first.
    var watchAutoOn by remember{mutableStateOf(false)}
    if(watchAutoOn)PanelAlert(onDismissRequest={watchAutoOn=false},title={Text("무선 디버깅 자동 관리")},
        text={Text(if(m.paired)"백그라운드 감시를 쓰는 동안에는 평소에 무선 디버깅을 켜지 않아요. 재부팅이나 업데이트 뒤 감시를 다시 켤 때만 잠깐 켜요."
            else "자동 관리를 쓰려면 Wi-Fi에서 무선 디버깅으로 한 번 연결(페어링)해야 해요. Wi-Fi가 있을 때 연결 준비를 마치면 켤 수 있어요.")},
        confirmButton={DialogAction(onClick={watchAutoOn=false;if(m.paired)managementChanged(true) else wifiSetup()}){Text(if(m.paired)"켜기" else "Wi-Fi로 연결하기")}},
        dismissButton={DialogCancel(onClick={watchAutoOn=false}){Text(if(m.paired)"취소" else "닫기")}})
    // With USB debugging off the switch explains first and turns on only once it is on (owner 2026-10-22).
    var usbNeeded by remember{mutableStateOf(false)}
    if(usbNeeded)PanelAlert(onDismissRequest={usbNeeded=false},title={Text(if(m.shizuku)"디버깅이 필요해요" else "USB 디버깅이 필요해요")},text={Text(if(m.shizuku)"Shizuku 방식의 백그라운드 감시에는 USB 디버깅이나 무선 디버깅 중 하나가 필요해요. 둘 다 꺼지면 감시가 멈춰요. 개발자 옵션에서 하나를 켜고 돌아오면 시작할 수 있어요." else "백그라운드 감시는 USB 디버깅으로 동작해요. 개발자 옵션에서 ‘USB 디버깅’을 켜고 돌아오면 감시가 켜져요.")},
        confirmButton={DialogAction(onClick={usbNeeded=false;watchAfterUsb()}){Text(if(m.shizuku)"디버깅 설정 열기" else "USB 디버깅 켜러 가기")}},dismissButton={DialogCancel(onClick={usbNeeded=false}){Text("취소")}})
    if(watchConsent)WatchRiskDialog({watchConsent=false;if(m.watchDebuggingReady)backgroundWatchChanged(true) else usbNeeded=true},{watchConsent=false},shizuku=m.shizuku)
    var advancedSettings by rememberSaveable{mutableStateOf(false)}
    BackHandler(enabled=advancedSettings&&!m.busy){advancedSettings=false}
    val appearance=LocalAppearance.current
    var themePicker by rememberSaveable { mutableStateOf(false) }
    if(themePicker && appearance!=null)ThemePickerDialog(appearance){themePicker=false}
    var showCoffee by rememberSaveable { mutableStateOf(false) }
    if(showCoffee) CoffeeDialog(CoffeeEntry.current) { showCoffee=false }
    var showLicenses by rememberSaveable{mutableStateOf(false)}
    if(showLicenses)OpenSourceLicenses{showLicenses=false}
    if(autoConsent)PanelAlert(onDismissRequest={autoConsent=false},title={Text("무선 디버깅 자동 관리")},text={Text("bluedotOFF를 쓰는 동안만 무선 디버깅을 켜 두고, 앱을 나가면 잠시 후 꺼요. 이를 위해 시스템 설정 변경 권한을 처음 한 번 받고, 무선 디버깅을 켜고 끄는 데, 페어링이 7일 뒤 저절로 풀리지 않게 하는 데, ‘앱 삭제 전 복원’으로 모든 앱을 되돌린 뒤 USB·무선 디버깅을 끄는 데만 써요. 이 7일 만료 설정은 이 폰에서 디버깅을 허락한 PC에도 똑같이 적용되고, 자동 관리를 끄면 원래대로 돌아가요. 다른 무선 디버깅 연결도 함께 끊길 수 있어요.")},confirmButton={DialogAction(onClick={autoConsent=false;managementChanged(true)}){Text("자동 관리 사용")}},dismissButton={DialogCancel(onClick={autoConsent=false}){Text("취소")}})
    @Composable fun LinkRow(label:String,detail:String="",marker:String="›",onClick:()->Unit){
        Row(Modifier.fillMaxWidth().heightIn(min=52.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick=onClick).padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
            ActionLabel(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyLarge)
            if(detail.isNotEmpty())Text(detail,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,translate=false)
            Text(marker,Modifier.padding(start=12.dp),style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,translate=false)
        }
    }
    // A group title sits close to its first item: the page's 22 dp gap is shared with the item below. Lines only between
    // groups, not between the items of a group (Android settings guideline; owner 2026-10-22 chose this over cards).
    // Blue text is for things to tap (owner 2026-10-22): titles use the plain text color, and a larger size.
    @Composable fun SettingsGroup(title:String)=Text(title,Modifier.padding(top=6.dp).semantics{heading()},
        style=MaterialTheme.typography.titleMedium.copy(fontWeight=androidx.compose.ui.text.font.FontWeight.Bold),
        color=MaterialTheme.colorScheme.onSurfaceVariant)
    Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(bottom=48.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
        Text("설정",Modifier.heightIn(min=48.dp).semantics{heading()},style=pageTitle())
        SettingsGroup("적용")
        // One line when both fit; otherwise the scope goes under the title instead of squeezing it (long languages).
        FlowRow(Modifier.fillMaxWidth().heightIn(min=48.dp).clip(RoundedCornerShape(12.dp))
            .clickable(enabled=!m.busy,role=androidx.compose.ui.semantics.Role.Button,onClick=scopeChange),
            horizontalArrangement=Arrangement.SpaceBetween,verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text("선택할 수 있는 앱",Modifier.align(Alignment.CenterVertically).padding(end=12.dp),style=MaterialTheme.typography.titleMedium)
            // Keep the value and title in one accessible target.
            // "›" like Home's "기록 보기 ›" says it opens something; it replaced the "…을 누르면" hint (owner 2026-10-22).
            val scopeColor=if(m.busy)MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
            Row(Modifier.align(Alignment.CenterVertically).heightIn(min=48.dp).clip(RoundedCornerShape(12.dp))
                .padding(start=8.dp),verticalAlignment=Alignment.CenterVertically){
                Text(m.applicationScope.listLabel,style=MaterialTheme.typography.bodyLarge,color=scopeColor)
                Text(" ›",style=MaterialTheme.typography.bodyLarge,color=scopeColor,translate=false)
            }
        }
        ActionLabel(if(m.applicationScope==ApplicationScope.NORMAL)"위치 설정을 따로 쓰는 앱만 선택해요. 조건을 통과한 기본 설치 앱도 포함해요." else "공유 앱과 핵심 시스템 앱도 목록에 보여줘요.",style=MaterialTheme.typography.bodySmall.copy(lineBreak=LineBreak.Heading))
        if(m.applicationScope!=ApplicationScope.NORMAL)ActionLabel("묶인 앱은 함께 바뀌어요. 시스템 앱을 고르면 다른 기능의 위치 표시도 달라질 수 있어요.",style=MaterialTheme.typography.bodySmall.copy(lineBreak=LineBreak.Heading))
        if(m.scopePending)Text("범위 변경이 완료되지 않았어요. 제외되는 앱을 복원해야 범위를 낮출 수 있어요.",color=MaterialTheme.colorScheme.error)
        HorizontalDivider()
        SettingsGroup("자동 관리")
        Row(Modifier.heightIn(min=48.dp).toggleable(value=m.autoReapply,role=androidx.compose.ui.semantics.Role.Switch,onValueChange=autoReapplyChanged),verticalAlignment=Alignment.CenterVertically){ActionLabel("앱을 열 때 자동 재적용",Modifier.weight(1f).padding(end=8.dp),style=MaterialTheme.typography.titleMedium.copy(lineBreak=LineBreak.Heading));Switch(checked=m.autoReapply,onCheckedChange=null)}
        Text("bluedotOFF를 열면 다시 나타난 파란 점을 자동으로 숨겨요. 무선 디버깅 자동 관리나 백그라운드 감시가 켜져 있어야 해요.",style=MaterialTheme.typography.bodySmall)
        // Third section (owner request): the first switch-on shows the risks with a 5-second wait.
        Row(Modifier.heightIn(min=48.dp).toggleable(value=m.backgroundWatch,enabled=!m.busy,role=androidx.compose.ui.semantics.Role.Switch,onValueChange={if(it&&!m.watchAcknowledged)watchConsent=true else if(it&&!m.watchDebuggingReady)usbNeeded=true else backgroundWatchChanged(it)}),verticalAlignment=Alignment.CenterVertically){ActionLabel("백그라운드 감시",Modifier.weight(1f).padding(end=8.dp),style=MaterialTheme.typography.titleMedium.copy(lineBreak=LineBreak.Heading));Switch(checked=m.backgroundWatch,onCheckedChange=null,enabled=!m.busy)}
        Text(if(m.shizuku)"Shizuku 방식에서는 USB 디버깅이나 무선 디버깅 중 하나를 켜 두면 bluedotOFF를 열지 않아도 숨김이 풀린 앱을 감지하는 대로 다시 적용해요. 둘 다 끄면 감시가 멈춰요." else "USB 디버깅을 켜 두면 bluedotOFF를 열지 않아도 숨김이 풀린 앱을 감지하는 대로 다시 적용해요.",style=MaterialTheme.typography.bodySmall)
        Text("감시가 켜져 있으면 약 15분마다 연결을 확인하도록 예약해요. 절전 중에는 늦어질 수 있어요.",style=MaterialTheme.typography.bodySmall)
        if(m.backgroundWatch&&!m.watchDebuggingReady)OutlinedButton(onClick=openDeveloperOptions,modifier=Modifier.heightIn(min=48.dp)){Text(if(m.shizuku)"USB 또는 무선 디버깅 켜기" else "USB 디버깅 켜러 가기")}
        val notifyOn=m.notifications&&m.reapplyNotify
        Row(Modifier.heightIn(min=48.dp).toggleable(value=notifyOn,role=androidx.compose.ui.semantics.Role.Switch,onValueChange=notificationChanged),verticalAlignment=Alignment.CenterVertically){ActionLabel("재적용 알림",Modifier.weight(1f).padding(end=8.dp),style=MaterialTheme.typography.titleMedium.copy(lineBreak=LineBreak.Heading));Switch(checked=notifyOn,onCheckedChange=null)}
        Text("휴대폰 재시작이나 앱 업데이트로 숨김이 풀리면 알려드려요. 절전 모드에서는 알림이 오지 않을 수 있어요.",style=MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        SettingsGroup("연결")
        // 1.3.6 (issue #10): how the background watch is started; the blue name opens the switch, like the scope name.
        var methodDialog by remember{mutableStateOf(false)}
        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text("연결 방식",Modifier.align(Alignment.CenterVertically).padding(end=12.dp),style=MaterialTheme.typography.titleMedium)
            val methodColor=if(m.busy)MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
            Row(Modifier.align(Alignment.CenterVertically).heightIn(min=48.dp).clip(RoundedCornerShape(12.dp))
                .clickable(enabled=!m.busy,role=androidx.compose.ui.semantics.Role.Button,onClick={methodDialog=true}).padding(start=8.dp),verticalAlignment=Alignment.CenterVertically){
                Text(if(m.shizuku)"Shizuku" else if(m.pcOnly)"PC로 시작" else "bluedotOFF 직접 연결",style=MaterialTheme.typography.bodyLarge,color=methodColor,translate=!m.shizuku)
                Text(" ›",style=MaterialTheme.typography.bodyLarge,color=methodColor,translate=false)
            }
        }
        if(m.shizuku&&m.shizukuIssue.isNotEmpty())Text(m.shizukuIssue,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
        if(methodDialog)PanelAlert(onDismissRequest={methodDialog=false},title={Text("연결 방식")},
            text={Text(when{m.shizuku->"지금은 Shizuku로 백그라운드 감시를 시작해요. 이 방식은 Wi-Fi 없이 동작해요. 감시 중에는 USB 디버깅이나 무선 디버깅 중 하나를 켜 두세요. 둘 다 끄면 감시가 멈추며 다른 연결 방식으로 자동 전환하지 않아요. bluedotOFF 직접 연결로 바꾸려면 Wi-Fi에서 무선 디버깅 연결을 마쳐야 해요."
                m.shizukuInstalled->"Shizuku로 바꾸면 Wi-Fi 연결 없이 백그라운드 감시를 시작해요. 감시 중에는 USB 디버깅이나 무선 디버깅 중 하나를 켜 두세요. 둘 다 끄면 감시가 멈추고 다른 연결 방식으로 자동 전환하지 않아요. 업데이트 뒤 Shizuku가 켜져 있으면 감시를 다시 시작해요."
                else->"Shizuku를 설치하면 Shizuku로 백그라운드 감시를 시작할 수 있어요. 감시 중에는 USB 디버깅이나 무선 디버깅 중 하나를 켜 두세요. 둘 다 끄면 감시가 멈추며 다른 연결 방식으로 자동 전환하지 않아요. Shizuku를 켜면 업데이트 뒤 감시를 다시 시작해요."})},
            confirmButton={when{
                m.shizuku->DialogAction(onClick={methodDialog=false;wifiSetup()}){Text("bluedotOFF 직접 연결로 바꾸기")}
                m.shizukuInstalled->DialogAction(onClick={methodDialog=false;useShizuku()}){Text("Shizuku로 바꾸기")}
                else->DialogAction(onClick={methodDialog=false}){Text("닫기")}}},
            dismissButton={if(m.shizuku||m.shizukuInstalled)DialogCancel(onClick={methodDialog=false}){Text("취소")}})
        if(!m.shizuku||m.autoManagement){
        Row(Modifier.heightIn(min=48.dp).toggleable(value=m.autoManagement,enabled=!m.busy||(m.autoManagement&&!m.autoReapplying),role=androidx.compose.ui.semantics.Role.Switch,onValueChange={if(m.backgroundWatch){if(it)watchAutoOn=true else watchAutoOff=true} else if(it)autoConsent=true else managementChanged(false)}),verticalAlignment=Alignment.CenterVertically){ActionLabel("무선 디버깅 자동 관리",Modifier.weight(1f).padding(end=8.dp),style=MaterialTheme.typography.titleMedium.copy(lineBreak=LineBreak.Heading));Switch(checked=m.autoManagement,onCheckedChange=null,enabled=!m.busy||(m.autoManagement&&!m.autoReapplying))}
        Text(when{!m.backgroundWatch->"앱을 사용하는 동안 연결을 유지하고, 앱을 나가면 잠시 후 무선 디버깅을 꺼요.";m.shizuku->"Shizuku로 시작해요. 감시 중에는 USB 디버깅 또는 무선 디버깅 중 하나가 켜져 있어야 해요. 둘 다 끄면 감시가 멈춰요.";m.pcOnly->"PC에서 시작했어요. 재부팅이나 업데이트 뒤에는 PC에서 시작 명령을 다시 실행해주세요.";m.autoManagement->"백그라운드 감시를 쓰는 동안에는 평소에 무선 디버깅을 켜지 않아요. 재부팅이나 업데이트 뒤 감시를 다시 켤 때만 잠깐 켜요.";else->"백그라운드 감시를 다시 켜려면 Wi-Fi에 연결하고 무선 디버깅을 직접 켠 뒤 앱을 열어주세요."},style=MaterialTheme.typography.bodySmall)
        }
        if(!m.backgroundWatch && m.autoManagement && m.autoPermission && !m.shizuku && !m.pcOnly &&
            !m.watchRunning && android.os.Build.VERSION.SDK_INT>=34 && m.automaticReady){
            Text("감시를 끈 상태에서도 Wi-Fi에 연결하면 위젯의 새로고침으로 한 번씩 확인할 수 있어요.", style=MaterialTheme.typography.bodySmall)
        }
        // Only while it is actually connected over wireless debugging (owner 2026-10-21: shown with it off).
        if(!m.autoManagement&&!m.backgroundWatch&&m.connected){
            Text("작업이 끝나면 무선 디버깅을 꺼두세요. 적용 상태와 복원 기록은 유지돼요.",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick=wirelessExit,enabled=!m.busy){Text("무선 디버깅 끄기")}
        }
        val batteryOn=m.batteryUnrestricted==true
        Row(Modifier.heightIn(min=48.dp).toggleable(value=batteryOn,enabled=!m.busy&&m.batteryUnrestricted!=null,role=androidx.compose.ui.semantics.Role.Switch,onValueChange=openBattery),verticalAlignment=Alignment.CenterVertically){Text(BatteryOptimization.TITLE,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium);Switch(checked=batteryOn,onCheckedChange=null,enabled=!m.busy&&m.batteryUnrestricted!=null)}
        Text(BatteryOptimization.DESCRIPTION,style=MaterialTheme.typography.bodySmall)
        if(batteryOn)Text("끄려면 앱 정보 → 배터리에서 ‘최적화’를 선택해주세요.",style=MaterialTheme.typography.bodySmall)
        if(m.batteryUnrestricted==null)TextButton(onClick={openBattery(false)},enabled=!m.busy){Text("배터리 설정 상태를 확인할 수 없어요. 설정 열기")}
        HorizontalDivider()
        SettingsGroup("앱을 지우기 전")
        // Uninstalling or clearing data does not restore anything; this is the one step to take first.
        Column(verticalArrangement=Arrangement.spacedBy(2.dp)){
            LinkRow("앱 삭제 전 복원"){uninstallConfirm=true}
            Text("bluedotOFF를 지우기 전에 눌러주세요. 숨긴 앱을 모두 원래 상태로 되돌려요. 앱 삭제나 데이터 초기화만으로는 숨김이 풀리지 않아요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Only needed after bluedotOFF was removed and installed again (its records go with it).
        Column(verticalArrangement=Arrangement.spacedBy(2.dp)){
            LinkRow("숨김이 남은 앱 (재설치 시에만)",onClick=openShow)
            Text("bluedotOFF를 지웠다가 다시 설치했을 때만 필요해요. 예전에 숨긴 앱이 기록 없이 숨겨진 채 남아 있으면 여기서 숨김을 풀 수 있어요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(verticalArrangement=Arrangement.spacedBy(2.dp)){
            LinkRow("제외한 앱","${m.excludedEntries.size}개",onClick=openExcluded)
            Text("관리에서 제외한 앱의 원래 기록을 확인하고 다시 관리할 수 있어요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider()
        SettingsGroup("정보 및 지원")
        Row(Modifier.heightIn(min=48.dp).toggleable(value=m.updateCheck,role=androidx.compose.ui.semantics.Role.Switch,onValueChange=updateCheckChanged),verticalAlignment=Alignment.CenterVertically){
            // Check now: the refresh icon next to the title (owner request 1.1.4; was a text button).
            Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically){Text("업데이트 확인",Modifier.weight(1f,fill=false),style=MaterialTheme.typography.titleMedium);if(m.updateCheck)RefreshButton(m.updateChecking,true,checkUpdateNow,"지금 확인")}
            Switch(checked=m.updateCheck,onCheckedChange=null)}
        Text("켜면 하루에 한 번 GitHub에서 새 버전이 있는지만 확인해요. 다운로드나 설치는 하지 않아요. 끄면 bluedotOFF는 인터넷을 쓰지 않아요.",style=MaterialTheme.typography.bodySmall)
        if(m.updateCheck){
            val latest=m.latestVersion
            if(latest==null || UpdatePolicy.newer(latest,BuildConfig.VERSION_NAME))Text(if(latest==null)"GitHub 공개 버전은 아직 확인 전" else "GitHub 공개 버전 $latest",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(latest!=null&&UpdatePolicy.newer(latest,BuildConfig.VERSION_NAME))TextButton(onClick={openUpdate(latest)}){Text("출시 페이지 열기")}
            if(m.updateStatus.isNotEmpty()&&!m.updateChecking)Text(m.updateStatus,style=MaterialTheme.typography.bodySmall)
        }
        Column(verticalArrangement=Arrangement.spacedBy(2.dp)){
            LanguageRow()
            if(appearance!=null)LinkRow("홈 테마",homeText(appearance.style.label)){themePicker=true}
            val transfer=LocalImportChoice.current
            if(transfer!=null) {
                var opened by rememberSaveable{mutableStateOf(false)}
                LinkRow("선택 목록 옮기기"){opened=true}
                if(opened)TransferPanel(m,transfer){opened=false}
            }
            LinkRow("도움말 · 문제 해결",onClick=help)
            LinkRow("친구에게 bluedotOFF 알려주기"){ShareText.send(context,ShareText.app(context))}
            LinkRow("진단 정보 복사 및 보내기",onClick=copyDiagnostics)
            LinkRow(if(advancedSettings)"고급 설정 닫기" else "고급 설정",marker=if(advancedSettings)"⌃" else "⌄"){advancedSettings=!advancedSettings}
            if(advancedSettings)Column(Modifier.padding(start=12.dp,bottom=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text("기기 호환성",style=MaterialTheme.typography.titleSmall);Text(m.compatibility,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick=refresh){Text("읽기 전용으로 다시 확인")}
                TextButton(onClick=open){Text("연결 설정 열기")}
                if(m.autoManagement)TextButton(onClick=wirelessExit,enabled=!m.busy){Text("무선 디버깅 끄기")}
                if(m.autoPermission){
                    Text("스위치를 끄면 자동 관리가 중단돼요. 시스템 설정 변경 권한까지 회수하려면 아래 버튼을 사용하세요.",style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick=removeManagementPermission,enabled=!m.busy){Text("자동 관리 권한 제거")}
                }
                if(BuildConfig.DEBUG)TextButton(onClick={context.startActivity(android.content.Intent(context,app.bluedotoff.adb.LocalAdbSetupActivity::class.java).putExtra("diagnostics",true))}){Text("읽기 전용 연결 진단")}
            }
            LinkRow("오픈소스 라이선스"){showLicenses=true}
            LinkRow(CoffeeEntry.current.label){showCoffee=true}
            var versionSummary by rememberSaveable{mutableStateOf(false)}
            if(versionSummary)SettingsSummarySheet(m,m.afterUpdate,{versionSummary=false}){
                versionSummary=false
                if(m.afterUpdate)dismissUpgrade()
            }
            Row(Modifier.fillMaxWidth().heightIn(min=52.dp).clickable(role=androidx.compose.ui.semantics.Role.Button){
                versionSummary=true
            },verticalAlignment=Alignment.CenterVertically){
                Text("버전",Modifier.weight(1f))
                Text(BuildConfig.VERSION_NAME,translate=false,color=MaterialTheme.colorScheme.primary)
                Text("  ›",Modifier.clearAndSetSemantics{},translate=false,color=MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable private fun HelpScreen(open:()->Unit,install:()->Unit,back:()->Unit={},setupFirst:Boolean=false,pcOnly:Boolean=false,shizuku:Boolean=false) {
    @Composable fun Group(title:String)=Text(title,style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.onSurface)
    @Composable fun Topic(title:String)=Text(title,style=MaterialTheme.typography.titleMedium)
    @Composable fun Setup(){
        Group("처음 연결하는 순서")
        Text("‘Wi-Fi로 시작하기’를 누르세요. 설정에서 연결 코드를 띄우고 알림에 입력하면 돼요.",style=MaterialTheme.typography.bodyMedium)
        Text("알림 없이 연결하려면 설정과 bluedotOFF를 분할 화면으로 열어 코드를 입력하세요.",style=MaterialTheme.typography.bodySmall)
        Text("USB 디버깅으로 유지를 고르면, 적용 범위 선택 전에 배터리 사용 제한 해제를 선택할 수 있어요. ‘나중에’를 눌러 건너뛰어도 돼요.",style=MaterialTheme.typography.bodySmall)
        Text("첫 화면의 ‘다른 연결 방법’에서 PC나 설치된 Shizuku를 선택할 수 있어요.",style=MaterialTheme.typography.bodySmall)
        GuideStep.entries.filter{it in OnboardingGuide.exampleSteps}.forEach{GuideCard(GuideSelection(it))}
        GuideCard(GuideSelection(GuideStep.CODE_INPUT,true))
        Primary("연결 설정 열기",open);Secondary("공식 연결 설정 열기",install)
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top=8.dp,bottom=60.dp),verticalArrangement=Arrangement.spacedBy(20.dp)) {
        BackLink(back)
        Text("도움말 · 문제 해결",style=MaterialTheme.typography.headlineLarge)
        if(setupFirst){Setup();HorizontalDivider()}
        // The way this person connects, in three answers (1.3.0); only after setup, when that way is known.
        else{
            val context=LocalContext.current
            Group("짧은 안내")
            Text(UsageGuide.caption(pcOnly,shizuku),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            UsageGuide.items(pcOnly,shizuku).forEach{(q,a)->Topic(q);Text(a,color=MaterialTheme.colorScheme.onSurfaceVariant)}
            TextButton(onClick={ShareText.send(context,UsageGuide.text(context,pcOnly,shizuku))}){Text("이 안내 보내기")}
            HorizontalDivider()
        }
        Group("자주 겪는 문제")
        Topic("숨김이 풀렸을 때")
        Text("백그라운드 감시가 켜져 있으면 감지하는 대로 다시 숨겨요. 감시가 꺼져 있으면 bluedotOFF를 열 때 다시 숨기거나(설정 → ‘앱을 열 때 자동 재적용’), 홈의 ‘다시 적용할 앱’ 줄에서 ‘재적용’을 눌러 다시 숨길 수 있어요. 일부 앱은 스스로 설정을 바꿔서 자주 풀려요. 언제 다시 숨겼는지는 기록 → ‘재적용 기록’에서 볼 수 있어요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Topic("감시가 멈췄을 때")
        Text(if(shizuku)"휴대폰을 재시작하거나 업데이트하거나 USB 디버깅과 무선 디버깅을 모두 끄면 감시가 멈춰요. 다시 쓰려면 Shizuku와 디버깅 중 하나를 켜고 bluedotOFF를 열어주세요. 처음 연결할 때처럼 코드를 다시 넣을 필요는 없어요. 다른 연결 방식으로 자동 전환하지 않아요."
            else "휴대폰을 재시작하거나 bluedotOFF를 업데이트하거나 USB 디버깅을 끄면 감시가 멈추고 알림과 홈에서 알려드려요. USB 디버깅을 다시 켜고 Wi-Fi에 연결된 상태에서 bluedotOFF를 열면 다시 시작해요(자동 관리가 꺼져 있으면 무선 디버깅도 켜주세요). 처음 연결할 때처럼 코드를 다시 넣을 필요는 없어요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(!shizuku)Text("휴대폰을 재시작한 경우에는 자동 관리와 앱을 열 때 자동 재적용이 켜져 있으면, Wi-Fi에 연결될 때 감시를 다시 켜고 풀린 숨김도 다시 적용해요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(shizuku)Text("Shizuku가 다시 켜지고 USB 디버깅 또는 무선 디버깅 중 하나가 켜져 있으면 감시를 다시 시작해요. 둘 다 꺼져 있으면 멈춰 있고, Wi-Fi나 PC 연결로 자동 전환하지 않아요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(if(shizuku)"Shizuku 방식에서 Wi-Fi가 없어도 감시는 사용할 수 있어요. Shizuku와 USB 디버깅 또는 무선 디버깅 중 하나를 켜 두세요. PC 방식으로 바꾸려면 연결 방식을 설정에서 직접 변경해야 해요."
            else "Wi-Fi가 전혀 없다면 연결 준비의 Wi-Fi 단계에서 ‘Wi-Fi가 없나요? PC로 시작하기’를 누르세요. PC에서 명령을 한 번 실행해 감시를 시작하고, 재시작이나 업데이트 뒤에는 그 명령을 다시 실행해요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Topic("연결이 안 될 때")
        Text(if(shizuku)"‘앱을 켤 때만 적용’으로 숨긴 뒤에는 보안 위험 자동 차단을 다시 켜도 돼요. 숨김을 확인하거나 다시 적용할 때만 설정 → 보안 및 개인정보 보호에서 잠시 꺼주세요. Shizuku 감시 중 USB 디버깅과 무선 디버깅을 모두 끄면 감시가 멈춰요."
            else "‘앱을 켤 때만 적용’으로 숨긴 뒤에는 보안 위험 자동 차단을 다시 켜도 돼요. 숨김을 확인하거나 다시 적용할 때만 설정 → 보안 및 개인정보 보호에서 잠시 꺼주세요. 백그라운드 감시 중 USB 디버깅이 꺼지면 감시가 멈춰요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Topic("은행·결제 앱이 안 열릴 때")
        Text(if(shizuku)"Shizuku 감시를 켜면 USB 디버깅이나 무선 디버깅 중 하나가 켜진 상태로 동작해요. 일부 은행·결제 앱은 개발자 옵션이나 디버깅이 켜져 있으면 실행되지 않을 수 있어요."
            else "백그라운드 감시를 설정에서 켜면 USB 디버깅으로 연결을 유지해서, bluedotOFF를 열지 않아도 숨김이 풀린 앱을 감지하는 대로 다시 숨겨요. USB 디버깅을 계속 켜 둬야 하고, 일부 은행·결제 앱은 이때 실행되지 않을 수 있어요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(if(shizuku)"은행 앱이 개발자 옵션 자체를 검사하면 디버깅을 꺼도 안 될 수 있어요. 감시를 멈추려면 USB 디버깅과 무선 디버깅을 모두 끄세요. 다시 쓸 때는 둘 중 하나를 켜고 Shizuku를 시작한 뒤 bluedotOFF를 열어주세요."
            else "은행 앱이 개발자 옵션 자체를 검사하면 USB 디버깅만 꺼서는 안 될 수 있어요. 그럴 때는 개발자 옵션을 잠시 끄고, 다시 쓸 때 개발자 옵션과 USB 디버깅을 켠 뒤 Wi-Fi에서 bluedotOFF를 열어주세요. PC로 시작했다면 Wi-Fi 대신 PC에서 시작 명령을 다시 실행하세요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Topic("적용이 안 될 때")
        Text("기기 연결과 정확한 위치 권한을 확인하세요. 다른 앱과 위치 설정을 공유하는 앱과 핵심 시스템 앱은 따로 숨길 수 없어요. 기본 설치 앱도 조건을 통과하면 선택할 수 있어요. 휴대폰마다 쓸 수 있는지 확인하며, 일부 지역이나 소프트웨어 버전에서는 쓸 수 없을 수 있어요. 업데이트 후에는 다시 확인해요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text("위치 설정을 함께 쓰는 앱은 묶음으로 선택해요. ‘시스템 앱 포함’을 고르면 핵심 시스템 앱도 보여요. 묶음 전체의 설치 정보와 위치 권한 상태를 확인하지 못하면 변경하지 않아요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Topic("복원 확인이 필요할 때")
        Text("실패 기록을 지우려고 앱 데이터를 초기화하거나 앱을 삭제하지 마세요. 기기를 연결해 현재 상태를 읽은 뒤, GitHub의 bluedotOFF 저장소 Issues에 문의해 주세요. 상태가 확실하지 않은 앱은 bluedotOFF가 스스로 다시 바꾸지 않아요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Topic("bluedotOFF를 지웠다가 다시 설치했을 때")
        Text("앱을 지우면 원래 상태 기록도 함께 지워져서, 숨겨 둔 앱이 숨겨진 채로 남을 수 있어요. 이런 앱은 설정 → ‘숨김이 남은 앱’에서 숨김을 풀 수 있어요. 계속 숨기려면 ‘앱 추가’에서 다시 등록하면 돼요. 휴대폰을 재시작하면 표시가 돌아오기도 하지만 앱마다 달라요. 지우기 전에는 설정 → ‘앱 삭제 전 복원’을 눌러주세요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider()
        Group("알아두면 좋은 것")
        Topic("위치 사용 기록")
        Text("앱 기록은 최근 위치를 쓴 앱 목록이에요. ‘전체 위치 사용’에서는 시스템 서비스도 볼 수 있어요. 삼성 설정의 권한 사용 기록과는 출처가 달라요. 숨김을 적용해도 위치 사용 기록은 남고, 기록이 있다고 파란 위치 표시가 떴다는 뜻은 아니에요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text("재적용 알림은 bluedotOFF가 완전히 종료돼 있는 동안 업데이트된 앱은 바로 알려드리지 못해요. 다음에 앱을 열면 확인해서 보여드려요.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(if(shizuku)"루팅이나 부트로더 해제는 필요 없어요. Shizuku로 연결하고, 백그라운드 감시 중에는 USB 디버깅이나 무선 디버깅 중 하나가 필요해요. 둘 다 끄면 감시가 멈추며 자동으로 다른 연결 방식으로 바뀌지 않아요. 앱의 위치 권한 자체는 바꾸지 않아요. 네트워크 권한은 직접 켠 경우의 업데이트 확인(GitHub)에만 써요. 광고·분석·추적 기능은 없어요."
            else "루팅이나 부트로더 해제는 필요 없어요. 휴대폰의 무선 디버깅 기능(백그라운드 감시를 켜면 USB 디버깅도)만 쓰고, 앱의 위치 권한 자체는 바꾸지 않아요. 자동 관리를 켜면 무선 디버깅을 켜고 끄고, 페어링이 7일 뒤 저절로 풀리지 않게 해요. 네트워크 권한은 휴대폰 안의 무선 디버깅 연결과, 직접 켠 경우의 업데이트 확인(GitHub)에만 써요. 광고·분석·추적 기능은 없어요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(!setupFirst){HorizontalDivider();Setup()}
    }
}
private val LocalBottomActions=staticCompositionLocalOf<(Int)->Unit>{{}}
/** Marks a page's pinned bottom buttons; their height lifts notices above them. */
@Composable private fun Modifier.bottomActions():Modifier{val report=LocalBottomActions.current;DisposableEffect(report){onDispose{report(0)}};return onSizeChanged{report(it.height)}}
/** A visible way back for pages outside the bottom tabs (owner 2026-10-22); the back gesture still works. */
@Composable private fun BackLink(back:()->Unit)=InlineLink("뒤로",prefix="‹ ",onClick=back)
/** A text link that starts at the content edge (a TextButton is indented by its own padding) with a 48 dp touch height. */
@Composable private fun InlineLink(label:String,prefix:String="",onClick:()->Unit){
    Row(Modifier.heightIn(min=48.dp).clip(RoundedCornerShape(12.dp)).clickable(role=androidx.compose.ui.semantics.Role.Button,onClick=onClick).padding(end=12.dp),verticalAlignment=Alignment.CenterVertically){
        if(prefix.isNotEmpty())Text(prefix,style=MaterialTheme.typography.titleSmall,color=MaterialTheme.colorScheme.primary,translate=false)
        Text(label,style=MaterialTheme.typography.titleSmall,color=MaterialTheme.colorScheme.primary)
    }
}
internal val ScrollbarWidth=20.dp
/** The registered list's scroll bar: shows where you are and can be tapped or dragged to move (owner 2026-10-22). */
@Composable internal fun ListScrollbar(state:androidx.compose.foundation.lazy.LazyListState,count:Int,modifier:Modifier){
    val visible=state.layoutInfo.visibleItemsInfo.size
    if(count==0||visible==0||visible>=count)return
    val scope=rememberCoroutineScope();val color=MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=0.5f)
    Box(modifier){
        BoxWithConstraints(Modifier.align(Alignment.TopEnd).width(ScrollbarWidth).fillMaxHeight().padding(vertical=8.dp)){
            val track=maxHeight;val thumb=maxOf(track*visible/count,32.dp)
            val last=(count-visible).coerceAtLeast(1)
            val density=androidx.compose.ui.platform.LocalDensity.current
            fun jump(y:Float){val free=with(density){(track-thumb).toPx()}.coerceAtLeast(1f);val half=with(density){thumb.toPx()}/2
                val target=((y-half)/free*last).toInt()
                // The bar's end is the list's real end: a partly shown last row counts as visible above (Codex 2026-10-22).
                scope.launch{state.scrollToItem(if(target>=last)count-1 else target.coerceAtLeast(0))}}
            Box(Modifier.fillMaxSize().pointerInput(count){detectTapGestures{jump(it.y)}}.pointerInput(count){detectVerticalDragGestures{change,_->jump(change.position.y)}})
            Box(Modifier.offset(y=(track-thumb)*(state.firstVisibleItemIndex.toFloat()/last).coerceIn(0f,1f)).align(Alignment.TopCenter).width(4.dp).height(thumb).background(color,RoundedCornerShape(2.dp)))
        }
    }
}
/** The less important action next to [Primary]: same height and corners, outline instead of fill (owner 2026-10-22). */
@Composable private fun Secondary(label:String,action:()->Unit,enabled:Boolean=true,fill:Boolean=true) { OutlinedButton(onClick=action,enabled=enabled,modifier=(if(fill)Modifier.fillMaxWidth().heightIn(min=BlueDotAppearance.BUTTON_HEIGHT.dp) else Modifier.heightIn(min=48.dp)),shape=RoundedCornerShape(BlueDotAppearance.BUTTON_RADIUS.dp)){Text(label,style=MaterialTheme.typography.titleSmall)} }
@Composable private fun Primary(label:String,action:()->Unit,enabled:Boolean=true) { Button(onClick=action,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=BlueDotAppearance.BUTTON_HEIGHT.dp),shape=RoundedCornerShape(BlueDotAppearance.BUTTON_RADIUS.dp)){Text(label,style=MaterialTheme.typography.titleSmall)} }
@Composable private fun AppRow(pkg:String,label:String,state:String,select:()->Unit) { Row(Modifier.fillMaxWidth().heightIn(min=84.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick=select).padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)){AppIcon(pkg,label,44);Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)){Text(label,translate=false,style=MaterialTheme.typography.titleSmall);Text(state,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)};Text("›",fontSize=26.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)} }
@Composable private fun AppIcon(pkg:String,label:String,size:Int) {
    val context=LocalContext.current
    var bitmap by remember(pkg){mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)}
    LaunchedEffect(pkg){bitmap=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){runCatching{context.packageManager.getApplicationIcon(pkg).toBitmap(128,128).asImageBitmap()}.getOrNull()}}
    val icon=bitmap
    if(icon!=null)Image(icon,contentDescription=UiText.text(context,"$label 아이콘"),modifier=Modifier.size(size.dp).clip(RoundedCornerShape((size/4).dp)))
    else Box(Modifier.size(size.dp).background(MaterialTheme.colorScheme.secondaryContainer,RoundedCornerShape((size/4).dp)),contentAlignment=Alignment.Center){
        Text(label.substring(0,label.offsetByCodePoints(0,if(label.isEmpty())0 else 1)),translate=false,style=MaterialTheme.typography.titleSmall, maxLines=1,
            fontSize=(size*.52f/LocalDensity.current.fontScale).sp,color=MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

private fun demo(applied:Boolean=false,gate:Gate=Gate.READY,page:Page=Page.HOME):UiModel {
    val id=Identity("demo.weather",0,10792,listOf("demo"),1,1,1)
    val e=Entry(id,"날씨",256,true,if(applied)TargetState.APPLIED else TargetState.NEEDS_REAPPLY_BOOT,1,"demo","demo",true,settlingVerified=applied)
    return UiModel(gate=gate,page=page,entries=listOf(e),connected=true,freshPackages=setOf(id.packageName),compatibility="읽기 검사 완료",notifications=true)
}
@Composable private fun Demo(m:UiModel){BlueDotApp(m,{}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})}
@Preview(name="01 Welcome",showBackground=true) @Composable fun WelcomePreview(){Demo(demo(gate=Gate.WELCOME))}
@Preview(name="03 Not running",showBackground=true) @Composable fun NotRunningPreview(){Demo(demo(gate=Gate.NOT_RUNNING))}
@Preview(name="04 Compatibility",showBackground=true) @Composable fun CompatibilityPreview(){Demo(demo(gate=Gate.CHECKING))}
@Preview(name="05 Blue home",showBackground=true) @Composable fun BlueHomePreview(){Demo(demo())}
@Preview(name="06 Applying",showBackground=true) @Composable fun ApplyingPreview(){Demo(demo().copy(busy=true))}
@Preview(name="07 Applied",showBackground=true) @Composable fun AppliedPreview(){Demo(demo(applied=true))}
@Preview(name="08 Reapply",showBackground=true) @Composable fun ReapplyPreview(){Demo(demo(page=Page.REAPPLY))}
@Preview(name="09 Dark",showBackground=true,uiMode=android.content.res.Configuration.UI_MODE_NIGHT_YES) @Composable fun DarkPreview(){Demo(demo(applied=true))}
@Preview(name="10 Fold wide",showBackground=true,widthDp=960,heightDp=750) @Composable fun FoldPreview(){Demo(demo(applied=true))}
@Preview(name="11 Ready",showBackground=true) @Composable fun ReadyPreview(){Demo(demo().copy(entries=emptyList()))}

/** Translate product copy at the display boundary; installed app labels are kept verbatim. */
@Composable private fun Text(text:String,modifier:Modifier=Modifier,color:Color=Color.Unspecified,
    fontSize:androidx.compose.ui.unit.TextUnit=androidx.compose.ui.unit.TextUnit.Unspecified,
    letterSpacing:androidx.compose.ui.unit.TextUnit=androidx.compose.ui.unit.TextUnit.Unspecified,
    overflow:TextOverflow=TextOverflow.Clip,maxLines:Int=Int.MAX_VALUE,
    textAlign:androidx.compose.ui.text.style.TextAlign?=null,
    style:androidx.compose.ui.text.TextStyle=LocalTextStyle.current,translate:Boolean=true) {
    androidx.compose.material3.Text(if(translate)UiText.text(LocalContext.current,text)else text,
        modifier=modifier,color=color,fontSize=fontSize,letterSpacing=letterSpacing,
        overflow=overflow,maxLines=maxLines,textAlign=textAlign,style=style)
}

/** Home's "직접 확인할 앱 N개" row: the apps behind the number. Tapping one opens its detail, which explains the state. */
@Composable private fun CheckNeededDialog(m:UiModel,close:()->Unit,entries:List<Entry> = m.checkEntries,review:(()->Unit)?=null,open:(String)->Unit){
    PanelAlert(onDismissRequest=close,title={Text("상태 확인이 필요한 앱")},
        text={Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState())){
            Text("앱을 누르면 상태와 할 수 있는 일을 볼 수 있어요.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(entries.any{it.state==TargetState.FAILED_ROLLBACK}) {
                Text("이전에 원래대로 돌아갔는지 확인할 수 없어 해당 앱의 자동 변경을 멈췄어요.",style=MaterialTheme.typography.bodyMedium)
                Text("앱이나 데이터를 지우지 마세요. 원래 설정으로 되돌릴 기록도 사라져요.",style=MaterialTheme.typography.bodySmall)
            }
            entries.forEach{e->
                Column(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable{open(e.identity.packageName)}.padding(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(2.dp)){
                    Text(e.label,translate=false,style=MaterialTheme.typography.titleSmall)
                    Text(m.status(e),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    e.reviewReason()?.let{Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                }
                HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=0.35f))
            }
        }},
        confirmButton={if(review!=null)DialogAction(onClick=review){Text("확인하고 재적용")}else DialogAction(onClick=close){Text("닫기")}},
        dismissButton={if(review!=null)DialogCancel(onClick=close){Text("닫기")}})
}

/** App language (Android 13+ per-app language; the same list appears in Android Settings > Apps > bluedotOFF > Language).
 *  Android recreates the screen in the chosen language. Names are shown in their own language. */
private val APP_LANGUAGES=listOf("" to "시스템 기본값","en" to "English","ko" to "한국어","es" to "Español","pt-BR" to "Português (Brasil)","hi" to "हिन्दी","zh-Hant" to "繁體中文","zh-Hans" to "简体中文","ja" to "日本語","de" to "Deutsch","id" to "Bahasa Indonesia")
/** "What bluedotOFF did" (owner + GPT 2026-10-28): only what the app confirmed, with the date the count started. */
@Composable private fun ReapplySummaryCard(s:ReapplySummary){
    val locale=androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val since=java.time.format.DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale,"yMMMd"),locale)
        .format(java.time.Instant.ofEpochMilli(s.since).atZone(java.time.ZoneId.systemDefault()))
    Surface(Modifier.fillMaxWidth().padding(bottom=8.dp),shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.surfaceContainer){
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text("설치한 지 ${s.days}일",style=MaterialTheme.typography.titleMedium)
            Text("${since}부터 자동 재적용 ${s.count}회 완료",style=MaterialTheme.typography.bodyMedium)
            s.topLabel?.let{Text("최근 기록에서 가장 자주 다시 적용한 앱: $it",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}
        }
    }
}
@Composable private fun LanguageRow(){
    val context=LocalContext.current
    if(android.os.Build.VERSION.SDK_INT<33)return
    val manager=context.getSystemService(android.app.LocaleManager::class.java)?:return
    var open by remember{mutableStateOf(false)}
    val current=manager.applicationLocales.toLanguageTags()
    val currentName=APP_LANGUAGES.firstOrNull{it.first.equals(current,true)}?.second?:current
    // Blue name + "›" like the scope name: it opens the language choice (owner 2026-10-28: grey looked like plain text).
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp).clip(RoundedCornerShape(12.dp)).clickable(role=androidx.compose.ui.semantics.Role.Button){open=true}.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
        Text("언어",Modifier.weight(1f),style=MaterialTheme.typography.bodyLarge)
        Text(currentName,style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.primary,translate=current.isEmpty())
        Text(" ›",style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.primary,translate=false)
    }
    if(open)LanguageDialog{open=false}
}
/** Welcome screen entry to the same choice (owner 2026-10-28, option B): "Language" stays English so a person who cannot
 *  read the phone's language still finds it; the name is the language the screen is shown in now. */
@Composable private fun LanguageLink(){
    if(android.os.Build.VERSION.SDK_INT<33)return
    var open by remember{mutableStateOf(false)}
    val shown=UiText.catalogFor(androidx.compose.ui.platform.LocalConfiguration.current.locales[0])?:"ko"
    TextButton(onClick={open=true}){Text("Language · ${APP_LANGUAGES.firstOrNull{it.first==shown}?.second?:shown} ›",translate=false)}
    if(open)LanguageDialog{open=false}
}
@Composable private fun LanguageDialog(close:()->Unit){
    if(android.os.Build.VERSION.SDK_INT<33)return
    val manager=LocalContext.current.getSystemService(android.app.LocaleManager::class.java)?:return
    val current=manager.applicationLocales.toLanguageTags()
    PanelAlert(onDismissRequest=close,title={Text("언어")},
        text={Column(Modifier.verticalScroll(rememberScrollState())){APP_LANGUAGES.forEach{(tag,name)->
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable{
                close()
                manager.applicationLocales=if(tag.isEmpty())android.os.LocaleList.getEmptyLocaleList() else android.os.LocaleList.forLanguageTags(tag)
            },verticalAlignment=Alignment.CenterVertically){
                RadioButton(selected=tag.equals(current,true),onClick=null)
                Text(name,Modifier.padding(start=12.dp),style=MaterialTheme.typography.bodyLarge,translate=tag.isEmpty())
            }
        }}},
        confirmButton={DialogAction(onClick=close){Text("닫기")}})
}
