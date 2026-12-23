package app.bluedotoff.adb

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.bluedotoff.core.*
import java.util.concurrent.Executors

/** Bounded process-local session. A short pairing-only service keeps callbacks alive in Settings. */
class SetupSession internal constructor(private val context:Context,private val runtime:SetupRuntime=AndroidSetupRuntime(context),private val worker:java.util.concurrent.ExecutorService=Executors.newSingleThreadExecutor()) {
    companion object {
        @Volatile private var active:SetupSession?=null
        fun acquire(context:Context,wirelessSetup:Boolean=false):SetupSession {
            if(wirelessSetup&&active?.runtime?.pcStart==true)active?.close()
            return active?:SetupSession(context.applicationContext,AndroidSetupRuntime(context.applicationContext,wirelessSetup)).also{active=it}
        }
        fun current()=active
    }
    private val main=Handler(Looper.getMainLooper())
    private val lease=PairingLease(SystemClock::elapsedRealtime)
    private val prefs=context.getSharedPreferences("local-adb",0)
    private val ui=context.getSharedPreferences("ui-state",0)
    private var discovery:SetupDiscoveryAccess?=null
    private var wifiObserver:AutoCloseable?=null
    private var lastWifi:Boolean?=null
    private var deadline=0L
    private var token=-1L
    private var endpoint:LocalAdbDiscovery.Endpoint?=null
    private var connecting=false
    private var verifying=false
    private var pairing=false
    private var forcePairing=false
    // A delayed Home cleanup may arrive while Android Settings owns the screen.
    @Volatile internal var usingPairingRadio=false
        private set
    private fun releasePairingRadio(){
        usingPairingRadio=false
        if(WirelessWork.setupOwned(context) && !app.bluedotoff.ForegroundState.active)
            WirelessWork.release(context.applicationContext)
    }
    private var verified=false
    private var verifiedPort:Int?=null
    private var finalizing=false
    private var managing=false
    private var settingsHandoff=false
    var managementError="";private set
    private var error:SetupStage?=null
    private var attempts=0
    private var lastWireless=false
    private var lastHelper:Boolean?=null
    @Volatile private var closed=false
    @Volatile private var operationEpoch=0L
    private var finalWaitUntil=0L
    private val retryFinal=Runnable { if(!closed&&finalWaitUntil!=0L)refresh() }
    private var manual=false
    private var notices=PairNotice.NONE
    private var notifiedToken=-1L
    private var invalidCode=false
    private var held:LocalAdbPolicy.PairReply?=null
    private var notificationRequestPending=false
    var diagnosticResult="";private set
    var scanProgress:ScanProgress?=null;private set
    val sessionId=java.util.UUID.randomUUID().toString()
    var listener:(()->Unit)?=null
    var facts=SetupFacts();private set
    init {runtime.initializeOnboarding()}
    val notifications get()=runtime.notifications
    val broad get()=runtime.broad
    val requiresNearbyPermission get()=runtime.localNetworkPermissionRequired
    val pairingNeeded get()=!runtime.paired||forcePairing
    val nearbyRequested get()=prefs.getBoolean("nearbyAsked",false)
    val needsNearbyBeforeSettings get()=pairingNeeded&&runtime.localNetworkPermissionRequired&&!broad&&!nearbyRequested
    val manualInput get()=manual||!notifications
    val needsPort get()=discovery?.candidates(LocalAdbDiscovery.PAIR)?.size!=1
    val inputError get()=invalidCode
    // PC start waits for a command on the PC without a deadline; the tick is what notices the helper arriving.
    private val tick=object:Runnable {
        override fun run(){
            if(closed||error==SetupStage.SESSION_EXPIRED)return
            if(SystemClock.elapsedRealtime()>=deadline){
                if(runtime.pcStart)deadline=SystemClock.elapsedRealtime()+300000 else{expire();return}
            }
            val prior=discovery
            refresh()
            // observe() already armed the successor when the network changed inside this tick.
            if(!closed&&prior===discovery&&(discovery!=null||runtime.pcStart))main.postDelayed(this,500)
        }
    }
    fun attach(callback:()->Unit){listener=callback;if(discovery==null&&error!=SetupStage.SESSION_EXPIRED&&!closed)observe();refresh()}
    fun detach(callback:()->Unit){if(listener===callback)listener=null}
    fun paused(){runtime.paused()}
    fun resume(){
        if(closed||managing||finalizing)return
        if(error==SetupStage.SESSION_EXPIRED){refresh();return}
        runtime.foregroundUse()
        verified=false;verifiedPort=null
        if(discovery==null)observe()
        refresh()
    }
    private fun stopFinalWait(){
        if(finalWaitUntil!=0L){main.removeCallbacks(retryFinal);finalWaitUntil=0L}
    }
    /** Invalidate both halves of an attempt together: old work cannot publish, and no
     * screen waits for the callback we just invalidated. Keep explicit preferences. */
    private fun abandonAttempt(){
        operationEpoch++
        stopFinalWait()
        app.bluedotoff.StartupScanHandoff.cache.invalidate()
        if(token!=-1L||notices!=PairNotice.NONE||held!=null||invalidCode)cancelInput()
        if(pairing)runtime.cancelPairing()
        pairing=false;connecting=false;verifying=false;finalizing=false;managing=false
        scanProgress=null;verified=false;verifiedPort=null
    }
    private fun observe(){
        abandonAttempt()
        // This discovery is already for the current network. A resume before
        // the Wi-Fi callback must not close it and create a second one.
        lastWifi=null
        PairingNotifications.prepare(context)
        if(wifiObserver==null)wifiObserver=runtime.observeWifi{main.post{if(!closed)refresh()}}
        deadline=SystemClock.elapsedRealtime()+300000
        discovery?.close()
        lateinit var source:SetupDiscoveryAccess
        source=runtime.discover{main.post{if(!closed&&discovery===source)refresh()}}
        discovery=source
        main.removeCallbacks(tick);main.postDelayed(tick,500)
    }
    fun permissionsChanged(){error=null;verified=false;attempts=0;observe();refresh()}
    fun welcome(){ui.edit().putBoolean("welcomed",true).apply();refresh()}
    fun notificationsAsked(){notificationRequestPending=true;refresh()}
    fun notificationsResult(){
        notificationRequestPending=false
        prefs.edit().putBoolean("notificationAsked",notifications).apply()
        ui.edit().putBoolean("notificationExplained",notifications).apply()
        refresh()
    }
    fun skipNotifications(){notificationRequestPending=false;prefs.edit().putBoolean("notificationAsked",true).apply();ui.edit().putBoolean("notificationExplained",true).apply();refresh()}
    fun nearbyAsked(){prefs.edit().putBoolean("nearbyAsked",true).apply()}
    /** Arm while visible, before the user enables wireless debugging in Settings. */
    fun prepareSettingsHandoff(){
        if(closed||error!=null||!pairingNeeded||!runtime.developer||!runtime.wifiConnected||manualInput||(!broad&&!nearbyRequested))return
        settingsHandoff=true
        if(!runtime.keepPairingAlive(true)){settingsHandoff=false;manual=true}
        refresh()
    }
    fun chooseScope(scope:ApplicationScope){
        if(SetupFlow.stage(facts)!=SetupStage.APPLICATION_SCOPE)return
        check(app.bluedotoff.ScopePreferences(context).selectInitial(scope)){"적용 범위를 저장하지 못했어요."}
        app.bluedotoff.StartupScanHandoff.cache.invalidate();refresh()
    }
    fun skipManagement(){if(managing||!verified)return;runtime.skipManagement();managementError="";refresh()}
    fun skipBatteryChoice(){if(closed||SetupFlow.stage(facts)!=SetupStage.BATTERY_OPTIMIZATION)return;runtime.skipBatteryChoice();refresh()}
    /** Battery settings cannot grant ADB access. Re-read facts without discarding the
     * verified connection; refresh still invalidates it if Wi-Fi/debugging changed. */
    fun batterySettingsReturned(){if(!closed)refresh()}
    fun enableManagement(requestWatch:Boolean=false){
        val port=verifiedPort?:return
        if(closed||managing||!verified||SetupFlow.stage(facts)!=SetupStage.AUTOMATIC_MANAGEMENT)return
        val failure="자동 관리를 켜지 못했어요. 직접 연결하는 방식은 계속 쓸 수 있어요."
        if(runtime.busy){managementError=failure;refresh();return}
        val epoch=operationEpoch
        managing=true;managementError="";refresh()
        if(closed||epoch!=operationEpoch)return
        worker.execute{
            if(closed||epoch!=operationEpoch||!verified)return@execute
            try {
                runtime.enableManagement(port){!closed&&epoch==operationEpoch&&(!requestWatch||WatchClient.usbEnabled(context))}
                main.post {
                    if(!closed && operationEpoch==epoch) {
                        // Never arm a new watch on a queued, failed or superseded setup.
                        if(managing && verified){
                            // Apply either choice only after its permission check succeeded.
                            if(requestWatch && WatchClient.usbEnabled(context))
                                app.bluedotoff.BackgroundWatch.set(context,true)
                            else if(!requestWatch && app.bluedotoff.BackgroundWatch.enabled(context))
                                app.bluedotoff.BackgroundWatch.set(context,false)
                        }
                        managing=false
                        refresh()
                    }
                }
            }
            catch(_:Exception){main.post{if(!closed&&operationEpoch==epoch){managing=false;managementError=failure;refresh()}}}
        }
    }
    fun skipNearby(){
        if(closed)return
        manual=true
        settingsHandoff=false
        nearbyAsked()
        permissionsChanged()
    }
    fun beginPairing(){
        if(closed)return
        error=null;forcePairing=true;attempts=0;observe();refresh()
    }
    fun openManual(){manual=true;refresh()}
    /** Leave manual split-screen entry only when notifications and any required local-network permission are available.
     *  Keep discovery and the current pairing lease; refresh restores the notification route for the same request. */
    fun returnToNotificationPairing():Boolean{
        if(closed||!manual||!notifications||(runtime.localNetworkPermissionRequired&&!runtime.broad))return false
        // A dismissed notification must be posted again even if its token is unchanged.
        manual=false;invalidCode=false;notifiedToken=-1;refresh()
        return !manualInput
    }
    /** "Wi-Fi가 없나요?" -> "PC로 시작" (and back). The wireless pairing state is left as it is. */
    fun choosePcStart(on:Boolean){if(!closed){runtime.choosePcStart(on);modeChanged()}}
    fun chooseShizuku(on:Boolean){if(!closed){runtime.chooseShizuku(on);modeChanged()}}
    private fun modeChanged(){
        error=null;attempts=0
        if(discovery==null)observe()else abandonAttempt()
        refresh()
    }
    fun chooseConnection(){
        if(closed||pairing||connecting||verifying||managing||finalizing||runtime.pcStart||error==SetupStage.SESSION_EXPIRED)return
        error=null;verified=false;verifiedPort=null;attempts=0
        if(discovery==null)observe()
        discovery?.choose(LocalAdbDiscovery.CONNECT)
        refresh()
    }
    private fun retryRadio():Boolean = !closed && listener!=null && runtime.mayResumeManagedCheck &&
        !pairingNeeded && !runtime.pcStart && !runtime.busy && !runtime.wireless &&
        runtime.wifiConnected && runtime.developer && runtime.resumeManagedCheck()
    fun retryConnection(){
        if(closed||pairing||connecting||verifying||managing||finalizing)return
        error=null;verified=false;verifiedPort=null;attempts=0
        if(retryRadio()||discovery==null)observe()
        refresh()
    }
    fun debugReadOnly(interrupt:Boolean){
        check(app.bluedotoff.BuildConfig.DEBUG)
        if(discovery==null)observe()
        val port=discovery?.candidates(LocalAdbDiscovery.CONNECT,prefs.getString("pairedGuid",null))?.singleOrNull()?.port?:return
        if(pairing||connecting||verifying||runtime.busy)return
        verified=false;verifying=true;error=null;diagnosticResult="읽기 전용 검사 중…";refresh()
        val epoch=operationEpoch
        worker.execute{try{runtime.debugReadOnly(port,interrupt);main.post{if(!closed&&epoch==operationEpoch){verifying=false;verified=true;diagnosticResult=if(interrupt)"INTERRUPTION_PASS · 재연결·전체 읽기 확인 · 대상 write 0회" else "READ_ONLY_PASS · 전체 읽기 확인 · 대상 write 0회";refresh()}}}catch(_:Exception){main.post{if(!closed&&epoch==operationEpoch){verifying=false;verified=false;diagnosticResult="진단 실패 · 연결 준비에서 다시 확인해주세요.";error=SetupStage.CONNECTION_RECOVERY;refresh()}}}}
    }
    fun debugBatchReadOnly(){
        check(app.bluedotoff.BuildConfig.DEBUG)
        if(pairing||connecting||verifying||runtime.busy)return
        verifying=true;error=null;diagnosticResult="읽기 전용 검사 중…";refresh()
        val epoch=operationEpoch
        worker.execute{try{runtime.debugBatchReadOnly();main.post{if(!closed&&epoch==operationEpoch){verifying=false;diagnosticResult="BATCH_READ_ONLY_PASS · 7개 구간 확인 · 대상 write 0회";refresh()}}}catch(_:Exception){main.post{if(!closed&&epoch==operationEpoch){verifying=false;diagnosticResult="진단 실패 · 연결 준비에서 다시 확인해주세요.";error=SetupStage.CONNECTION_RECOVERY;refresh()}}}}
    }
    private fun cancelInput(){held?.close();held=null;lease.cancel();token=-1;endpoint=null;invalidCode=false;PairingNotifications.cancel(context);notices=PairNotice.NONE;notifiedToken=-1}
    internal fun pairingLifetimeExpired(){if(!closed)expire()}
    private fun expire(){
        if(closed||error==SetupStage.SESSION_EXPIRED)return
        main.removeCallbacks(tick)
        runtime.keepPairingAlive(false);wifiObserver?.close();wifiObserver=null
        abandonAttempt()
        discovery?.close();discovery=null
        error=SetupStage.SESSION_EXPIRED
        releasePairingRadio()
        refresh()
    }
    fun close(keepScan:Boolean=false){if(closed)return;if(!keepScan)app.bluedotoff.StartupScanHandoff.cache.invalidate();runtime.keepPairingAlive(false);wifiObserver?.close();wifiObserver=null;closed=true;operationEpoch++;cancelInput();runtime.cancelPairing();main.removeCallbacksAndMessages(null);discovery?.close();discovery=null;listener=null;worker.shutdown();if(active===this)active=null;releasePairingRadio()}
    fun refresh(){
        if(closed)return
        val wifi=runtime.wifiConnected
        val pc=runtime.pcStart
        val helper=pc&&runtime.pcHelper
        val dev=runtime.developer
        val wireless=runtime.wireless
        val paired=runtime.paired
        val wifiReturned=lastWifi==false&&wifi
        val helperReturned=lastHelper==false&&helper
        val radioLost=lastWireless&&!wireless&&!runtime.intentionalExit
        lastHelper=helper;lastWireless=wireless
        if(pc&&helperReturned){error=null;attempts=0}
        val lost=!dev||if(pc)!helper else !wifi||radioLost
        if(lost&&(pairing||connecting||verifying||verified||managing||finalizing||token!=-1L||settingsHandoff)){
            settingsHandoff=false
            abandonAttempt()
        }
        // A completed check closes discovery and stops the tick. Recover it only on
        // a real return, never for the PC/helper route or an expired pairing request.
        if(!pc&&dev&&wifi&&error!=SetupStage.SESSION_EXPIRED&&!finalizing&&!managing&&
            (wifiReturned||discovery==null&&!verified&&wireless&&error==null)){
            observe()
        }
        lastWifi=wifi
        // A late, resolved own-device endpoint resolves discovery failure only.
        // Authentication failure still requires the user's bounded retry action.
        if(error==SetupStage.DISCOVERY_RECOVERY&&paired&&!forcePairing&&attempts<2&&
            discovery?.candidates(LocalAdbDiscovery.CONNECT,prefs.getString("pairedGuid",null))?.size==1)error=null
        val eligible=!pc&&dev&&wifi&&wireless&&(!paired||forcePairing)&&!pairing&&!connecting&&!verifying&&error==null
        usingPairingRadio=eligible || pairing && !pc && dev && wifi && wireless && error==null
        val found=if(eligible)discovery?.candidates(LocalAdbDiscovery.PAIR)?.singleOrNull() else null
        // The code prompt (and its lease) starts with wireless debugging, before the pairing port is announced (owner
        // 2026-10-21); finding the port keeps it, losing the port (code dialog closed) replaces it.
        if(!pairing){
            if(if(eligible)endpoint!=null&&found!=endpoint else endpoint!=null||lease.current(token))cancelInput()
            endpoint=found
            if(eligible&&!lease.current(token))token=lease.begin()
        }
        facts=SetupFacts(
            welcomed=ui.getBoolean("welcomed",false),notificationResolved=!notificationRequestPending&&(notifications||prefs.getBoolean("notificationAsked",false)||ui.getBoolean("notificationExplained",false)),
            developer=dev,wireless=wireless,supported=runtime.supported,wifiConnected=wifi,
            paired=paired,nearbyResolved=broad||prefs.getBoolean("nearbyAsked",false),sessionStarted=discovery!=null,
            pairAdvertisement=found!=null,pairing=pairing,connecting=connecting,verifying=verifying,verified=verified,forcePairing=forcePairing,error=error,completedOffline=runtime.intentionalExit&&!wireless&&(verified||runtime.mayResumeManagedCheck),
            managementChoiceResolved=runtime.managementChoiceResolved,managing=managing,applicationScopeResolved=app.bluedotoff.ScopePreferences(context).resolved,finalCheckResolved=runtime.finalCheckResolved,
            autoBlocked=runtime.autoBlocked,batteryChoiceRequired=runtime.batteryChoiceRequired,batteryChoiceResolved=runtime.batteryChoiceResolved,
            pcStart=pc,pcHelper=helper,shizukuOffer=!pc&&!paired&&runtime.shizukuOffer,shizuku=pc&&runtime.shizuku
        )
        val stage=SetupFlow.stage(facts)
        if(!dev||!wifi||pc||paired&&!forcePairing||error!=null)settingsHandoff=false
        if(pairingNeeded && runtime.localNetworkPermissionRequired && nearbyRequested && !broad)manual=true
        val pairingLifetime=notifications&&!manual&&(settingsHandoff||stage in setOf(SetupStage.GUIDE_PAIRING_CODE_PAGE,SetupStage.WAIT_FOR_PAIRING_ADVERTISEMENT,SetupStage.PAIRING_NOTIFICATION_READY,SetupStage.PAIRING))
        if(!runtime.keepPairingAlive(pairingLifetime)&&pairingLifetime)manual=true
        if(manualInput){held?.close();held=null;settingsHandoff=false}
        val desired=PairNoticePolicy.desired(stage,!manualInput && !runtime.waitingForVisibility)
        if(desired!=notices||(desired==PairNotice.CODE&&notifiedToken!=token)){
            when(desired){PairNotice.NONE->PairingNotifications.cancel(context);PairNotice.CODE->PairingNotifications.code(context,token,sessionId,invalidCode)}
            notices=desired;notifiedToken=token
        }
        listener?.invoke()
        if(stage==SetupStage.PAIRING_NOTIFICATION_READY&&held!=null){val reply=held!!;held=null;pair(reply,token,null)}
        if(stage!=SetupStage.FINAL_CHECK)stopFinalWait()
        else if(!finalizing)startFinalWhenIdle()
        // PC start: the same checks as the wireless path, through the attached helper (WirelessWork uses it; no port).
        if(pc&&helper&&stage==SetupStage.VERIFYING&&!connecting&&!verifying&&!verified&&!runtime.busy){
            if(attempts<2)connect(0) else{error=SetupStage.CONNECTION_RECOVERY;refresh()}
        }
        if(stage==SetupStage.CONNECTING&&!connecting&&!verifying&&!runtime.busy){
            val candidates=discovery?.candidates(LocalAdbDiscovery.CONNECT,prefs.getString("pairedGuid",null)).orEmpty()
            when{
                attempts>=2->{error=SetupStage.CONNECTION_RECOVERY;refresh()}
                candidates.size==1->connect(candidates.single().port)
                deadline-SystemClock.elapsedRealtime()<285000->{error=SetupStage.DISCOVERY_RECOVERY;refresh()}
            }
        }
    }
    /** After wireless verification the discovery tick is intentionally gone. Only
     * this final check can wait for another operation, with one bounded callback. */
    private fun startFinalWhenIdle(){
        if(!runtime.busy&&verifiedPort!=null){stopFinalWait();finishSetup();return}
        val now=SystemClock.elapsedRealtime()
        if(finalWaitUntil==0L)finalWaitUntil=now+10000
        if(verifiedPort==null||now>=finalWaitUntil){
            stopFinalWait();verified=false;verifiedPort=null;error=SetupStage.CONNECTION_RECOVERY
            refresh();return
        }
        if(!main.hasCallbacks(retryFinal))main.postDelayed(retryFinal,500)
    }
    fun submit(input:CharSequence,generation:Long?=null,manualPort:Int?=null){
        refresh()
        if(closed||pairing||connecting||verifying||discovery==null||error!=null||!facts.wifiConnected||facts.pcStart||
            !pairingNeeded||generation!=null&&(manualInput||generation!=token||!lease.current(generation)))return
        val trimmed=input.trim()
        val reply=LocalAdbPolicy.reply(trimmed)
        if(reply==null){invalidCode=true;listener?.invoke();if(notices==PairNotice.CODE)PairingNotifications.code(context,token,sessionId,true);return}
        // Sent from the notification before the phone announced its pairing port: kept until refresh finds it.
        if(generation!=null&&endpoint==null&&reply.port==null){held?.close();held=reply;return}
        pair(reply,generation,manualPort)
    }
    private fun pair(reply:LocalAdbPolicy.PairReply,generation:Long?,manualPort:Int?){
        val selected=endpoint?.port?:manualPort?:reply.port
        if(closed||pairing||connecting||verifying||!facts.developer||!facts.wireless||SystemClock.elapsedRealtime()>=deadline||generation!=null&&generation!=token){reply.close();return}
        if(selected==null||selected !in 1..65535){reply.close();manual=true;invalidCode=true;listener?.invoke();return}
        if(generation==null&&endpoint==null){token=lease.begin()}
        val expected=token
        if(runtime.busy||!lease.take(expected,reply.code)){reply.close();return}
        pairing=true;error=null;invalidCode=false;verified=false;PairingNotifications.cancel(context);notices=PairNotice.NONE;refresh()
        worker.execute{
            try{
                if(closed||!lease.current(expected))return@execute
                runtime.pair(selected,reply.code){!closed&&lease.current(expected)}
                main.post{if(!closed&&lease.current(expected)){pairing=false;cancelInput();forcePairing=false;error=null;attempts=0;observe();refresh()}}
            }catch(_:Exception){reply.close();main.post{if(!closed&&lease.current(expected)){pairing=false;cancelInput();error=SetupStage.PAIRING_RETRY;refresh()}}}
            finally{reply.close()}
        }
    }
    private fun finishSetup(){
        val port=verifiedPort?:return
        finalizing=true;scanProgress=null
        val epoch=operationEpoch
        worker.execute{
            try{
                if(closed||operationEpoch!=epoch)return@execute
                runtime.verifyScanProgress(port,{}, {!closed&&operationEpoch==epoch}){progress->
                    main.post{if(!closed&&operationEpoch==epoch){scanProgress=progress;listener?.invoke()}}
                }
                main.post{if(!closed&&operationEpoch==epoch){runtime.completeFinalCheck();finalizing=false;refresh()}}
            }catch(_:Exception){main.post{if(!closed&&operationEpoch==epoch){finalizing=false;verified=false;error=SetupStage.CONNECTION_RECOVERY;refresh()}}}
        }
    }
    private fun connect(port:Int){
        app.bluedotoff.StartupScanHandoff.cache.invalidate()
        val epoch=operationEpoch
        attempts++;connecting=true;verified=false;scanProgress=null;refresh()
        if(closed||operationEpoch!=epoch)return
        worker.execute{
            try{
                if(closed||operationEpoch!=epoch)return@execute
                var reportedPercent=-1
                val initialOnly=!runtime.finalCheckResolved
                val started:()->Unit={
                    main.post{if(!closed&&operationEpoch==epoch){connecting=false;verifying=true;refresh()}}
                }
                val current={!closed&&operationEpoch==epoch}
                if(initialOnly)runtime.verifyConnection(port,started,current)
                else runtime.verifyScanProgress(port,{
                    main.post{if(!closed&&operationEpoch==epoch){connecting=false;verifying=true;refresh()}}
                },{!closed&&operationEpoch==epoch}){progress->
                    if(progress.percent!=reportedPercent||progress.finishing){
                        reportedPercent=progress.percent
                        main.post{if(!closed&&operationEpoch==epoch&&verifying){scanProgress=progress;listener?.invoke()}}
                    }
                }
                main.post{if(!closed&&operationEpoch==epoch){
                    connecting=false;verifying=false;verified=true;verifiedPort=port;attempts=0
                    error=null;settingsHandoff=false
                    if(!runtime.pcStart)main.removeCallbacks(tick)
                    discovery?.close();discovery=null
                    refresh()
                }}
            }catch(e:Exception){android.util.Log.w("bluedotOFF","setup check failed: ${e.javaClass.simpleName} ${e.message}");main.post{if(!closed&&operationEpoch==epoch){connecting=false;verifying=false;verified=false;error=if(e is HelperOperationRejectedException&&e.reason in setOf("COMPATIBILITY_FAILED","SHELL_IDENTITY_INVALID"))SetupStage.UNSUPPORTED else if(attempts>=2)SetupStage.CONNECTION_RECOVERY else null
                if(error==null)main.postDelayed({
                    if(!closed && operationEpoch==epoch && !connecting && !verifying && !verified && error==null){
                        // Retry only a confirmed, app-owned OFF. Never reuse an old discovery endpoint.
                        if(attempts==1 && retryRadio())observe()
                        refresh()
                    }
                },1000)else refresh()}}}
        }
    }
}
