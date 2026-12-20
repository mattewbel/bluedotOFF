package app.bluedotoff

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import app.bluedotoff.adb.AdbHostIdentity
import app.bluedotoff.adb.WatchClient
import app.bluedotoff.adb.WirelessControls
import app.bluedotoff.adb.WirelessWork
import app.bluedotoff.core.AutomaticReapply
import app.bluedotoff.core.Entry
import app.bluedotoff.core.Reconcile
import app.bluedotoff.core.SafetyException
import app.bluedotoff.core.Snapshot
import java.util.concurrent.atomic.AtomicBoolean

internal data class WidgetRefreshResult(val checked:Boolean, val reapplied:Int=0, val failed:Boolean=false)

/** Widget ↻ without the background watch: the tap opens a wireless connection, reads the journal's apps and
 *  reapplies eligible registrations with the normal batch engine. The lease turns wireless debugging off again (kept on only if a
 *  bluedotOFF screen opened meanwhile). Android lets a widget tap start this foreground service; it runs right after the
 *  tap or not at all (never later, e.g. once Wi-Fi comes back), and once at a time. A request is checked again once it
 *  holds the connection lock and before each app (it may have waited for another task), and the service's timeout or end
 *  cancels it (Codex review 2026-11-06). */
class WidgetCheckService:Service() {
    companion object {
        private const val ID=702
        private const val CHANNEL="widget-check"
        private const val MAX_DELAY_MS=10_000L
        // Leave the last 30 seconds of the short service for verification, rollback and connection cleanup.
        private const val WRITE_WINDOW_MS=150_000L
        internal fun timeForWrite(requestAt:Long,now:Long)=now-requestAt in 0L until WRITE_WINDOW_MS
        private val running=AtomicBoolean()
        /** Automatic management (the app may turn wireless debugging on and off) and a pairing, without the background watch:
         *  the watch has its own refresh, and a stopped watch keeps showing "감시 꺼짐" so its user opens the app to restart it. */
        fun eligible(c:Context)=Build.VERSION.SDK_INT>=34&&!BackgroundWatch.enabled(c)&&!WatchClient.available(c)&&WirelessControls(c).let{it.consent&&it.granted}&&
            c.getSharedPreferences("local-adb",0).getString("pairedGuid",null)!=null&&AdbHostIdentity(c).exists
        /** False when Android refuses the start; the widget gives one brief notice. */
        fun start(c:Context)=runCatching{c.startForegroundService(Intent(c,WidgetCheckService::class.java).putExtra("at",SystemClock.elapsedRealtime()))!=null}.getOrDefault(false)
        /** Home's read and journal update of the registered apps. A cancel stops between apps and returns false without
         *  saving the partial reads: the helper still ends in order, so the lease closes and turns wireless debugging off
         *  under its usual rules (an exception would leave it on; Codex follow-up 2026-11-06). */
        internal fun readRegistered(c:Context,backend:BinderBackend,entries:List<Entry> = JournalStore(c).entries(),cancelled:()->Boolean):Boolean {
            val firmware=backend.verify();val boot=BootSession.current(c);val store=JournalStore(c)
            val current=LinkedHashMap<String,Snapshot?>()
            for(e in entries){
                if(cancelled())return false
                current[e.identity.packageName]=try{backend.read(e.identity.packageName)}catch(_:PackageManager.NameNotFoundException){null}
            }
            if(cancelled())return false
            if(current.isNotEmpty())check(store.transform{e->if(e.identity.packageName in current)Reconcile.read(e,current[e.identity.packageName],firmware.key,boot,current){backend.read(e.identity.packageName)} else e}){"복원 기록을 저장하지 못해서 바꾸지 않았어요."}
            return true
        }

        internal fun refreshRegistered(c:Context,helpers:BatchHelpers,canStart:()->Boolean,timeForNextWrite:()->Boolean={true}):WidgetRefreshResult {
            val journal=JournalStore(c)
            val initial=journal.entries()
            var checked=false
            helpers.run { backend ->
                if(canStart())checked=readRegistered(c,backend,initial){!canStart()}
            }
            if(!checked)return WidgetRefreshResult(false)
            val scope=ScopePreferences(c)
            fun mayReapply()=canStart()&&timeForNextWrite()&&BuildConfig.LOCAL_WRITES_ENABLED&&scope.resolved&&scope.pending==null&&scope.requested==null
            if(!mayReapply())return WidgetRefreshResult(true)

            val entries=journal.entries()
            val expected=initial.filter{it.enabled&&it.identity.userId==0}.associate{it.identity.packageName to it.identity}
            val registered=entries.filter{it.identity.userId==0}.associateBy{it.identity.packageName}
            val selection=AutomaticReapply(expected)
            val model=UiModel(entries=entries)
            val units=model.reapplyEntries.map{model.selectionGroup(it.identity.packageName)}.distinct().filter { group ->
                group.all { name ->
                    try {selection.requireRegistered(name,registered[name]);true} catch (_:SafetyException){false}
                }
            }
            if(units.isEmpty())return WidgetRefreshResult(true)
            val groups=units.filter{it.size>1}.flatMap { group -> group.map{it to group} }.toMap()
            val outcome=BatchPipeline.run(c,units.flatten().distinct(),groups,hide=true,show=false,auto=true,beforeUninstall=false,
                reapplying=emptySet(),autoSource=ReapplySource.MANUAL,canStart=::mayReapply,background=true,report={},
                expectedInstalls=expected,connectedHelpers=helpers)
            return WidgetRefreshResult(true,outcome.confirmedWrites,outcome.error.isNotBlank()||outcome.results.any{!it.success})
        }
    }
    /** Set by the timeout or the end of this service: the running check stops at its next step. */
    private val cancelled=AtomicBoolean()
    private var ownsWork=false // main thread only; a replacement service never owns the old cancelled worker
    private val main=Handler(Looper.getMainLooper())
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val c=applicationContext
        val at=intent?.getLongExtra("at",0L)?:0L
        val fresh={SystemClock.elapsedRealtime()-at<MAX_DELAY_MS}
        if(!runCatching{foreground()}.isSuccess||!fresh()||cancelled.get()){stopUnlessWorking();return START_NOT_STICKY}
        // A second start while a check runs is dropped; stopping here would end the service under the running check.
        if(!running.compareAndSet(false,true)){stopUnlessWorking();return START_NOT_STICKY}
        ownsWork=true
        cancelled.set(false)
        Thread{
            var notice:String?=null // set only by a lease that really ran
            var failed=false
            val result=runCatching{check(c,at,fresh){notice=it}}.onFailure{failed=true;android.util.Log.w("bluedotOFF","widget check failed: ${it.javaClass.simpleName}: ${it.message?.take(160)}")}.getOrDefault(WidgetRefreshResult(false))
            // Finish on the lifecycle thread before admitting another request: an old completion must not clear a new
            // check's progress or stop its service. The guard remains held while cancelled work drains.
            main.post{
                try{
                    if(result.reapplied>0&&!cancelled.get())StatusWidget.showCompletion(c,result.reapplied)
                    StatusWidget.finished(c,result.checked&&!cancelled.get(),notice)
                    // A failed check (Auto Blocker, an expired pairing, no connection) is not a silent tap; the reason is only logged, so it asks to check again in the app.
                    if(!cancelled.get()&&!ForegroundState.active){
                        if(failed)StatusWidget.toast(c,"확인하지 못했어요. bluedotOFF를 열어 다시 확인해주세요.")
                        else if(result.failed)StatusWidget.toast(c,"일부 앱은 확인이 필요해요. bluedotOFF를 열어 확인해주세요.")
                    }
                    cancelled.set(true);stop()
                }
                finally{running.set(false)}
            }
        }.start()
        return START_NOT_STICKY
    }
    /** True only when every registered app was read. An open bluedotOFF screen runs its own check, so this one stops. */
    /** [onCleanup]: the lease's "turn wireless debugging off yourself" notice, shown on the widget. */
    private fun check(c:Context,requestAt:Long,fresh:()->Boolean,onCleanup:(String)->Unit):WidgetRefreshResult {
        val wanted={!cancelled.get()&&!ForegroundState.active&&!BatchRuntime.state.value.busy&&eligible(c)&&WifiConnection.connected(c)}
        if(!wanted())return WidgetRefreshResult(false)
        val started=SystemClock.elapsedRealtime()
        val read=WirelessWork.widgetBatch(c,stillWanted={wanted()&&fresh()},onCleanup=onCleanup){helpers->
            refreshRegistered(c,helpers,wanted){timeForWrite(requestAt,SystemClock.elapsedRealtime())}
        }
        android.util.Log.i("bluedotOFF","widget check: ${SystemClock.elapsedRealtime()-started}ms read=${read.checked} reapplied=${read.reapplied}")
        LifecycleEvents.changed()
        return read
    }
    private fun foreground() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL,UiText.text(this,"위젯 확인"),NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(this,ID,Intent(this,MainActivity::class.java).setAction(Intent.ACTION_MAIN),PendingIntent.FLAG_IMMUTABLE)
        startForeground(ID,Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_dot).setContentTitle(UiText.text(this,"앱 확인 중…"))
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).build(),ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
    }
    // shortService ends after about three minutes; the check normally takes seconds. The widget stops showing progress now;
    // the cancelled check ends at its next step and its lease closes the connection as usual.
    override fun onTimeout(startId:Int,fgsType:Int){cancelled.set(true);StatusWidget.finished(applicationContext,false);stop()}
    override fun onDestroy(){cancelled.set(true);super.onDestroy()}
    private fun stopUnlessWorking(){if(!ownsWork||cancelled.get()){StatusWidget.finished(applicationContext,false);stop()}}
    private fun stop(){stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()}
}
