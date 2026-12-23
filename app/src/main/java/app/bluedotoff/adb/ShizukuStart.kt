package app.bluedotoff.adb

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import app.bluedotoff.WatchLog
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import rikka.shizuku.Shizuku

/** 1.3.6 (issue #10): the user's own Shizuku (shell UID) starts the same resident watch helper "PC로 시작" starts
 *  ([PcStart.SCRIPT]), instead of wireless debugging. Shizuku mode is PC start with Shizuku as the starter
 *  ([PcStart.chosen] is on too), so the background watch is the only method; it never falls back to wireless debugging,
 *  and the standalone (wireless) mode never uses Shizuku (owner 2026-11-29). The helper is accepted only after the usual
 *  [WatchClient.attach] checks; every write keeps the existing safety path. */
object ShizukuStart {
    const val PACKAGE="moe.shizuku.privileged.api"
    private const val REQUEST=0x5a1
    enum class State { MISSING, OFF, ROOT, NOT_ALLOWED, READY }
    // Only an explicit denial or a freshly received root server blocks an existing owner.
    // Binder absence alone is not a withdrawal; the resident helper has its own authenticated lifetime.
    @Volatile private var denied=false
    private val accessLock=Any()
    private var grantedOnBinder=false // Shizuku's API caches GRANTED until a fresh bindApplication.
    internal fun accessBlocked(c:Context)=chosen(c)&&denied
    private fun prefs(c:Context)=c.getSharedPreferences("ui-state",Context.MODE_PRIVATE)
    fun installed(c:Context)=runCatching{c.packageManager.getPackageInfo(PACKAGE,0);true}.getOrDefault(false)
    fun chosen(c:Context)=prefs(c).getBoolean("shizukuStart",false)
    /** The first setup asks once (also when Shizuku is only installed, owner 2026-11-29); Settings can switch later. */
    fun offered(c:Context)=prefs(c).getBoolean("shizukuOffered",false)
    /** On: Shizuku mode (PC start too). Off (also "no" to the offer): the standalone wireless mode. */
    fun choose(c:Context,on:Boolean){
        val changed=chosen(c)!=on||PcStart.chosen(c)!=on
        val carry=if(changed && !on)app.bluedotoff.RestartRecoveryJob.leavingShizuku(c) else null
        WirelessWork.changeRoute(c){prefs(c).edit().putBoolean("shizukuStart",on).putBoolean("pcStart",on).putBoolean("shizukuOffered",true).commit()}
        if(changed){
            app.bluedotoff.WatchRecoveryJob.cancel(c)
            app.bluedotoff.RestartRecoveryJob.directModeSelected(c,carry)
        }
    }
    fun state(c:Context):State=synchronized(accessLock){readState(c)}
    private fun readState(c:Context):State {
        // Server 12+: the start service must end with this app (daemon(false), Codex review); older Shizuku reads as off.
        if(!runCatching{Shizuku.pingBinder()&&!Shizuku.isPreV11()&&Shizuku.getVersion()>=12}.getOrDefault(false))return if(installed(c))State.OFF else State.MISSING
        // Root Shizuku is refused: the start script runs only as shell (2000), and root is not what the user allowed.
        val uid=runCatching{Shizuku.getUid()}.getOrElse{return State.OFF}
        if(uid!=2000)return State.ROOT
        if(denied&&grantedOnBinder)return State.NOT_ALLOWED
        val permission=runCatching{Shizuku.checkSelfPermission()}.getOrElse{return State.OFF}
        return if(permission==PackageManager.PERMISSION_GRANTED) {
            // A previously never-granted binder performs a fresh remote check: allow a grant in the manager.
            grantedOnBinder=true;denied=false;State.READY
        } else State.NOT_ALLOWED
    }
    /** Shizuku's own permission dialog; after "deny and don't ask again" only Shizuku's app list can allow it. */
    fun request(c:Context){
        if(runCatching{Shizuku.shouldShowRequestPermissionRationale()}.getOrDefault(true))open(c)
        else runCatching{Shizuku.requestPermission(REQUEST)}
    }
    fun open(c:Context)=runCatching{c.startActivity(checkNotNull(c.packageManager.getLaunchIntentForPackage(PACKAGE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}.isSuccess
    /** Runs the start script as shell through the official UserService ([ShizukuStartService]); true once the script
     *  exited normally (the helper then contacts the app). Waits up to 30 s in all, so never on the main thread. */
    fun launch(c:Context,stillWanted:()->Boolean={true}):Boolean {
        check(Looper.myLooper()!=Looper.getMainLooper())
        check(state(c)==State.READY)
        if(!stillWanted())return false
        val args=Shizuku.UserServiceArgs(ComponentName(c.packageName,ShizukuStartService::class.java.name))
            .daemon(false).processNameSuffix("shizuku").version(app.bluedotoff.BuildConfig.VERSION_CODE).debuggable(false)
            // Its own record per start: a bind that timed out cannot leave a cached connection for the next start (Gemini review).
            .tag(java.util.UUID.randomUUID().toString())
        val bound=ArrayBlockingQueue<IBinder>(1)
        val connection=object:ServiceConnection{
            override fun onServiceConnected(name:ComponentName?,binder:IBinder?){binder?.let{bound.offer(it)}}
            override fun onServiceDisconnected(name:ComponentName?){}
        }
        Shizuku.bindUserService(args,connection)
        try{
            val service=bound.poll(15,TimeUnit.SECONDS)
            if(!stillWanted())return false
            if(service==null)return false.also{WatchLog.event("state","shizukuLaunch bindTimeout")}
            // A service that never answers must not hold the watch start (Codex review): removing it below ends the call.
            val call=java.util.concurrent.FutureTask{
                if(!stillWanted())return@FutureTask false
                val data=Parcel.obtain();val reply=Parcel.obtain()
                try{service.transact(ShizukuStartService.START,data,reply,0)&&reply.dataAvail()>=4&&reply.readInt()==0}finally{data.recycle();reply.recycle()}
            }
            Thread(call,"shizuku-start").start()
            return runCatching{call.get(15,TimeUnit.SECONDS)}.onFailure{WatchLog.event("state","shizukuLaunch callFailed=${it.javaClass.simpleName}")}.getOrDefault(false)
        }finally{runCatching{Shizuku.unbindUserService(args,connection,true)}}
    }
    /** Shizuku contacts the app when its server starts (also after a restart): in Shizuku mode, start the restart
     *  recovery, which starts the watch through Shizuku and re-hides what the restart unhid. */
    fun observe(c:Context)=runCatching{
        Shizuku.addRequestPermissionResultListener { request,result ->
            if(request==REQUEST)permissionResult(c,result==PackageManager.PERMISSION_GRANTED)
        }
        Shizuku.addBinderReceivedListenerSticky{
            // bindApplication supplies the new server's permission state before this callback.
            val state=synchronized(accessLock){denied=false;grantedOnBinder=false;readState(c)}
            if(state==State.ROOT||state==State.NOT_ALLOWED)permissionResult(c,false)
            if(!chosen(c))return@addBinderReceivedListenerSticky
            val ready=state==State.READY
            WatchLog.event("state","shizukuBinder ready=$ready")
            if(!ready||app.bluedotoff.ForegroundState.active||WatchClient.available(c))return@addBinderReceivedListenerSticky
            // Shizuku also contacts a revived app process: keep the count of the running recovery (Codex review).
            if(app.bluedotoff.RestartRecoveryJob.eligible(c))app.bluedotoff.RestartRecoveryJob.schedule(c,resetTries=false)
            // "앱을 열 때 자동 재적용" off: no re-hide, but the watch itself still starts again (Codex review).
            else if(app.bluedotoff.BackgroundWatch.enabled(c)&&WatchClient.transportEnabled(c))Thread{runCatching{WatchClient.ensureStarted(c,afterRestart=true,origin=app.bluedotoff.WatchEvidence.Origin.SHIZUKU_READY)}}.start()
        }
    }
    internal fun permissionResult(c:Context,granted:Boolean) {
        synchronized(accessLock){denied=!granted;if(granted)grantedOnBinder=true}
        if(!granted&&chosen(c)) {
            app.bluedotoff.WatchRecoveryJob.cancel(c)
            WatchClient.stop(c)
        }
        app.bluedotoff.LifecycleEvents.changed()
    }
}

/** Runs inside the shell-UID process Shizuku starts from this APK (Shizuku's UserService).
 *  Its only call runs the "PC로 시작" script from this APK (not the shared file, Codex review), which starts the watch
 *  helper in its own session and exits; only as shell (2000). */
class ShizukuStartService @JvmOverloads constructor(private val serviceContext:Context?=null):android.os.Binder() {
    companion object {
        const val START=1
        /** Shizuku's UserService destroy call (ShizukuApiConstants.USER_SERVICE_TRANSACTION_destroy). */
        private const val DESTROY=16777115
    }
    // v13 provides a package context. Older UserService versions use the no-arg constructor.
    // Resolve our package independently of the request. A missing or foreign UID always fails.
    internal fun ownCaller(uid:Int):Boolean = runCatching {
        val context=serviceContext ?: run {
            val thread=Class.forName("android.app.ActivityThread").getMethod("currentActivityThread").invoke(null)
            thread.javaClass.getMethod("getSystemContext").invoke(thread) as Context
        }
        uid >= 0 && uid == context.packageManager.getPackageUid(app.bluedotoff.BuildConfig.APPLICATION_ID,0)
    }.getOrDefault(false)
    override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean=when(code){
        START->{reply?.writeInt(if(ownCaller(android.os.Binder.getCallingUid()))start() else -1);true}
        DESTROY->{System.exit(0);true}
        else->super.onTransact(code,data,reply,flags)
    }
    private fun start()=runCatching{
        check(android.os.Process.myUid()==2000)
        val process=ProcessBuilder("sh","-c",PcStart.SCRIPT).redirectErrorStream(true).start()
        process.outputStream.close()
        if(process.waitFor(10,TimeUnit.SECONDS))process.exitValue() else{process.destroy();-1}
    }.getOrDefault(-1)
}
