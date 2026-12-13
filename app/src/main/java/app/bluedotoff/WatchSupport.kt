package app.bluedotoff

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.io.File

/* "백그라운드 감시" (1.1.0): the parts that do not involve the privileged helper - the user's switch and consent,
 * and the stop / USB-back notices. The watching itself is connected
 * separately; it reports through [BackgroundWatch.running] and [WatchNotification.stopped]. */

object BackgroundWatch {
    /** Shown before the first switch-on, in Settings and in setup step 9. */
    val RISKS=listOf("USB 디버깅을 항상 켜 둬야 해요.","일부 은행·결제 앱이 열리지 않을 수 있어요.","배터리를 조금 더 쓸 수 있어요.","USB·무선 디버깅이 모두 꺼지면 감시가 멈춰요.")
    fun risks(shizuku:Boolean)=if(shizuku)listOf("USB 또는 무선 디버깅 중 하나는 켜 둬야 해요.")+RISKS.drop(1) else RISKS
    private fun prefs(c:Context)=c.getSharedPreferences("ui-state",Context.MODE_PRIVATE)
    fun enabled(c:Context)=prefs(c).getBoolean("backgroundWatch",false)
    /** The risk notice was confirmed once (after its 5-second wait); later switch-ons do not ask again. */
    fun acknowledged(c:Context)=prefs(c).getBoolean("backgroundWatchAcknowledged",false)
    fun set(c:Context,on:Boolean){
        val edit=prefs(c).edit().putBoolean("backgroundWatch",on);if(on)edit.putBoolean("backgroundWatchAcknowledged",true) else edit.putBoolean("watchRunning",false);check(edit.commit())
        if(!on)app.bluedotoff.adb.WatchClient.watchDisabled(c)
    }
    /** Watching (re)started: the next stop (and USB coming back) may be announced again. */
    fun running(c:Context)=WatchNotification.clearEpisode(c,running=true)
    /** Process-wide: when USB debugging comes back while watching is stopped, say how to start it again (once per stop). */
    fun observeUsb(c:Context){
        val ctx=c.applicationContext
        ctx.contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ADB_ENABLED),false,object:ContentObserver(Handler(Looper.getMainLooper())){
            override fun onChange(selfChange:Boolean){
                app.bluedotoff.adb.WatchClient.usbMayBeBack(ctx)
            }})
    }
}

object WatchNotification {
    const val CHANNEL="watch"
    private const val ID=4201
    private const val UNCONFIRMED="CONTACT_UNCONFIRMED"
    private const val STOP_OUTCOME="watchStopNoticeOutcome"
    private const val STOP_OUTCOME_AT="watchStopNoticeOutcomeAt"
    private const val STOP_OUTCOME_REASON="watchStopNoticeOutcomeReason"
    private const val EPISODE_DELIVERY="watchStopNoticeDelivery"
    private enum class Delivery(val label:String) { DENIED("denied"), APP_DISABLED("app notifications disabled"), CHANNEL_OFF("channel disabled"), ACCEPTED("post accepted"), FAILED("post failed") }
    /** English diagnostic line for the most recent stop-notice delivery attempt. Kept across recovery. */
    fun lastStopNoticeOutcome(c:Context):String? {
        val p=c.getSharedPreferences("ui-state",Context.MODE_PRIVATE)
        val outcome=p.getString(STOP_OUTCOME,null)?.takeIf{value->Delivery.entries.any{it.label==value}}?:return null
        val at=p.getLong(STOP_OUTCOME_AT,0L)
        val time=if(at>0) java.time.format.DateTimeFormatter.ISO_INSTANT.format(java.time.Instant.ofEpochMilli(at)) else "time unavailable"
        val reason=p.getString(STOP_OUTCOME_REASON,null)?.takeIf{it==UNCONFIRMED||Reason.entries.any{r->r.name==it}}?.let{" ($it)"}.orEmpty()
        return "Last watch stop notification: $outcome$reason at $time."
    }
    private fun saveStopOutcome(c:Context,reason:String,outcome:Delivery) {
        c.getSharedPreferences("ui-state",Context.MODE_PRIVATE).edit()
            .putString(STOP_OUTCOME,outcome.label).putString(STOP_OUTCOME_REASON,reason).putString(EPISODE_DELIVERY,outcome.label)
            .putLong(STOP_OUTCOME_AT,System.currentTimeMillis()).apply()
    }
    // Display only: a previous live owner may still be reconnecting after the UI process was recreated.
    fun awaitingContact(c:Context,usbOn:Boolean):Boolean {
        val prefs=c.getSharedPreferences("ui-state",0)
        return when(prefs.getString("watchStopNotified",null)){
            UNCONFIRMED->true
            null->prefs.getBoolean("watchRunning",false)&&(usbOn||
                app.bluedotoff.adb.WatchClient.transportState(c)==app.bluedotoff.adb.WatchClient.UsbState.UNKNOWN)
            else->false
        }
    }
    fun unconfirmed(c:Context)=c.getSharedPreferences("ui-state",0).getString("watchStopNotified",null)==UNCONFIRMED
    internal fun contactNoticeHandled(c:Context):Boolean {
        val prefs=c.getSharedPreferences("ui-state",0)
        val reason=prefs.getString("watchStopNotified",null) ?: return false
        return reason!=UNCONFIRMED || !shouldRetryDelivery(prefs)
    }
    /** True only when the current enabled stop has a recorded attempt that was not accepted by Android. */
    fun noticeWasBlockedForCurrentStop(c:Context):Boolean {
        if(!BackgroundWatch.enabled(c))return false
        val p=c.getSharedPreferences("ui-state",Context.MODE_PRIVATE)
        val reason=p.getString("watchStopNotified",null)?:return false
        if(reason==UNCONFIRMED)return false
        val result=p.getString(EPISODE_DELIVERY,null)
        return Delivery.entries.any { it!=Delivery.ACCEPTED && it.label==result }
    }
    internal fun clearDisabled(c:Context)=clearEpisode(c,running=false)
    @Synchronized internal fun clearEpisode(c:Context,running:Boolean){
        c.getSharedPreferences("ui-state",0).edit().remove("watchStopNotified").remove("watchUsbBackNotified")
            .remove(EPISODE_DELIVERY).putBoolean("watchRunning",running).apply()
        c.getSystemService(NotificationManager::class.java).cancel(ID)
    }
    /** Lack of a report is not proof that the helper died. A confirmed stop may supersede this notice. */
    fun contactMissing(c:Context)=synchronized(this){
        val prefs=c.getSharedPreferences("ui-state",0)
        if(!BackgroundWatch.enabled(c))return
        val already=prefs.getString("watchStopNotified",null)
        if(already!=null && (already!=UNCONFIRMED || !shouldRetryDelivery(prefs)))return
        prefs.edit().putString("watchStopNotified",UNCONFIRMED).putString(EPISODE_DELIVERY,"pending").apply()
        if(already==null)WatchDiagnostics.record(c,WatchDiagnostics.Event.CONTACT_UNCONFIRMED)
        saveStopOutcome(c,UNCONFIRMED,post(c,"백그라운드 감시 연결을 확인하지 못했어요",UiText.text(c,"아직 감시의 응답이 없어요. bluedotOFF를 열어 상태를 확인해주세요."),usbAction=false))
    }
    enum class Reason(val message:String){
        BOOT("휴대폰이 다시 시작되어 백그라운드 감시가 멈췄어요."),
        USB_DEBUGGING_OFF("USB 디버깅이 꺼져서 백그라운드 감시가 멈췄어요."),
        USB_STATE_UNKNOWN("USB 디버깅 상태를 확인하지 못해 백그라운드 감시를 멈췄어요."),
        DEBUGGING_OFF("USB·무선 디버깅이 모두 꺼져서 백그라운드 감시가 멈췄어요."),
        DEBUGGING_STATE_UNKNOWN("디버깅 연결 상태를 확인하지 못해 백그라운드 감시를 멈췄어요."),
        STOPPED("백그라운드 감시가 멈췄어요.");
        val debuggingOff get()=this==USB_DEBUGGING_OFF||this==DEBUGGING_OFF
        val debuggingUnknown get()=this==USB_STATE_UNKNOWN||this==DEBUGGING_STATE_UNKNOWN
    }
    /** What the user does to start watching again. Automatic management turns wireless debugging on by itself;
     *  without it the user turns it on too. Pairing is not needed again. */
    fun advice(usbOn:Boolean,autoManaged:Boolean,pcOnly:Boolean=false,shizuku:Boolean=false)=when{
        shizuku&&!usbOn->"USB 또는 무선 디버깅을 켜고, Shizuku가 켜져 있는지 확인한 뒤 bluedotOFF를 열어주세요."
        shizuku->"다시 켜려면 Shizuku를 켠 뒤 bluedotOFF를 열어주세요."
        pcOnly&&!usbOn->"USB 디버깅을 다시 켜고, PC에서 bluedotOFF 시작 명령을 다시 실행해주세요."
        pcOnly->"다시 켜려면 PC에서 bluedotOFF 시작 명령을 다시 실행해주세요."
        !usbOn&&autoManaged->"USB 디버깅을 다시 켜고, Wi-Fi에 연결된 상태에서 bluedotOFF를 열어주세요."
        !usbOn->"USB 디버깅을 다시 켜고, Wi-Fi에 연결해 무선 디버깅을 켠 뒤 bluedotOFF를 열어주세요."
        autoManaged->"다시 켜려면 Wi-Fi에 연결된 상태에서 bluedotOFF를 열어주세요."
        else->"다시 켜려면 Wi-Fi에 연결해 무선 디버깅을 켠 뒤 bluedotOFF를 열어주세요."
    }
    private fun autoManaged(c:Context)=app.bluedotoff.adb.WirelessControls(c).let{it.consent&&it.granted}
    /** Once per stop: later reports stay quiet until watching runs again ([BackgroundWatch.running]). */
    fun stopped(c:Context,reason:Reason){
        // Query external state before serializing the notification and its delivery record.
        val usbOff=app.bluedotoff.adb.WatchClient.transportState(c)==app.bluedotoff.adb.WatchClient.UsbState.OFF
        val recoveryEligible=reason==Reason.BOOT&&RestartRecoveryJob.eligible(c)
        synchronized(this){stoppedLocked(c,reason,usbOff,recoveryEligible)}
    }
    private fun stoppedLocked(c:Context,reason:Reason,usbOff:Boolean,recoveryEligible:Boolean){
        c.getSharedPreferences("ui-state",Context.MODE_PRIVATE).edit().putBoolean("watchRunning",false).apply()
        if(!BackgroundWatch.enabled(c))return
        if(reason==Reason.BOOT)WatchDiagnostics.record(c,WatchDiagnostics.Event.BOOT)
        // R-1: the after-restart job starts it again on Wi-Fi; the re-apply notice already says what to do if it cannot.
        if(recoveryEligible)return
        val prefs=c.getSharedPreferences("ui-state",Context.MODE_PRIVATE)
        val reasonName=reason.name
        val previous=prefs.getString("watchStopNotified",null)
        if(previous!=null && previous!=UNCONFIRMED && !shouldRetryDelivery(prefs))return
        if(previous!=reasonName && reason==Reason.USB_DEBUGGING_OFF)WatchDiagnostics.record(c,WatchDiagnostics.Event.USB_OFF)
        if(previous!=reasonName && reason==Reason.USB_STATE_UNKNOWN)WatchDiagnostics.record(c,WatchDiagnostics.Event.USB_UNKNOWN)
        prefs.edit().putString("watchStopNotified",reasonName).putString(EPISODE_DELIVERY,"pending").apply()
        WatchLog.event("state","watchStopNotice reason=${reason.name}")
        val message=UiText.text(c,reason.message)
        val text=if(reason.debuggingUnknown)message else message+" "+UiText.text(c,advice(!usbOff,autoManaged(c),app.bluedotoff.adb.PcStart.chosen(c),app.bluedotoff.adb.ShizukuStart.chosen(c)))
        saveStopOutcome(c,reasonName,post(c,"백그라운드 감시가 멈췄어요",text,usbAction=usbOff))
    }
    // Older releases stored the stop reason alone. Preserve their once-per-stop behavior.
    private fun shouldRetryDelivery(prefs:android.content.SharedPreferences):Boolean {
        val result=prefs.getString(EPISODE_DELIVERY,null) ?: return false
        return result!=Delivery.ACCEPTED.label
    }
    /** USB debugging is on again while watching is stopped (the app is not open; an open app starts it by itself). */
    fun usbBack(c:Context){
        if(ForegroundState.active)return
        val prefs=c.getSharedPreferences("ui-state",Context.MODE_PRIVATE)
        if(prefs.getBoolean("watchUsbBackNotified",false))return
        prefs.edit().putBoolean("watchUsbBackNotified",true).apply()
        post(c,if(app.bluedotoff.adb.ShizukuStart.chosen(c))"디버깅 연결이 켜졌어요" else "USB 디버깅이 켜졌어요",UiText.text(c,if(app.bluedotoff.adb.ShizukuStart.chosen(c))"Shizuku가 켜져 있으면 bluedotOFF를 열 때 백그라운드 감시를 다시 시작해요." else if(app.bluedotoff.adb.PcStart.chosen(c))"PC에서 bluedotOFF 시작 명령을 실행하면 백그라운드 감시를 다시 시작해요." else if(autoManaged(c))"Wi-Fi에 연결된 상태에서 bluedotOFF를 열면 백그라운드 감시를 다시 시작해요." else "Wi-Fi에 연결해 무선 디버깅을 켠 뒤 bluedotOFF를 열면 백그라운드 감시를 다시 시작해요."),usbAction=false)
    }
    private fun post(c:Context,title:String,text:String,usbAction:Boolean):Delivery{
        return try {
            if(android.os.Build.VERSION.SDK_INT>=33&&c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return Delivery.DENIED
            val manager=c.getSystemService(NotificationManager::class.java)
            if(!manager.areNotificationsEnabled())return Delivery.APP_DISABLED
            if(manager.getNotificationChannel(CHANNEL)?.importance==NotificationManager.IMPORTANCE_NONE)return Delivery.CHANNEL_OFF
            manager.createNotificationChannel(NotificationChannel(CHANNEL,UiText.text(c,"백그라운드 감시"),NotificationManager.IMPORTANCE_DEFAULT).apply{description=UiText.text(c,"백그라운드 감시가 멈췄을 때 알려드려요.")})
            val open=PendingIntent.getActivity(c,ID,Intent(c,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val builder=Notification.Builder(c,CHANNEL).setSmallIcon(R.drawable.ic_dot).setContentTitle(UiText.text(c,title)).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true)
            if(usbAction)builder.addAction(Notification.Action.Builder(null,UiText.text(c,if(app.bluedotoff.adb.ShizukuStart.chosen(c))"디버깅 설정 열기" else "USB 디버깅 켜기"),
                PendingIntent.getActivity(c,ID+1,Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).build())
            manager.notify(ID,builder.build());Delivery.ACCEPTED
        }catch(_:SecurityException){Delivery.FAILED}catch(_:RuntimeException){Delivery.FAILED}
    }
}

/** Watch diagnostics go to logcat only (I/bluedotOFF, no package names); nothing is stored or collected. */
internal object WatchLog { fun event(kind:String,message:String){android.util.Log.i("bluedotOFF","watch $kind: $message");TestLog.write("watch $kind: $message")} }

/** Test builds only ([BuildConfig.TEST_LOG], owner 2026-11-09): the same lines also go to a file the PC can pull later
 *  (`/sdcard/Android/data/app.bluedotoff/files/watch-test-log.txt`), so a notice can be explained after the phone was unplugged.
 *  shortcut: 2 MB + one older file, plain text; remove with the flag before a release. */
internal object TestLog {
    @Volatile private var dir:File?=null
    fun init(c:Context){if(BuildConfig.TEST_LOG)dir=c.getExternalFilesDir(null)}
    @Synchronized fun write(line:String){
        val d=dir?:return
        runCatching{
            val f=File(d,"watch-test-log.txt")
            if(f.length()>2_000_000)f.renameTo(File(d,"watch-test-log.1.txt"))
            f.appendText(java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS",java.util.Locale.US).format(java.util.Date())+" "+line+"\n")
        }
    }
}

/** Earlier 1.1.0 test builds kept a local test log. On first start without it: let the reapply history import its automatic
 *  results (once), then delete the log, its state and its sampling alarm. */
internal object LegacyTestLog {
    fun cleanup(c:Context){
        if(!File(c.filesDir,"test-log.txt").exists())return
        Thread{runCatching{
            PendingIntent.getBroadcast(c,4301,Intent().setClassName(c,"app.bluedotoff.TestLogReceiver"),PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
                ?.let{c.getSystemService(AlarmManager::class.java).cancel(it);it.cancel()}
            ReapplyHistoryStore(c).entries()
            File(c.filesDir,"test-log.txt").delete();c.deleteSharedPreferences("test-log")
        }}.start()
    }
}
