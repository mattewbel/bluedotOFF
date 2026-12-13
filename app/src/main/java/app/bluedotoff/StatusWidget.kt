package app.bluedotoff

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import app.bluedotoff.adb.WatchClient
import app.bluedotoff.adb.WirelessControls
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/** Home-screen widget (1.3.0): one 4x1 bar with only what matters (owner 2026-10-29): the watch, the hidden apps or the
 *  apps that need the person, and when the registered apps were last checked. A tap opens bluedotOFF the way a
 *  notification does; the refresh icon asks the watch to check every registered app now (the same check it runs after a
 *  change event) or, for automatic management without the background watch, checks and reapplies eligible entries over wireless debugging
 *  ([WidgetCheckService], 1.3.1). It is redrawn when something already happens (watch event, watch
 *  start/stop, a finished check, leaving the app, resize, time zone or language change), and once after a temporary completion. The printed
 *  time is a real check of the registered apps (Home's, the watch's or the widget's), never the redraw time, and "감시 중"
 *  is the live connection at the redraw (GPT review 2026-10-29). Dates are absolute ("Oct 28, 21:40"), so a date change
 *  cannot make a line wrong ("today" would be). */
class StatusWidgetReceiver:AppWidgetProvider(){
    // Every other broadcast here only redraws: launcher update or resize, time zone, clock and language (they change how
    // the printed times and words read). goAsync keeps the process until the redraw is done.
    override fun onReceive(context:Context,intent:Intent){
        if(intent.action in REDRAW){val pending=goAsync();StatusWidget.update(context){pending.finish()}} else super.onReceive(context,intent)
    }
    private companion object{val REDRAW=setOf(AppWidgetManager.ACTION_APPWIDGET_UPDATE,AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED,
        Intent.ACTION_TIMEZONE_CHANGED,Intent.ACTION_TIME_CHANGED,Intent.ACTION_LOCALE_CHANGED)}
}
/** The refresh icon's target. Not exported: only the widget's own PendingIntent reaches it, so no other app can start a check. */
class WidgetRefreshReceiver:android.content.BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent){
        if(intent.action==StatusWidget.ACTION_EXPIRE){val pending=goAsync();StatusWidget.update(context){pending.finish()}} else StatusWidget.refresh(context)
    }
}

object StatusWidget {
    /** Everything the widget prints: stored state plus whether this process holds the watch (no device read).
     *  [wireless]: no watch, but ↻ can check through wireless debugging ([WidgetCheckService]); [notice]: its last check
     *  could not confirm the connection closed, so the person turns wireless debugging off (shown only while it is on). */
    data class State(val watching:Boolean,val checkedAt:Long,val applied:Int,val reapply:Int,val check:Int,val refreshing:Boolean=false,val wireless:Boolean=false,val notice:String="",val unconfirmed:Boolean=false,val completed:Int=0)

    private val worker=Executors.newSingleThreadExecutor()
    @Volatile private var refreshing=false
    private data class Completion(val count:Int,val at:Long)
    @Volatile private var completion:Completion?=null
    private val completionLock=Any()
    private val mainHandler=android.os.Handler(android.os.Looper.getMainLooper())
    const val COMPLETION_DURATION_MS=5_000L
    internal const val ACTION_EXPIRE="app.bluedotoff.WIDGET_COMPLETION_EXPIRE"
    private fun expiryIntent(c:Context)=PendingIntent.getBroadcast(c,2,
        Intent(c,WidgetRefreshReceiver::class.java).setAction(ACTION_EXPIRE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    /** A non-waking alarm provides a best-effort redraw if the process dies before the main-thread callback. */
    private fun cancelExpiry(c:Context){
        runCatching{c.getSystemService(android.app.AlarmManager::class.java).cancel(expiryIntent(c))}
    }
    /** Only a verified user-requested reapplication belongs here; elapsed time is immune to wall-clock changes. */
    fun showCompletion(context:Context,count:Int){
        val c=context.applicationContext
        synchronized(completionLock){
            cancelExpiry(c)
            val current=if(count>0)Completion(count,android.os.SystemClock.elapsedRealtime()) else null
            completion=current
            if(current!=null){
                runCatching{c.getSystemService(android.app.AlarmManager::class.java).set(
                    android.app.AlarmManager.ELAPSED_REALTIME,current.at+COMPLETION_DURATION_MS,expiryIntent(c))}
                mainHandler.postDelayed({
                    synchronized(completionLock){
                        if(completion===current){completion=null;cancelExpiry(c);update(c)}
                    }
                },COMPLETION_DURATION_MS)
            }
        }
        update(c)
    }
    fun clearCompletion(context:Context){
        val c=context.applicationContext
        synchronized(completionLock){completion=null;cancelExpiry(c)}
        update(c)
    }
    private fun completed(now:Long):Int=completion?.let{if(now>=it.at&&now-it.at<COMPLETION_DURATION_MS)it.count else 0}?:0
    private fun prefs(c:Context)=c.getSharedPreferences("widget",Context.MODE_PRIVATE)
    /** Cheap when no widget is placed: nothing is read. Off the main thread; a failure only leaves the old picture. */
    fun update(context:Context,done:()->Unit={}){
        val c=context.applicationContext
        worker.execute{try{runCatching{
            val manager=AppWidgetManager.getInstance(c)
            val ids=manager.getAppWidgetIds(ComponentName(c,StatusWidgetReceiver::class.java))
            if(ids.isNotEmpty()){val s=state(c);ids.forEach{manager.updateAppWidget(it,views(c,s,heightDp(manager.getAppWidgetOptions(it))))}}
        }.onFailure{android.util.Log.w("bluedotOFF","Widget could not be updated")}}finally{done()}}
    }
    /** The refresh icon: the watch checks every registered app (re-hiding what lost it, as after a change event); without
     *  the watch [WidgetCheckService] checks them and reapplies eligible entries through wireless debugging. The time moves when every app was checked or the watch re-hid an app. */
    fun refresh(context:Context){
        val c=context.applicationContext
        if(refreshing)return
        clearCompletion(c)
        if(!WatchClient.available(c)){
            // Without Wi-Fi the wireless check cannot run: say so instead of a silent tap (owner 2026-11-08).
            if(WidgetCheckService.eligible(c)){if(!WifiConnection.connected(c))toast(c,"Wi-Fi에 연결해주세요.") else if(WidgetCheckService.start(c))refreshing=true}
            update(c);return
        }
        refreshing=true;update(c)
        // An unreadable restore journal must not crash the receiver; the time stays, Home shows the journal problem.
        runCatching{WatchClient.checkNow(c){checked,reapplied->if(reapplied>0)showCompletion(c,reapplied);finished(c,checked)}}.onFailure{finished(c,false)}
    }
    /** [notice]: the cleanup result of a wireless check that really opened its lease ("" = closed in order); null = no
     *  lease ran (refused, no Wi-Fi, expired, the watch's check), so an earlier notice stays (Codex follow-up 2). */
    fun finished(c:Context,checked:Boolean,notice:String?=null){
        prefs(c).edit().apply{if(checked)putLong("checkedAt",System.currentTimeMillis());if(notice!=null)putString("notice",notice)}.apply()
        refreshing=false;update(c)
    }
    /** The watch re-hid an app and confirmed it: the widget shows this as its latest time (owner 2026-11-12). */
    fun watchConfirmed(c:Context)=prefs(c).edit().putLong("watchAt",System.currentTimeMillis()).apply()
    /** A short answer to a refresh tap that could not check (main thread). */
    fun toast(c:Context,text:String)=android.widget.Toast.makeText(c,UiText.text(c,text),android.widget.Toast.LENGTH_SHORT).show()
    /** The smallest height the launcher gives this widget, in dp; 0 when it has not said. */
    private fun heightDp(o:Bundle):Int{
        @Suppress("DEPRECATION") val sizes=if(Build.VERSION.SDK_INT>=31)o.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES) else null
        return sizes?.minOfOrNull{it.height.toInt()}?:o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,0)
    }
    fun state(c:Context,watching:Boolean=WatchClient.available(c)):State{
        val model=UiModel(entries=JournalStore(c).entries())
        val checkedAt=maxOf(c.getSharedPreferences("ui-state",0).getLong("lastCheckedAt",0L),prefs(c).getLong("checkedAt",0L),prefs(c).getLong("watchAt",0L))
        return State(watching,checkedAt,model.lastVerifiedAppliedCount,model.reapplyCount,model.otherCheckCount,refreshing,!watching&&WidgetCheckService.eligible(c),notice(c),!watching&&BackgroundWatch.enabled(c)&&WatchNotification.awaitingContact(c,WatchClient.transportEnabled(c)),completed(android.os.SystemClock.elapsedRealtime()))
    }
    /** Wireless debugging seen off settles the cleanup notice for good: turning it on later must not bring it back. */
    private fun notice(c:Context):String{
        val saved=prefs(c).getString("notice","").orEmpty()
        if(saved.isNotEmpty()&&!WirelessControls(c).wireless){prefs(c).edit().remove("notice").apply();return ""}
        return saved
    }
    fun time(c:Context,at:Long):String{
        val locale=c.resources.configuration.locales[0]
        return DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale,"Mdjmm"),locale).format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))
    }
    private fun open(c:Context,reapply:Boolean,check:Boolean):PendingIntent{
        val intent=Intent(c,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // The notification route: it only navigates, and the setup screens stay in front until setup is done.
        // "check": the apps to check yourself are listed on Home, not on the reapply page.
        if(reapply)intent.setAction("app.bluedotoff.REAPPLY").apply{if(check)putExtra("check",true)} else intent.setAction(Intent.ACTION_MAIN)
        return PendingIntent.getActivity(c,0,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
    /** [heightDp]: what the launcher gives (0 = unknown). When two lines do not fit (a large font on a one-row widget)
     *  the second line is left out and the first says the watch state itself (GPT review rc3). */
    fun views(c:Context,s:State,heightDp:Int=0):RemoteViews{
        fun t(value:String)=UiText.text(c,value)
        val v=RemoteViews(c.packageName,R.layout.widget_status)
        val live=s.watching||s.wireless
        val attention=live&&(s.reapply>0||s.check>0)
        val cleanup=s.notice.isNotEmpty()
        val completed=s.completed>0&&live&&!cleanup&&!s.refreshing&&!(!s.watching&&s.unconfirmed)
        val completionText=if(s.completed==1)"앱 1개 재적용 완료" else "앱 ${s.completed}개 재적용 완료"
        v.setOnClickPendingIntent(R.id.widget_root,open(c,attention,s.reapply==0))
        v.setImageViewResource(R.id.widget_dot,when{cleanup->R.drawable.widget_dot_attention;!live->R.drawable.widget_dot_off;attention->R.drawable.widget_dot_attention;else->R.drawable.widget_dot})
        val fs=c.resources.configuration.fontScale
        fun line(sp:Int)=sp*fs*1.5f // one line of text, with room for Korean and other fallback fonts (about 1.47 sp in tests)
        val two=heightDp<=0||heightDp-8>=line(16)+2+line(13) // padding 4 + 4, status padding 2
        v.setTextViewText(R.id.widget_title,t(when{
            // A cleanup left to do comes first when the second line (the full notice) is not shown or not the live one.
            cleanup&&(!two||!live)->"무선 디버깅 끄기"
            !s.watching&&s.unconfirmed->"확인 필요"
            !live->"감시 꺼짐"
            s.reapply>0->"다시 적용할 앱 ${s.reapply}개"
            s.check>0->"직접 확인할 앱 ${s.check}개"
            completed->completionText
            two->"${s.applied}개 앱 숨김 유지"
            s.watching->"감시 중"
            else->"${s.applied}개 앱 숨김 유지"}))
        v.setViewVisibility(R.id.widget_status,if(two)View.VISIBLE else View.GONE)
        v.setTextViewText(R.id.widget_status,t(when{
            live&&s.refreshing->"확인 중…"
            cleanup->s.notice
            completed&&(s.reapply>0||s.check>0)->completionText
            !live->"눌러서 bluedotOFF 열기"
            !s.watching->if(s.checkedAt<=0L)"눌러서 bluedotOFF 열기" else time(c,s.checkedAt)
            s.checkedAt<=0L->"감시 중"
            else->"감시 중 · ${time(c,s.checkedAt)}"}))
        v.setViewVisibility(R.id.widget_refresh,if(live)View.VISIBLE else View.GONE)
        if(live){
            v.setContentDescription(R.id.widget_refresh,t("확인하고 필요한 앱 재적용"))
            v.setOnClickPendingIntent(R.id.widget_refresh,PendingIntent.getBroadcast(c,1,Intent(c,WidgetRefreshReceiver::class.java),PendingIntent.FLAG_IMMUTABLE))
        }
        return v
    }
}
