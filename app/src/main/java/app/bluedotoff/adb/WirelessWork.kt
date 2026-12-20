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
    private fun setHeld(context:Context,on:Boolean){prefs(context).edit().putBoolean("heldOn",on).commit()}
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
        runCatching{LocalAdbSession.closeHeld(stillHidden)}
        if(!stillHidden()||!held(context))return
        val controls=WirelessControls(context)
        if(controls.consent&&controls.granted&&controls.wireless)runCatching{controls.disableWirelessDebugging()}
        setHeld(context,false)
        android.util.Log.i("bluedotOFF","lease: released held wireless debugging")
    }
    /** [noScreen]: wireless debugging may be turned on with no visible screen: [RestartRecoveryJob] starting the watch (R-1)
     *  and the widget's refresh tap ([WidgetCheckService]). [stillWanted] is asked again once the lease lock is held: a
     *  widget request that waited for another task may have expired or been cancelled meanwhile (Codex review 2026-11-06). */
    fun <T> run(context:Context,userAction:Boolean,knownPort:Int?=null,beforeDisable:()->Unit={},onCleanup:(String)->Unit={},hold:Boolean=false,forceWireless:Boolean=false,noScreen:Boolean=false,stillWanted:()->Boolean={true},standalone:Boolean=false,block:(LocalAdbBackend)->T):T =
        lease(context,userAction,knownPort,beforeDisable,onCleanup,hold,forceWireless,noScreen,stillWanted=stillWanted,standalone=standalone){it.single(block)}
    /** [background]: the after-restart batch, which runs on the watch's connection without a visible screen. */
    fun <T> runBatch(context:Context,userAction:Boolean,onCleanup:(String)->Unit={},hold:Boolean=false,background:Boolean=false,
                     stillWanted:()->Boolean={true},block:(BatchSession)->T):T =
        lease(context,userAction,null,{},onCleanup,hold,false,false,background,stillWanted=stillWanted,block=block)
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
    private fun <T> lease(context:Context,userAction:Boolean,knownPort:Int?,beforeDisable:()->Unit,onCleanup:(String)->Unit,hold:Boolean,forceWireless:Boolean,noScreen:Boolean=false,background:Boolean=false,stillWanted:()->Boolean={true},standalone:Boolean=false,block:(BatchSession)->T):T=synchronized(lock) {
        check(stillWanted()){"요청이 오래되어 실행하지 않았어요."}
        if(!forceWireless&&WatchClient.available(context)){onCleanup("");return@synchronized WatchClient.exclusive(context){block(BatchSession(null,it,background))}}
        // A background batch never opens its own wireless lease: without the watch it stops here.
        check(!background){"백그라운드 감시가 실행 중이 아니에요."}
        // Shizuku mode never turns on wireless debugging itself (owner 2026-11-29), also for automatic re-applies of a
        // user paired before; only setup's switch back to the standalone connection ([standalone]) may connect.
        check(standalone||!ShizukuStart.chosen(context)){SHIZUKU_DOWN}
        // Cleared on every exit, including a refused start before the connection try block (GPT review 2026-10-11).
        leasing=true
        try{leaseLocked(context,userAction,knownPort,beforeDisable,onCleanup,hold,noScreen,block)}finally{leasing=false}
    }
    private fun <T> leaseLocked(context:Context,userAction:Boolean,knownPort:Int?,beforeDisable:()->Unit,onCleanup:(String)->Unit,hold:Boolean,noScreen:Boolean,block:(BatchSession)->T):T {
        val controls=WirelessControls(context)
        var cleanupNotice=""
        val receipt=LocalAdbSession.CloseReceipt()
        val leaseStart=android.os.SystemClock.elapsedRealtime()
        val wasOff=!controls.wireless
        if(wasOff) {
            if(!controls.mayStart(userAction&&ForegroundState.active||noScreen))throw WirelessRequired()
            when(controls.requestWirelessDebugging(noScreen)){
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
            var port=if(knownPort!=null&&!wasOff)knownPort else discoverPort(null)
            android.util.Log.i("bluedotOFF","lease: ready to connect after ${android.os.SystemClock.elapsedRealtime()-leaseStart}ms (wireless was ${if(wasOff)"off" else "on"})")
            val connect={LocalAdbSession.withConnection(context,port,receipt,keep=hold&&ForegroundState.active){nothingOpened=false;block(BatchSession(it))}}
            try{connect()}catch(error:Exception){
                // Right after wireless debugging is re-enabled, discovery can still report the previous adbd's port.
                // The socket was never opened, so finding the fresh port and trying once more changes nothing else.
                if(!isConnectFailure(error))throw error
                port=discoverPort(port)
                connect()
            }.also{completed=true}
        } catch(error:Throwable) {
            failure=error;throw error
        } finally {
            observers.forEach{runCatching{it.close()}}
            if(controls.consent&&controls.granted) {
                val safeToDisable=WirelessManagementPolicy.mayDisable(controls.consent,controls.granted,receipt.helperExited,receipt.socketClosed,completed)||
                    (nothingOpened&&(failure==null||isConnectFailure(failure!!)||wasOff&&isAuthFailure(failure!!)||failure is IllegalStateException))
                // A clean finish on a visible main screen keeps wireless debugging on for the next task; release() turns it off later.
                if(receipt.kept||safeToDisable&&hold&&completed&&failure==null&&ForegroundState.active)setHeld(context,true)
                else if(safeToDisable) {
                    setHeld(context,false)
                    runCatching{beforeDisable()}
                    if(!runCatching{controls.disableWirelessDebugging()}.getOrDefault(false))
                        cleanupNotice="설정은 끝났어요. 무선 디버깅을 직접 꺼주세요."
                } else if(!(nothingOpened&&failure?.let(::isAuthFailure)==true))cleanupNotice="무선 디버깅을 직접 꺼주세요. 연결이 끝났는지 확인하지 못했어요."
            }
            // Diagnostic only (no personal data): why the lease could not confirm an orderly close.
            if(cleanupNotice.isNotEmpty()||failure!=null)android.util.Log.w("bluedotOFF","wireless lease: helperExited=${receipt.helperExited} socketClosed=${receipt.socketClosed} completed=$completed nothingOpened=$nothingOpened failure=${failure?.javaClass?.simpleName}: ${failure?.message?.take(160)} notice=${cleanupNotice.isNotEmpty()}")
            android.util.Log.i("bluedotOFF","lease: total ${android.os.SystemClock.elapsedRealtime()-leaseStart}ms completed=$completed")
            runCatching{onCleanup(cleanupNotice)}
        }
    }
}
