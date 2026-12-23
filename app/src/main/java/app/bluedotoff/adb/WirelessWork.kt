package app.bluedotoff.adb

import android.content.Context
import app.bluedotoff.ForegroundState
import app.bluedotoff.core.WirelessManagementPolicy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A failed/uncertain chunk permanently stops this lease, even if its caller catches the error. */
internal class OrderlyHelperChain {
    var receipt=LocalAdbSession.CloseReceipt();private set
    private var attempted=false
    private var completed=false
    fun <T> run(block:(LocalAdbSession.CloseReceipt)->T):T {
        check(!attempted||(completed&&receipt.helperExited&&receipt.streamClosed)){"연결이 끝났는지 확인하지 못했어요."}
        attempted=true;completed=false;receipt=LocalAdbSession.CloseReceipt()
        val result=block(receipt)
        check(receipt.helperExited&&receipt.streamClosed){"연결이 끝났는지 확인하지 못했어요."}
        completed=true
        return result
    }
}

/** Keeps adbd stable across bounded helpers; only the final orderly close permits OFF. */
object WirelessWork {
    internal class ServiceNotFound:IllegalStateException("연결을 찾지 못했어요. 무선 디버깅의 네트워크 허용과 연결 정보를 확인해주세요.")
    internal class WirelessRequired:IllegalStateException("무선 디버깅을 켜주세요.")
    const val SHIZUKU_DOWN="Shizuku로 시작한 백그라운드 감시가 실행 중이 아니에요. Shizuku를 켠 뒤 bluedotOFF를 다시 열어주세요."
    private val lock=Any()
    /** True while this app holds a lease; its own wireless ON/OFF must not look like a user-made connection change. */
    @Volatile var leasing=false;private set
    private fun prefs(context:Context)=context.getSharedPreferences("wireless-management",0)
    /** Main screens keep wireless debugging on while bluedotOFF is visible (one "connected" notice instead of one per task).
     *  The setup flow never holds: it relies on the lease turning wireless debugging off. */
    fun held(context:Context)=prefs(context).getBoolean("heldOn",false)
    // Never wait for discovery or a helper on the UI thread. This narrower gate only
    // orders mode/consent changes against the final settings decision.
    private val routeGate=Any()
    private var routeRevision=0L
    // Setup-only ownership never survives a route change or process death.
    // Its durable fallback is informational, with no authority to change settings.
    @Volatile private var setupOwner:java.lang.ref.WeakReference<Context>?=null
    internal fun setupOwned(c:Context)=setupOwner?.get()?.let{it===c.applicationContext}==true
    private var radioTicket=Any()
    private const val REVIEW="checkWireless"
    internal fun needsReview(c:Context)=!setupOwned(c)&&prefs(c).getBoolean(REVIEW,false)
    private fun record(c:Context,hold:Boolean=false,review:Boolean=false){
        setupOwner=null
        if(held(c)==hold&&needsReview(c)==review)return
        prefs(c).edit().putBoolean("heldOn",hold).putBoolean(REVIEW,review).commit()
    }
    internal fun changeConsent(c:Context,on:Boolean)=synchronized(routeGate){
        val p=prefs(c)
        if(!on&&p.getBoolean("enabled",false)){routeRevision++;setupOwner=null;radioTicket=Any()}
        val edit=p.edit().putBoolean("enabled",on)
        if(!on&&held(c))edit.putBoolean("heldOn",false).putBoolean(REVIEW,true)
        check(edit.commit())
    }
    internal fun changeRoute(c:Context,confirmedDirect:Boolean=false,save:()->Boolean)=synchronized(routeGate){
        val wasShizuku=ShizukuStart.chosen(c)
        val wasPc=PcStart.chosen(c)
        check(save())
        if(wasShizuku==ShizukuStart.chosen(c)&&wasPc==PcStart.chosen(c))return@synchronized
        routeRevision++
        setupOwner=null;radioTicket=Any()
        // An old delayed job must never acquire authority over a new or cancelled route.
        if(held(c))record(c,review=true)
        if(confirmedDirect&&wasShizuku){
            val controls=WirelessControls(c)
            if(controls.consent&&controls.granted&&WatchClient.wirelessDebuggingEnabled(c))record(c,hold=true)
        }
    }
    internal fun setupForeground(c:Context,retry:Any?=null):Boolean=synchronized(routeGate){
        if(retry!=null&&(retry!==radioTicket||PcStart.chosen(c)||ShizukuStart.chosen(c)))return@synchronized false
        radioTicket=Any()
        val controls=WirelessControls(c)
        if(leasing||!controls.mayStart(ForegroundState.active))return@synchronized false
        if(WatchClient.wirelessDebuggingState(c)!=WatchClient.UsbState.OFF)return@synchronized false
        if(!runCatching{controls.enableWirelessDebugging()}.getOrDefault(false))return@synchronized false
        record(c,review=true)
        if(!ShizukuStart.chosen(c)&&!PcStart.chosen(c))setupOwner=java.lang.ref.WeakReference(c.applicationContext)
        true
    }
    /** Informational only. Restoring a permission can never revive a retired OFF request. */
    internal fun takeReview(c:Context):Boolean=synchronized(routeGate){
        if(!needsReview(c))return@synchronized false
        val show=WatchClient.wirelessDebuggingState(c)!=WatchClient.UsbState.OFF
        record(c)
        show
    }
    /** Caller holds routeGate. A Shizuku server may still depend on this switch,
     * even while a standalone proof succeeds, and even if USB is also on. */
    private fun finishWireless(c:Context,controls:WirelessControls,beforeDisable:()->Unit):Boolean {
        radioTicket=Any()
        if(ShizukuStart.chosen(c)){
            if(held(c)||setupOwned(c))record(c,review=true)
            return true
        }
        val off=when(WatchClient.wirelessDebuggingState(c)){
            WatchClient.UsbState.OFF->true
            WatchClient.UsbState.UNKNOWN->false
            WatchClient.UsbState.ON->controls.consent&&controls.granted&&runCatching{
                beforeDisable()
                controls.disableWirelessDebugging()
            }.getOrDefault(false)
        }
        record(c,review=!off)
        return off
    }
    /** Turns a held wireless debugging off once no bluedotOFF screen is visible (called after leaving, and at process start
     *  in case the process died while holding). Never touches a lease in progress or a connection the user made. */
    fun release(context:Context)=Thread{releaseIfHidden(context)}.start()
    /** Blocking form for [WirelessReleaseJob]: waits for a lease in progress, then releases only if no screen is visible. */
    fun releaseIfHidden(context:Context)=synchronized(lock){if(!ForegroundState.active)releaseLocked(context,onlyIfHidden=true)}
    /** Same cleanup right away (e.g. the user turns automatic management off while the app is open). */
    fun releaseNow(context:Context)=synchronized(lock){releaseLocked(context,onlyIfHidden=false)}
    private fun releaseLocked(context:Context,onlyIfHidden:Boolean){
        // The kept ADB connection is closed for every user (with or without automatic management); OFF follows only
        // after that physical close, and only with automatic management, whose consent says wireless debugging stays on
        // only while bluedotOFF is used and other connections may end (also when the person had turned it on).
        // Closing can wait for another session; if a screen opened meanwhile, the release is cancelled (review 2026-10-17).
        val stillHidden={!onlyIfHidden||!ForegroundState.active}
        val closed=runCatching{LocalAdbSession.closeHeld(stillHidden)}.isSuccess
        synchronized(routeGate){
            if(!stillHidden())return
            if(onlyIfHidden && setupOwned(context) && SetupSession.current()?.usingPairingRadio==true)return
            if(held(context)||setupOwned(context)){
                if(closed)finishWireless(context,WirelessControls(context)){} else record(context,review=true)
            }else if(needsReview(context)&&WatchClient.wirelessDebuggingState(context)==WatchClient.UsbState.OFF)record(context)
        }
    }
    /** [noScreen]: wireless debugging may be turned on with no visible screen: [RestartRecoveryJob] starting the watch (R-1)
     *  and the widget's refresh tap ([WidgetCheckService]). [stillWanted] is asked again once the lease lock is held: a
     *  widget request that waited for another task may have expired or been cancelled meanwhile (Codex review 2026-11-06). */
    fun <T> run(context:Context,userAction:Boolean,knownPort:Int?=null,beforeDisable:()->Unit={},onCleanup:(String)->Unit={},hold:Boolean=false,forceWireless:Boolean=false,noScreen:Boolean=false,stillWanted:()->Boolean={true},standalone:Boolean=false,onDisabled:(Any)->Unit={},block:(LocalAdbBackend)->T):T =
        lease(context,userAction,knownPort,beforeDisable,onCleanup,hold,forceWireless,noScreen,stillWanted=stillWanted,standalone=standalone,onDisabled=onDisabled){it.single(block)}
    /** [background]: the after-restart batch, which runs on the watch's connection without a visible screen. */
    fun <T> runBatch(context:Context,userAction:Boolean,onCleanup:(String)->Unit={},hold:Boolean=false,background:Boolean=false,
                     stillWanted:()->Boolean={true},idlePort:(()->Int?)?=null,block:(BatchSession)->T):T =
        lease(context,userAction,null,{},onCleanup,hold,false,false,background,stillWanted=stillWanted,idlePort=idlePort,block=block)
    /** An explicit widget tap owns one wireless lease across its scan and bounded reapply chunks. */
    internal fun <T> widgetBatch(context:Context,stillWanted:()->Boolean,onCleanup:(String)->Unit,block:(app.bluedotoff.BatchHelpers)->T):T =
        lease(context,userAction=true,knownPort=null,beforeDisable={},onCleanup=onCleanup,hold=true,forceWireless=true,noScreen=true,stillWanted=stillWanted) { session ->
            block(app.bluedotoff.BatchHelpers { work -> session.single(work) })
        }
    class BatchSession internal constructor(private val connection:LocalAdbSession.HelperConnection?,private val resident:WatchClient.Session?=null,private val background:Boolean=false) {
        private val chain=OrderlyHelperChain()
        internal fun <T> single(block:(LocalAdbBackend)->T):T =
            if(resident!=null)resident.run(block) else chain.run{connection!!.run(it,block)}
        fun <T> run(block:(LocalAdbBackend)->T):T {
            check(background||ForegroundState.active){"화면을 떠나서 남은 앱은 바꾸지 않았어요."}
            return single(block)
        }
    }
    private fun <T> lease(context:Context,userAction:Boolean,knownPort:Int?,beforeDisable:()->Unit,onCleanup:(String)->Unit,hold:Boolean,forceWireless:Boolean,noScreen:Boolean=false,background:Boolean=false,stillWanted:()->Boolean={true},standalone:Boolean=false,onDisabled:(Any)->Unit={},idlePort:(()->Int?)?=null,block:(BatchSession)->T):T=synchronized(lock) {
        check(stillWanted()){"요청이 오래되어 실행하지 않았어요."}
        if(!forceWireless&&WatchClient.available(context)){onCleanup("");return@synchronized WatchClient.exclusive(context){block(BatchSession(null,it,background))}}
        // A background batch never opens its own wireless lease: without the watch it stops here.
        check(!background){"백그라운드 감시가 실행 중이 아니에요."}
        // Shizuku mode never turns on wireless debugging itself (owner 2026-11-29), also for automatic re-applies of a
        // user paired before; only setup's switch back to the standalone connection ([standalone]) may connect.
        val route=synchronized(routeGate){
            check(standalone||!ShizukuStart.chosen(context)){SHIZUKU_DOWN}
            radioTicket=Any()
            leasing=true
            routeRevision
        }
        // Cleared on every exit, including a refused start before the connection try block (GPT review 2026-10-11).
        try{leaseLocked(context,userAction,knownPort,beforeDisable,onCleanup,hold,noScreen,route,onDisabled,idlePort,block)}finally{leasing=false}
    }
    private fun <T> leaseLocked(context:Context,userAction:Boolean,knownPort:Int?,beforeDisable:()->Unit,onCleanup:(String)->Unit,hold:Boolean,noScreen:Boolean,route:Long,onDisabled:(Any)->Unit,idlePort:(()->Int?)?,block:(BatchSession)->T):T {
        val controls=WirelessControls(context)
        var cleanupNotice=""
        var receipt=LocalAdbSession.CloseReceipt()
        val leaseStart=android.os.SystemClock.elapsedRealtime()
        val wasOff=!controls.wireless
        if(wasOff) {
            if(!controls.mayStart(userAction&&ForegroundState.active||noScreen))throw WirelessRequired()
            when(synchronized(routeGate){
                check(route==routeRevision){SHIZUKU_DOWN}
                controls.requestWirelessDebugging(noScreen).also{
                    if(it==WirelessControls.EnableResult.ON&&ShizukuStart.chosen(context))record(context,review=true)
                }
            }){
                WirelessControls.EnableResult.ON -> Unit
                WirelessControls.EnableResult.REFUSED -> throw AutoBlocker.EnableRefused()
                WirelessControls.EnableResult.FAILED -> throw AutoBlocker.EnableFailed()
            }
        }
        val observers=mutableListOf<LocalAdbDiscovery>()
        var completed=false
        var failure:Throwable?=null
        // True until a socket to adbd exists. Failures before that point changed nothing that needs closing.
        var nothingOpened=true
        fun discoverPort(exclude:Int?):Int {
            val latch=CountDownLatch(1)
            val guid=context.getSharedPreferences("local-adb",0).getString("pairedGuid",null)
            var selected:Int?=null
            lateinit var observer:LocalAdbDiscovery
            observer=LocalAdbDiscovery(context){
                observer.candidates(LocalAdbDiscovery.CONNECT,guid).singleOrNull()?.port?.takeIf{it!=exclude}?.let{selected=it;latch.countDown()}
            }
            observers+=observer;observer.start()
            if(!latch.await(15,TimeUnit.SECONDS))throw ServiceNotFound()
            return selected?:throw ServiceNotFound()
        }
        fun isConnectFailure(error:Throwable)=(error as? LocalAdbStageException)?.state==app.bluedotoff.core.LocalAdbState.ADB_CONNECTION_FAILED
        // A refused key (e.g. the pairing expired) ends before any session: nothing ran, so turning wireless debugging off is safe
        // when this app turned it on. One the person turned on stays on: they may be pairing again (Fold7 2026-10-29).
        fun isAuthFailure(error:Throwable)=(error as? LocalAdbStageException)?.state==app.bluedotoff.core.LocalAdbState.ADB_AUTHENTICATION_FAILED
        return try {
            // Try only an existing authenticated socket. A stale hint must never become
            // the address of a new connection. Re-discover even if the port is unchanged.
            val idle=if(!wasOff && hold && userAction && ForegroundState.canStartTargets &&
                controls.consent && controls.granted && !PcStart.chosen(context))idlePort?.invoke() else null
            var port=idle ?: if(knownPort!=null&&!wasOff)knownPort else discoverPort(null)
            android.util.Log.i("bluedotOFF","lease: ready to connect after ${android.os.SystemClock.elapsedRealtime()-leaseStart}ms (wireless was ${if(wasOff)"off" else "on"})")
            fun connect(existing:Boolean):T=LocalAdbSession.withConnection(context,port,receipt,
                keep=hold&&ForegroundState.active,idleOnly=existing){nothingOpened=false;block(BatchSession(it))}
            try{connect(idle!=null)}catch(error:Exception){
                val expired=idle!=null && error is LocalAdbSession.IdleExpired
                if(!expired && (idle!=null || !nothingOpened || !isConnectFailure(error)))throw error
                if(expired){
                    check(ForegroundState.canStartTargets && controls.wireless && controls.consent &&
                        controls.granted && !PcStart.chosen(context) && !ShizukuStart.chosen(context)){
                        "연결을 확인하지 못했어요."
                    }
                    receipt=LocalAdbSession.CloseReceipt()
                    nothingOpened=true
                }
                port=discoverPort(if(expired)null else port)
                if(expired)check(ForegroundState.canStartTargets && controls.wireless && controls.consent &&
                    controls.granted && synchronized(routeGate){route==routeRevision}){"연결을 확인하지 못했어요."}
                connect(false)
            }.also{completed=true}
        } catch(error:Throwable) {
            failure=error;throw error
        } finally {
            observers.forEach{runCatching{it.close()}}
            synchronized(routeGate){
                if(route!=routeRevision){
                    // The new route owns the latest marker. Never retire its lease.
                    if(wasOff&&!held(context))record(context,review=true)
                    return@synchronized
                }
                if(ShizukuStart.chosen(context)||!controls.consent||!controls.granted){
                    if(held(context)||setupOwned(context)||wasOff)record(context,review=true)
                    return@synchronized
                }
                val safeToDisable=WirelessManagementPolicy.mayDisable(controls.consent,controls.granted,receipt.helperExited,receipt.socketClosed,completed)||
                    (nothingOpened&&(failure==null||isConnectFailure(failure!!)||wasOff&&isAuthFailure(failure!!)||failure is IllegalStateException))
                // A clean finish on a visible main screen keeps wireless debugging on for the next task; release() turns it off later.
                if(receipt.kept||safeToDisable&&hold&&completed&&failure==null&&ForegroundState.active)record(context,hold=true)
                else if(safeToDisable) {
                    var requested=false
                    if(!finishWireless(context,controls){beforeDisable();requested=true})
                        cleanupNotice="설정은 끝났어요. 무선 디버깅을 직접 꺼주세요."
                    else if(requested)onDisabled(radioTicket)
                } else if(!(nothingOpened&&failure?.let(::isAuthFailure)==true)){
                    record(context,review=true)
                    cleanupNotice="무선 디버깅을 직접 꺼주세요. 연결이 끝났는지 확인하지 못했어요."
                } else if(setupOwned(context))record(context,review=true)
            }
            // Diagnostic only (no personal data): why the lease could not confirm an orderly close.
            if(cleanupNotice.isNotEmpty()||failure!=null)android.util.Log.w("bluedotOFF","wireless lease: helperExited=${receipt.helperExited} socketClosed=${receipt.socketClosed} completed=$completed nothingOpened=$nothingOpened failure=${failure?.javaClass?.simpleName}: ${failure?.message?.take(160)} notice=${cleanupNotice.isNotEmpty()}")
            android.util.Log.i("bluedotOFF","lease: total ${android.os.SystemClock.elapsedRealtime()-leaseStart}ms completed=$completed")
            runCatching{onCleanup(cleanupNotice)}
        }
    }
}
