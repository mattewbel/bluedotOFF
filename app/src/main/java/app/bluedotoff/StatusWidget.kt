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
            if(ids.isNotEmpty()){
                val s=state(c)
                val theme=HomeStyle.saved(c) ?: HomeStyle.CLASSIC
                ids.forEach { id ->
                    val options=manager.getAppWidgetOptions(id)
                    manager.updateAppWidget(id,widgetViews(c,s,options,theme))
                }
            }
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
            if(WidgetCheckService.eligible(c)){
                if(!WifiConnection.connected(c))toast(c,"Wi-Fi에 연결해주세요.")
                else if(WidgetCheckService.start(c))refreshing=true
                else toast(c,"확인을 시작하지 못했어요. 앱을 열어 주세요.")
            }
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
    /** Each launcher size gets its own text and artwork. Older launchers provide only bounds. */
    internal fun widgetViews(c:Context,s:State,options:Bundle,theme:HomeStyle):RemoteViews{
        if(Build.VERSION.SDK_INT>=31){
            @Suppress("DEPRECATION")
            val sizes=options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
                .orEmpty().filter{it.width.isFinite()&&it.height.isFinite()&&it.width>=1f&&it.height>=1f}.distinct()
            fun forSize(size:SizeF)=views(c,s,size.height.toInt(),size.width.toInt(),theme)
            // RemoteViews accepts at most 16 variants. Keep an ordinary fallback for unexpected hosts.
            if(sizes.size in 2..16)return RemoteViews(sizes.associateWith(::forSize))
            if(sizes.size==1)return forSize(sizes.first())
        }
        return views(c,s,options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,0),
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,0),theme)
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
    fun views(c:Context,s:State,heightDp:Int=0,widthDp:Int=0):RemoteViews =
        views(c,s,heightDp,widthDp,HomeStyle.saved(c) ?: HomeStyle.CLASSIC)

    private fun views(c:Context,s:State,heightDp:Int,widthDp:Int,theme:HomeStyle):RemoteViews{
        fun t(value:String)=UiText.text(c,value)
        val v=RemoteViews(c.packageName,R.layout.widget_home)
        val live=s.watching||s.wireless
        val attention=live&&(s.reapply>0||s.check>0)
        val cleanup=s.notice.isNotEmpty()
        val completed=s.completed>0&&live&&!cleanup&&!s.refreshing&&!(!s.watching&&s.unconfirmed)
        val completionText=if(s.completed==1)"앱 1개 재적용 완료" else "앱 ${s.completed}개 재적용 완료"
        v.setOnClickPendingIntent(R.id.widget_root,open(c,attention,s.reapply==0))
        v.setImageViewResource(R.id.widget_dot,when{cleanup->R.drawable.widget_dot_attention;!live->R.drawable.widget_dot_off;attention->R.drawable.widget_dot_attention;else->R.drawable.widget_dot})
        val fs=c.resources.configuration.fontScale
        // Set all state on every pass. A launcher may reuse the previous theme's view.
        val compact=widthDp in 1..259 || (widthDp in 1..309 && fs>=1.3f)
        val classic=theme==HomeStyle.CLASSIC
        val background=when(theme){
            HomeStyle.CLASSIC->R.drawable.widget_background
            HomeStyle.STATUS->R.drawable.widget_status_background
            HomeStyle.SEA->R.drawable.widget_sea_background
            HomeStyle.CAT->R.drawable.widget_cat_background
            HomeStyle.YARD->R.drawable.widget_yard_background
        }
        val warning=cleanup || attention || (!s.watching && s.unconfirmed)
        val art=when(theme){
            HomeStyle.CLASSIC->null
            HomeStyle.SEA->if(warning)R.drawable.widget_sea_alert else R.drawable.widget_sea
            HomeStyle.CAT->if(warning)R.drawable.widget_cat_alert else R.drawable.widget_cat
            HomeStyle.YARD->if(warning)R.drawable.widget_yard_alert else R.drawable.widget_yard
            HomeStyle.STATUS->when{
                warning->R.drawable.widget_alert
                !live->R.drawable.widget_muted
                s.refreshing->R.drawable.widget_waiting
                else->R.drawable.widget_signal
            }
        }
        v.setInt(R.id.widget_root,"setBackgroundResource",background)
        v.setViewVisibility(R.id.widget_dot,if(classic)View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.widget_art,if(!classic&&!compact)View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.widget_mini,if(!classic&&compact)View.VISIBLE else View.GONE)
        if(art!=null)v.setImageViewResource(if(compact)R.id.widget_mini else R.id.widget_art,art)
        fun line(sp:Int)=sp*fs*1.5f // one line of text, with room for Korean and other fallback fonts (about 1.47 sp in tests)
        val two=heightDp<=0||heightDp-8>=line(16)+2+line(13) // padding 4 + 4, status padding 2
        val cleanupTitle=cleanup&&(!two||!live)
        val title=t(when{
            // A cleanup left to do comes first when the second line (the full notice) is not shown or not the live one.
            cleanupTitle->"무선 디버깅 끄기"
            !s.watching&&s.unconfirmed->"확인 필요"
            !live->"감시 꺼짐"
            s.reapply>0->"다시 적용할 앱 ${s.reapply}개"
            s.check>0->"직접 확인할 앱 ${s.check}개"
            !two && s.refreshing->"확인 중…"
            completed->completionText
            !s.watching&&s.wireless->when{
                !two && s.refreshing->"확인 중…"
                s.checkedAt<=0L->if(two)"감시 꺼짐" else "새로고침으로 확인"
                !two->"마지막 확인 때 ${s.applied}개 숨김"
                else->"${s.applied}개 앱 숨김"
            }
            two->"${s.applied}개 앱 숨김 유지"
            s.watching->"감시 중"
            else->"${s.applied}개 앱 숨김 유지"})
        // Keep the action visible even when a narrow cell and large fonts would leave only “다시…”.
        // Original wording stays available to accessibility services. Never abbreviate a cleanup warning.
        val labelWidth=(widthDp-24-(if(classic||compact)28 else 54)-(if(live)48 else 0))/fs
        // A long translation can lose its trailing count even in a regular launcher cell.
        fun fitsRegularTitle():Boolean{
            if(labelWidth<132)return false
            if(s.reapply<=0 && s.check<=0 && !completed)return true
            val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{
                typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
                textSize=16f
            }
            return paint.measureText(title)<=labelWidth-4
        }
        val shortTitle=if(widthDp<=0 || !live || cleanupTitle || (!s.watching&&s.unconfirmed) || fitsRegularTitle())title else when{
            s.reapply>0->t("재적용") + if(labelWidth>=65)" · ${s.reapply}" else ""
            s.check>0->t("앱 확인") + if(labelWidth>=82)" · ${s.check}" else ""
            completed->t("재적용 완료")
            else->title
        }
        // Reset explicitly on every resize. A reused wrap_content TextView can keep a smaller autosize height.
        val titleSp=when{
            widthDp<=0 || labelWidth>=132 -> 16f
            labelWidth>=92 -> 15f
            labelWidth>=65 -> 14f
            else -> 13f
        }
        v.setTextViewTextSize(R.id.widget_title,android.util.TypedValue.COMPLEX_UNIT_SP,titleSp)
        v.setTextViewText(R.id.widget_title,shortTitle)
        v.setContentDescription(R.id.widget_title,if(shortTitle==title)null else title)
        v.setViewVisibility(R.id.widget_status,if(two)View.VISIBLE else View.GONE)
        v.setTextViewText(R.id.widget_status,t(when{
            live&&s.refreshing->"확인 중…"
            cleanup->s.notice
            completed&&(s.reapply>0||s.check>0)->completionText
            !live->"눌러서 bluedotOFF 열기"
            !s.watching->if(s.checkedAt<=0L)"새로고침으로 확인" else "마지막 확인 · ${time(c,s.checkedAt)}"
            s.checkedAt<=0L->"감시 중"
            else->"감시 중 · ${time(c,s.checkedAt)}"}))
        v.setViewVisibility(R.id.widget_refresh,if(live)View.VISIBLE else View.GONE)
        if(live){
            v.setContentDescription(R.id.widget_refresh,t("확인 및 재적용"))
            v.setOnClickPendingIntent(R.id.widget_refresh,PendingIntent.getBroadcast(c,1,Intent(c,WidgetRefreshReceiver::class.java),PendingIntent.FLAG_IMMUTABLE))
        }
        return v
    }
}
