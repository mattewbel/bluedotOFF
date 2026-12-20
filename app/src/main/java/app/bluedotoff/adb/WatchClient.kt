package app.bluedotoff.adb

import android.content.Context
import android.database.ContentObserver
import android.os.*
import android.provider.Settings
import app.bluedotoff.*
import app.bluedotoff.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull

/** One app process, one operation owner shared with Local ADB. The privileged daemon never owns journal data. */
/** B-3: a live helper that stopped answering a read or control call within its deadline. */
class UnresponsiveHelperException(message:String=WatchClient.UNRESPONSIVE):java.io.IOException(message)

object WatchClient {
    internal class Connection(val binder:IBinder,val profile:JSONObject,val death:IBinder.DeathRecipient,val sameHelper:Boolean) {
        var exitReceiver:IBinder?=null
        // Identity only: a screen may compare owners without retaining the Binder.
        val displayToken=Any()
        @Volatile var needsInitialTargets=true
        val unreadableUsbReported=java.util.concurrent.atomic.AtomicBoolean()
        var usbRecheck:Runnable?=null
        var usbRecheckExpired=false
        var usbOffSeen=false
        var confirmedContacts=0L
        // Guarded by queueLock. An ordinary timer or startup signal has no helper-held revision.
        val retryOnContact=mutableSetOf<String>()
    }
    @Volatile private var current:Connection?=null
    @Volatile private var attaching=CountDownLatch(1)
    internal sealed interface StartWait {
        class InFlight(val finished:Job):StartWait
        class Cooldown(val until:Long):StartWait
        object UsbRead:StartWait
    }
    private var activeStart:CompletableDeferred<Unit>?=null // guarded by queueLock
    private val usbChanges=MutableStateFlow(0L)
    private var unownedUsbReported=false
    private var lastStart=0L
    private var lastStartNeededWireless=false
    private val worker=Executors.newSingleThreadExecutor()
    private val samplingPower=java.util.concurrent.atomic.AtomicBoolean()
    private val diagnosticWorker=Dispatchers.IO.asExecutor()
    private val queueLock=Any()
    private val pending=mutableSetOf<String>()
    private var eventReceipts=WatchReceipts()
    private val deferred=mutableSetOf<String>()
    private var app:Context?=null
    private var queued=false
    private val cooldown=WatchCooldown()
    private var retryPolicy:WatchRetry?=null
    private fun retry(c:Context)=retryPolicy?:WatchRetry(object:WatchRetry.Store{
        private val prefs=c.applicationContext.getSharedPreferences("watch-retry",Context.MODE_PRIVATE)
        override fun load(pkg:String)=prefs.getString(pkg,null)?.split(',')?.mapNotNull{it.toLongOrNull()}?:emptyList()
        override fun save(pkg:String,times:List<Long>){check(prefs.edit().apply{if(times.isEmpty())remove(pkg) else putString(pkg,times.joinToString(","))}.commit()){"RETRY_RECORD_SAVE_FAILED"}}
    }).also{retryPolicy=it}
    // A verified foreground hide or restore also ends the preceding run of failures.
    internal fun clearCompletedRetry(c:Context,pkg:String) {
        CurrentReadRecovery.complete(c,listOf(pkg))
        runCatching { retry(c).succeeded(pkg) }.onFailure { WatchLog.event("state","retryCleanupFailed") }
    }
    private val retryTimers=HashSet<String>()
    // Interrupted hides settled in this round: their next round skips the 10-minute retry wait once (Fold7 2026-11-13:
    // Toss settled at 01:31 waited until 01:46 with the notice up).
    private val settledNow=HashSet<String>()
    private var initialized=false
    private var states=""
    private var wifiObserver:AutoCloseable?=null
    private val handler by lazy {Handler(Looper.getMainLooper())}
    internal enum class UsbState(val stopReason:WatchNotification.Reason) {
        ON(WatchNotification.Reason.STOPPED), OFF(WatchNotification.Reason.USB_DEBUGGING_OFF),
        UNKNOWN(WatchNotification.Reason.USB_STATE_UNKNOWN);
        companion object {
            fun read(setting:()->Int):UsbState {
                repeat(2) {
                    val value=try { setting() } catch (_:SecurityException) { return UNKNOWN }
                        catch (_:RuntimeException) { -1 }
                    when(value) { 0 -> return OFF; 1 -> return ON }
                }
                return UNKNOWN
            }
        }
    }
    internal fun usbState(c:Context)=UsbState.read{Settings.Global.getInt(c.contentResolver,Settings.Global.ADB_ENABLED,-1)}
    fun usbEnabled(c:Context)=usbState(c)==UsbState.ON
    internal fun wirelessDebuggingState(c:Context)=UsbState.read{Settings.Global.getInt(c.contentResolver,"adb_wifi_enabled",-1)}
    fun wirelessDebuggingEnabled(c:Context)=wirelessDebuggingState(c)==UsbState.ON
    /** A known ON wins; absent evidence never authorizes work. Ordinary routes still require USB. */
    internal fun combineDebugging(usb:UsbState,wireless:UsbState,shizuku:Boolean):UsbState=when {
        !shizuku->usb
        usb==UsbState.ON||wireless==UsbState.ON->UsbState.ON
        usb==UsbState.OFF&&wireless==UsbState.OFF->UsbState.OFF
        else->UsbState.UNKNOWN
    }
    internal fun transportState(c:Context):UsbState {
        val usb=usbState(c)
        if(!ShizukuStart.chosen(c)||usb==UsbState.ON)return usb
        return combineDebugging(usb,wirelessDebuggingState(c),true)
    }
    fun transportEnabled(c:Context)=transportState(c)==UsbState.ON
    internal fun transportStopReason(c:Context,state:UsbState=transportState(c))=when {
        !ShizukuStart.chosen(c)->state.stopReason
        state==UsbState.OFF->WatchNotification.Reason.DEBUGGING_OFF
        state==UsbState.UNKNOWN->WatchNotification.Reason.DEBUGGING_STATE_UNKNOWN
        else->WatchNotification.Reason.STOPPED
    }
    private fun debuggingBlock(c:Context,state:UsbState)=
        (if(ShizukuStart.chosen(c))"DEBUGGING" else "USB")+(if(state==UsbState.OFF)"_OFF" else "_UNREADABLE")
    /** A failed settings read can recover silently. Only the waiting foreground visit samples it. */
    internal suspend fun awaitReadableUsb(c:Context,stillWanted:()->Boolean):Boolean {
        val reads=usbChanges.map{transportState(c)}
        var interval=1_250L
        while(stillWanted()){
            val state=withTimeoutOrNull(interval){reads.first{it!=UsbState.UNKNOWN}}
            if(state!=null)return state==UsbState.ON
            interval=(interval*2).coerceAtMost(30_000L)
        }
        return false
    }
    fun available(c:Context)=BackgroundWatch.enabled(c)&&!ShizukuStart.accessBlocked(c)&&transportEnabled(c)&&current?.binder?.isBinderAlive==true
    // Retain only an already authenticated owner while a settings read is unavailable. No work is authorized.
    private fun deferUsbRecheck(c:Context,binder:IBinder):Boolean=synchronized(queueLock){
        val owner=current?.takeIf{it.binder==binder&&binder.isBinderAlive}?:return false
        if(!BackgroundWatch.enabled(c)||ShizukuStart.accessBlocked(c)||owner.usbOffSeen||owner.usbRecheckExpired)return false
        val usb=transportState(c)
        if(usb==UsbState.OFF){owner.usbOffSeen=true;WatchRecoveryJob.cancel(c);return false}
        if(usb==UsbState.UNKNOWN&&owner.unreadableUsbReported.compareAndSet(false,true))
            if(!ShizukuStart.chosen(c))WatchDiagnostics.record(c,WatchDiagnostics.Event.USB_UNKNOWN)
        if(owner.usbRecheck!=null)return true
        val check=object:Runnable{
            override fun run(){
                synchronized(queueLock){
                    if(current!==owner||owner.usbRecheck!==this)return
                    owner.usbRecheck=null
                    val usb=transportState(c)
                    if(usb==UsbState.ON&&BackgroundWatch.enabled(c)&&!ShizukuStart.accessBlocked(c))resumeDeferred(c)
                    else {
                        owner.usbRecheckExpired=true
                        stop(c,transportStopReason(c,usb))
                    }
                }
                LifecycleEvents.changed()
            }
        }
        owner.usbRecheck=check
        if(handler.postDelayed(check,1_250L))true else {
            owner.usbRecheck=null
            owner.usbRecheckExpired=true
            false
        }
    }
    internal fun retryUsbContact(c:Context,binder:IBinder)=deferUsbRecheck(c,binder)
    private fun clearUsbRecheck(owner:Connection){
        owner.usbRecheck?.let(handler::removeCallbacks)
        owner.usbRecheck=null
    }
    private fun permitsContact(c:Context,binder:IBinder,onUnownedUsbUnknown:(()->Unit)?=null):Boolean=synchronized(queueLock){
        if(!BackgroundWatch.enabled(c)||ShizukuStart.accessBlocked(c))return false
        val usb=transportState(c)
        val owner=current
        if(owner==null&&usb==UsbState.UNKNOWN)onUnownedUsbUnknown?.invoke()
        if(owner!=null&&owner.binder==binder){
            if(usb==UsbState.UNKNOWN){
                if(owner.unreadableUsbReported.compareAndSet(false,true))if(!ShizukuStart.chosen(c))WatchDiagnostics.record(c,WatchDiagnostics.Event.USB_UNKNOWN)
            }else {
                owner.unreadableUsbReported.set(false)
                owner.usbOffSeen=usb==UsbState.OFF
                if(usb==UsbState.OFF){clearUsbRecheck(owner);WatchRecoveryJob.cancel(c)}
                owner.usbRecheckExpired=false
            }
        }
        return usb==UsbState.ON
    }
    internal fun owns(c:Context,binder:IBinder):Boolean=synchronized(queueLock){
        val owner=current ?: return false
        if(owner.binder!=binder||!binder.isBinderAlive||!permitsContact(c,binder))return false
        // A confirmed contact ends this gap. A later gap needs its own deadline.
        owner.confirmedContacts++
        clearUsbRecheck(owner)
        if(deferred.isNotEmpty()&&!BatchRuntime.state.value.busy)resumeDeferred(c)
        true
    }
    internal fun connected()=current?.binder?.isBinderAlive==true
    internal fun displayOwner():Any?=current?.takeUnless { it.needsInitialTargets }?.displayToken

    // attach() has queued the first target pass before publishing displayOwner.
    // Put only a completion marker on the serial worker, never UI work or another scan.
    internal suspend fun afterInitialPass(){
        val done=CompletableDeferred<Unit>()
        worker.execute { done.complete(Unit) }
        done.await()
    }
    internal fun observeContactPower(c:Context,binder:IBinder) {
        val ticket=synchronized(queueLock) {
            if(current?.binder!=binder)return
            val next=WatchPowerEvidence.reserveContact(!samplingPower.get()) ?: return
            samplingPower.set(true)
            next
        }
        // A slow power service must not stall the helper's reply or build up a diagnostic queue.
        try {
            diagnosticWorker.execute {
                try { WatchPowerEvidence.sample(c,ticket) }
                catch(_:RuntimeException) { /* Telemetry is optional when a system service is unavailable. */ }
                finally { samplingPower.set(false) }
            }
        } catch(_:java.util.concurrent.RejectedExecutionException) { samplingPower.set(false) }
    }
    internal fun exitReceiver(c:Context,binder:IBinder):IBinder?=synchronized(queueLock){
        val owner=current?.takeIf { it.binder==binder } ?: return null
        val watchId=owner.profile.optString("watchId")
        val attempt=owner.profile.optString("startAttempt")
        owner.exitReceiver ?: WatchExitReport.receiver(onPhase={WatchEvidence.phase(c,attempt,it)}) { reason ->
            WatchEvidence.exit(c,watchId,reason.name,attempt)
        }.also { owner.exitReceiver=it }
    }
    internal fun recordAttachedStartupFailure(c:Context,binder:IBinder,attempt:String)=synchronized(queueLock){
        val owner=current?.takeIf { it.binder==binder && it.profile.optString("startAttempt")==attempt } ?: return
        WatchEvidence.exit(c,owner.profile.optString("watchId"),WatchExitReason.STARTUP_EXCEPTION.name,attempt)
    }
    internal fun draining(binder:IBinder)=current?.binder==binder&&LocalAdbSession.busy
    internal fun recordExitReply(c:Context,binder:IBinder,unownedUsbUnknown:Boolean)=synchronized(queueLock){
        if(current?.binder==binder)WatchDiagnostics.record(c,WatchDiagnostics.Event.ACTIVE_REFUSED)
        else if(current==null&&unownedUsbUnknown&&BackgroundWatch.enabled(c)&&!unownedUsbReported){
            unownedUsbReported=true
            WatchDiagnostics.record(c,WatchDiagnostics.Event.UNOWNED_USB_UNKNOWN)
        }
    }
    private val initLock=Any()
    fun initialize(context:Context){if(!BackgroundWatch.enabled(context))return
        val c=context.applicationContext
        synchronized(initLock){
            if(initialized)return
            synchronized(queueLock){
                if(c.getSharedPreferences("ui-state",0).getBoolean("watchRunning",false)&&current==null)awaitReport(c)
            }
            registerObservers(c)
            synchronized(queueLock){
                val prefs=c.getSharedPreferences("ui-state",0)
                val usb=transportState(c)
                if(BackgroundWatch.enabled(c)&&usb!=UsbState.ON&&(prefs.getBoolean("watchRunning",false)||WatchNotification.unconfirmed(c))&&
                    (current!=null||usb==UsbState.OFF)){
                    clearReportWait()
                    recordAvailability(c,transportStopReason(c,usb))
                }
            }
            initialized=true
        }
    }
    private fun registerObservers(c:Context){
        app=c
        BatchRuntime.onIdle=::foregroundIdle
        val observer=object:ContentObserver(handler){
            override fun onChange(selfChange:Boolean){
                usbChanges.value++
                runCatching{state(c)}
                synchronized(queueLock){
                    if(!BackgroundWatch.enabled(c))return
                    val usb=transportState(c)
                    if(usb!=UsbState.ON)stop(c,transportStopReason(c,usb))
                    else if(!BatchRuntime.state.value.busy)resumeDeferred(c)
                }
            }
        }
        try{
            c.contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ADB_ENABLED),false,observer)
            c.contentResolver.registerContentObserver(Settings.Global.getUriFor("adb_wifi_enabled"),false,observer)
            wifiObserver=WifiConnection.observe(c){state(c)}
            state(c)
        }catch(e:Exception){
            runCatching{c.contentResolver.unregisterContentObserver(observer)}
            runCatching{wifiObserver?.close()};wifiObserver=null
            throw e
        }
    }
    private fun state(c:Context){
        val usb=when(usbState(c)){UsbState.ON->"1";UsbState.OFF->"0";UsbState.UNKNOWN->"unknown"}
        val next="usbDebugging=$usb wirelessDebugging=${Settings.Global.getInt(c.contentResolver,"adb_wifi_enabled",0)} wifi=${Settings.Global.getInt(c.contentResolver,"wifi_on",0)} wifiConnected=${if(WifiConnection.connected(c))1 else 0} watchRunning=${available(c)}"
        synchronized(queueLock){if(next==states)return;states=next}
        WatchLog.event("state",next)
    }
    /** Called only by the protected provider, with Binder shell UID already checked. */
    internal fun attach(c:Context,binder:IBinder,profile:JSONObject,apk:String,version:Long,deferTargets:Boolean=false,onUnownedUsbUnknown:(()->Unit)?=null):Boolean {
        if(!permitsContact(c,binder,onUnownedUsbUnknown))return false
        require(apk==c.applicationInfo.sourceDir&&version==BuildConfig.VERSION_CODE.toLong())
        @Suppress("DEPRECATION")
        require(profile.getLong("appUpdatedAt")==c.packageManager.getPackageInfo(c.packageName,0).lastUpdateTime)
        require(profile.getInt("watchProtocol")==1&&profile.getString("watchId").isNotBlank()&&binder.interfaceDescriptor==WatchProtocol.DESCRIPTOR)
        LocalAdbPolicy.validateShell(profile.getInt("uid"),profile.getString("selinux"))
        LocalAdbPolicy.validateProfile(profile.getBoolean("abiVerified"),profile.getString("fingerprint"),Build.FINGERPRINT)
        val ui=c.getSharedPreferences("ui-state",0)
        val sameHelper:Boolean
        val newConnection:Boolean
        val owner:Connection
        synchronized(queueLock){
            // The remote proof can block while USB or the user's watch switch is turned off.
            if(!permitsContact(c,binder,onUnownedUsbUnknown))return false
            val previous=current
            newConnection=previous?.binder!=binder
            sameHelper=ui.getString("watchId",null)==profile.getString("watchId")
            if(newConnection){
                // A second launch cannot silently replace an existing live owner.
                if(previous?.binder?.isBinderAlive==true)return false
                val death=IBinder.DeathRecipient{helperDied(c,binder)}
                binder.linkToDeath(death,0)
                if(!permitsContact(c,binder,onUnownedUsbUnknown)||!binder.isBinderAlive){
                    runCatching{binder.unlinkToDeath(death,0)}
                    return false
                }
                eventReceipts=WatchReceipts()
                previous?.let{CurrentReadRecovery.cancelOwner(it)}
                current=Connection(binder,profile,death,sameHelper)
                WatchPowerEvidence.beginSession(c)
                if(!sameHelper) WatchEvidence.attached(c,profile.optString("startAttempt"),profile.optBoolean("externalStart"))
                unownedUsbReported=false
                LocalAdbSession.rememberRegion(c,profile)
            }else{
                if(!owns(c,binder))return false
            }
            owner=checkNotNull(current)
            // A mode change may cancel the schedule while retaining this same authenticated helper.
            if (profile.optString("ownerLock") == "abstract-v1") runCatching { WatchSafetyNetJob.attached(c) }
                .onFailure { WatchLog.event("state", "safetyNetScheduleUnavailable") }
            val repair=ui.contains("watchStopNotified")||ui.contains("watchUsbBackNotified")
            if(newConnection||repair||!ui.getBoolean("watchRunning",false)){
                if(!sameHelper||contactDelayed||repair)
                    WatchDiagnostics.record(c,if(sameHelper)WatchDiagnostics.Event.ATTACH_SAME else WatchDiagnostics.Event.ATTACH_NEW)
                clearReportWait()
                BackgroundWatch.running(c)
                UpdateRecheck.cancel(c)
                WatchRecoveryJob.attached(c)
                WatchLog.event("state","watchRunning=true sameHelper=$sameHelper pid=${profile.getInt("pid")} packageEvents=${profile.optBoolean("packageEvents")} permissionEvents=${profile.optBoolean("permissionEvents")}")
                attaching.countDown()
            }else if(!owner.needsInitialTargets&&owner.retryOnContact.isEmpty())return true
        }
        // No journal I/O on the helper's initial handshake. Only the empty initial packet
        // may take this path. The next ordinary state call revalidates the owner and settings.
        if(deferTargets)return true
        synchronized(owner){
            val targets=if(owner.needsInitialTargets)attachTargets(JournalStore(c).entries(),owner.sameHelper) else emptySet()
            synchronized(queueLock){
                if(current!==owner||!owns(c,binder))return false
                val work=targets+owner.retryOnContact
                if(work.isNotEmpty()&&!signal(c,work))return false
                // If the host dies between the two calls the next host must still scan a new helper.
                if(owner.needsInitialTargets)ui.edit().putString("watchId",owner.profile.getString("watchId")).apply()
                owner.needsInitialTargets=false
                owner.retryOnContact.clear()
            }
        }
        LifecycleEvents.changed()
        return true
    }
    /** What a newly attached helper checks. A new helper (watch start, restart, update): every app it guards. The same helper
     *  finding a revived app process (Android ends the idle process; the helper's 60 s report starts it again, about 90 times
     *  a day on the Fold7, each time re-reading all 214 apps): only apps with work left, since the helper kept watching the
     *  others and reports their changes as events (1.3.2). */
    internal fun attachTargets(entries:List<Entry>,sameHelper:Boolean)=entries.filter{WatchPolicy.eligible(it)&&!(sameHelper&&it.state==TargetState.APPLIED)}.map{it.identity.packageName}.toSet()
    // Like the helper's 60-second heartbeat, Handler delays count awake time. Let a missed heartbeat recover.
    private const val REPORT_CHECK_MS=75_000L
    private var reportCheck:Runnable?=null
    private var contactDelayed=false
    /** All contact transitions, including timeout delivery, are serialized with attach/death. */
    private fun clearReportWait(){
        reportCheck?.let(handler::removeCallbacks)
        reportCheck=null;contactDelayed=false
    }
    private fun awaitReport(c:Context){
        if(reportCheck!=null||WatchNotification.contactNoticeHandled(c))return
        val check=object:Runnable{
            override fun run(){
                synchronized(queueLock){
                    if(reportCheck!==this)return
                    if(!BackgroundWatch.enabled(c)||available(c)){clearReportWait();return}
                    val usb=transportState(c)
                    if(usb==UsbState.OFF){
                        clearReportWait()
                        recordAvailability(c,transportStopReason(c,usb))
                    }else if(!contactDelayed){
                        contactDelayed=true
                        WatchDiagnostics.record(c,WatchDiagnostics.Event.CONTACT_DELAYED)
                        handler.postDelayed(this,REPORT_CHECK_MS)
                        return
                    }else{
                        reportCheck=null
                        WatchNotification.contactMissing(c)
                    }
                }
                LifecycleEvents.changed()
            }
        }
        reportCheck=check
        handler.postDelayed(check,REPORT_CHECK_MS)
    }
    internal fun startupFailed(c:Context){
        lost(c)
    }
    internal fun initFailed(c:Context){
        WatchDiagnostics.record(c,WatchDiagnostics.Event.INIT_FAILED)
        lost(c)
    }

    private fun lost(c:Context){
        synchronized(queueLock){
            val usb=transportState(c)
            when{
                !BackgroundWatch.enabled(c)->clearReportWait()
                ShizukuStart.accessBlocked(c)->{clearReportWait();recordAvailability(c,WatchNotification.Reason.STOPPED)}
                usb==UsbState.UNKNOWN&&current==null->awaitReport(c)
                usb!=UsbState.ON->{clearReportWait();recordAvailability(c,transportStopReason(c,usb))}
                available(c)->recordAvailability(c)
                else->awaitReport(c)
            }
        }
        LifecycleEvents.changed()
    }

    private fun helperDied(c:Context,binder:IBinder){
        synchronized(queueLock){
            if(current?.binder!=binder)return
            current?.let { owner ->
                WatchEvidence.died(c,owner.profile.optString("watchId"),owner.profile.optString("startAttempt"))
                WatchPowerEvidence.died(c)
                clearUsbRecheck(owner)
                CurrentReadRecovery.cancelOwner(owner)
            }
            current=null
            clearReportWait()
            WatchDiagnostics.record(c,WatchDiagnostics.Event.BINDER_DIED)
            // The helper can report death before the main-thread USB observer runs. Preserve an OFF
            // actually seen here even if USB comes back before the later scheduling eligibility read.
            val deathUsb = transportState(c)
            recordAvailability(c, transportStopReason(c,deathUsb))
            if (deathUsb == UsbState.OFF) WatchRecoveryJob.cancel(c) else WatchRecoveryJob.died(c)
        }
        LifecycleEvents.changed()
    }

    /** An update invalidates the old installation, but the new helper can attach before the broadcast arrives. */
    internal fun packageReplaced(c:Context){
        synchronized(queueLock){
            if(BackgroundWatch.enabled(c))WatchDiagnostics.record(c,WatchDiagnostics.Event.APP_UPDATED)
            lifecycleNotice(c,WatchNotification.Reason.STOPPED)
        }
        LifecycleEvents.changed()
    }

    internal fun bootCompleted(c:Context)=synchronized(queueLock){
        lifecycleNotice(c,WatchNotification.Reason.BOOT)
    }
    /** A delayed broadcast can arrive after the current installation's authenticated helper. */
    private fun lifecycleNotice(c:Context,reason:WatchNotification.Reason) {
        clearReportWait()
        val usb=transportState(c)
        if(connected()&&BackgroundWatch.enabled(c)){
            if(usb!=UsbState.OFF){
                if(reason==WatchNotification.Reason.BOOT)WatchDiagnostics.record(c,WatchDiagnostics.Event.BOOT)
                if(usb==UsbState.UNKNOWN)stop(c,transportStopReason(c,usb))
                else if(reason!=WatchNotification.Reason.BOOT)BackgroundWatch.running(c)
                return
            }
        }
        if(usb==UsbState.OFF){
            WatchRecoveryJob.cancel(c)
            if(connected()&&BackgroundWatch.enabled(c))stop(c,transportStopReason(c,usb))
        }
        WatchNotification.stopped(c,reason)
    }

    internal fun watchDisabled(c:Context)=synchronized(queueLock){
        if(!BackgroundWatch.enabled(c)){
            WatchRecoveryJob.cancel(c)
            current?.let(::clearUsbRecheck)
            clearReportWait()
            WatchNotification.clearDisabled(c)
        }
    }

    /** Caller holds queueLock so a late failure cannot overwrite a verified attachment. */
    private fun recordAvailability(c:Context,reason:WatchNotification.Reason=transportStopReason(c)){
        if(reason.debuggingOff)WatchRecoveryJob.cancel(c)
        if(available(c))BackgroundWatch.running(c) else {
            if(reason.debuggingUnknown&&current?.let{deferUsbRecheck(c,it.binder)}==true)return
            runCatching{state(c)}
            WatchNotification.stopped(c,reason)
        }
    }
    internal fun config(c:Context)=JSONArray(JournalStore(c).entries().filter(WatchPolicy::eligible).map{e->JSONObject().put("package",e.identity.packageName).put("uid",e.identity.uid)})
    /** The journal is authoritative even if the optional event-filter refresh fails. No new connection or writes. */
    internal fun refreshManagedTargets(c:Context) {
        check(LocalAdbSession.busy)
        val owner=current?:return
        if(available(c))runCatching{timedRpc(c,owner,WatchProtocol.CONFIGURE,JSONObject().put("targets",config(c)),10_000)}
    }
    const val UNRESPONSIVE="백그라운드 감시가 응답하지 않아요. 휴대폰을 다시 시작한 뒤 Wi-Fi에 연결된 상태에서 bluedotOFF를 열거나, PC에서 시작 명령을 다시 실행해주세요."
    const val UNRESPONSIVE_SHIZUKU="백그라운드 감시가 응답하지 않아요. 휴대폰을 다시 시작한 뒤 Shizuku가 켜져 있는지 확인해주세요."
    /** Shizuku mode needs neither Wi-Fi nor a PC: its restart guidance names Shizuku instead. */
    fun unresponsive(c:Context?)=if(c!=null&&ShizukuStart.chosen(c))UNRESPONSIVE_SHIZUKU else UNRESPONSIVE
    private val rpcThreads=java.util.concurrent.Executors.newCachedThreadPool()
    /** B-3: a helper that is alive but silent must not hold the app's session forever. Reads and control calls get a
     *  deadline; a permission write never does (it is never retried elsewhere, so a late answer cannot write twice).
     *  The stuck call stays on its own thread; the caller gets a clear error instead of waiting. */
    private fun timedRpc(c:Context,connection:Connection,code:Int,request:JSONObject,ms:Long):JSONObject {
        val call=rpcThreads.submit<JSONObject>{rpc(connection,code,request)}
        return try{call.get(ms,java.util.concurrent.TimeUnit.MILLISECONDS)}
        catch(_:java.util.concurrent.TimeoutException){WatchLog.event("state","helperUnresponsive code=$code op=${request.optString("op")}");throw UnresponsiveHelperException(unresponsive(c))}
        catch(e:java.util.concurrent.ExecutionException){throw e.cause?:e}
    }
    private fun isRead(request:JSONObject)=request.optString("op").let{it.startsWith("GET_")||it in setOf("PROFILE","HEALTH")}
    private fun rpc(connection:Connection,code:Int,request:JSONObject):JSONObject {
        val encoded=request.toString();require(encoded.toByteArray().size<=WatchProtocol.MAX_REQUEST)
        val data=Parcel.obtain();val reply=Parcel.obtain()
        try{
            data.writeInterfaceToken(WatchProtocol.DESCRIPTOR);data.writeString(encoded)
            check(connection.binder.transact(code,data,reply,0));reply.readException()
            val text=reply.readString()?:error("Watch response missing");check(text.toByteArray().size<=WatchProtocol.MAX_RESPONSE&&reply.dataAvail()==0)
            return JSONObject(text)
        }finally{reply.recycle();data.recycle()}
    }
    internal class Session(private val c:Context,private val connection:Connection) {
        fun <T> run(block:(LocalAdbBackend)->T):T {
            check(current===connection&&available(c)&&LocalAdbSession.busy)
            return try{block(LocalAdbBackend(c,connection.profile){request->
                check(current===connection&&connection.binder.isBinderAlive)
                try{if(isRead(request))timedRpc(c,connection,WatchProtocol.REQUEST,request,30_000) else rpc(connection,WatchProtocol.REQUEST,request)}catch(e:SecurityException){throw HelperOperationRejectedException()}
            })}finally{if(current===connection&&available(c))runCatching{timedRpc(c,connection,WatchProtocol.CONFIGURE,JSONObject().put("targets",config(c)),10_000)} }
        }
    }
    internal fun <T> exclusive(c:Context,block:(Session)->T):T=LocalAdbSession.exclusive {
        val connection=current?:error("Watch helper unavailable")
        check(available(c))
        block(Session(c,connection))
    }
    /** Start only during a visible app visit, through the existing authenticated wireless path. Never turn USB ON. */
    /** [afterRestart]: the opted-in restart/death jobs may start without a visible screen. */
    internal fun ensureStarted(c:Context,userAction:Boolean=false,afterRestart:Boolean=false,
                      safetyToken:String?=null,once:String?=null,
                      origin:WatchEvidence.Origin=if(afterRestart)WatchEvidence.Origin.AUTOMATIC else WatchEvidence.Origin.VISIT,
                      onWait:((StartWait)->Unit)?=null,onBlocked:((WatchRecoveryJob.Block)->Unit)?=null,
                      stillWanted:()->Boolean={true}):Boolean {
        if(!stillWanted())return false
        if(!BackgroundWatch.enabled(c))return false
        try{initialize(c)}catch(e:Exception){initFailed(c);return available(c)}
        if(available(c))return true
        val usb=transportState(c)
        if(usb!=UsbState.ON){
            if(usb==UsbState.UNKNOWN)onWait?.invoke(StartWait.UsbRead)
            WatchEvidence.blocked(c,debuggingBlock(c,usb))
            lost(c);return false
        }
        if (afterRestart) {
            // Avoid a cold 90-second wait when the persisted budget already forbids another automatic try.
            WatchRecoveryJob.automaticBlock(c, record=false, safetyToken=safetyToken, once=once)?.let { block ->
                WatchEvidence.blocked(c,"AUTO_RECOVERY_PAUSED",block)
                onBlocked?.invoke(block)
                return available(c)
            }
            if (!WatchSafetyNetJob.awaitContact(c, stillWanted)) return available(c)
            if (available(c)) return true
        }
        val finished=synchronized(queueLock){
            val now=SystemClock.elapsedRealtime()
            activeStart?.let{onWait?.invoke(StartWait.InFlight(it));return false}
            if(!userAction&&lastStart>0&&now-lastStart<30_000){
                val wirelessReady=lastStartNeededWireless&&runCatching { WirelessControls(c).wireless }.getOrDefault(false)
                if(!wirelessReady){
                    onWait?.invoke(StartWait.Cooldown(lastStart+30_000))
                    return false
                }
            }
            lastStartNeededWireless=false
            lastStart=now;attaching=CountDownLatch(1)
            CompletableDeferred<Unit>().also{activeStart=it}
        }
        val attempt=java.util.UUID.randomUUID()
        var stage="WIRELESS_PREPARATION"
        var withdrawal:String?=null
        var refusedBeforeLease=false
        fun wanted():Boolean{
            withdrawal=if(!stillWanted()||!BackgroundWatch.enabled(c))"VISIT_ENDED" else when(transportState(c)){
                UsbState.ON->null
                UsbState.OFF->debuggingBlock(c,UsbState.OFF)
                UsbState.UNKNOWN->debuggingBlock(c,UsbState.UNKNOWN)
            }
            return withdrawal==null
        }
        fun withdrawn():Boolean {
            synchronized(queueLock){lastStart=0}
            WatchEvidence.hostFailure(c,attempt.toString(),withdrawal?:"VISIT_ENDED")
            if(withdrawal=="USB_UNREADABLE"||withdrawal=="DEBUGGING_UNREADABLE")onWait?.invoke(StartWait.UsbRead)
            return available(c)
        }
        fun admitted(shizuku:Boolean) {
            WatchEvidence.admitted(c,attempt.toString(),origin,shizuku,afterRestart)
        }
        fun automaticAllowed():Boolean {
            if(!afterRestart)return true
            val block=WatchRecoveryJob.automaticBlock(c, record=true, safetyToken=safetyToken, once=once)?:return true
            // A refused background attempt must not impose a new cooldown on a Home visit.
            synchronized(queueLock){lastStart=0}
            WatchEvidence.blocked(c,"AUTO_RECOVERY_PAUSED",block)
            onBlocked?.invoke(block)
            return false
        }
        try{
            if(attaching.await(500,TimeUnit.MILLISECONDS)&&available(c))return true
            if(!stillWanted()){synchronized(queueLock){lastStart=0};return false}
            // A start blocked before any connection is not a try: Wi-Fi turned on seconds later must not wait 30 s (owner 2026-10-26).
            val screenEligible=ForegroundState.active||afterRestart
            if(ShizukuStart.chosen(c)){
                // Shizuku mode (1.3.6, issue #10): only Shizuku starts the helper, no Wi-Fi or wireless debugging; when
                // Shizuku is off the screens say so, there is no wireless fallback (owner 2026-11-29).
                if(!wanted())return withdrawn()
                val shizuku=ShizukuStart.state(c)
                if(shizuku!=ShizukuStart.State.READY){
                    WatchEvidence.blocked(c,"SHIZUKU_${shizuku.name}")
                    WatchLog.event("state","watchStartBlocked shizuku=$shizuku");synchronized(queueLock){lastStart=0};lost(c);return available(c)
                }
                if(!wanted())return withdrawn()
                if(!ShizukuStart.chosen(c)){withdrawal="VISIT_ENDED";return withdrawn()}
                if(!automaticAllowed())return false
                admitted(true)
                stage="RESIDENT_LAUNCH"
                WatchEvidence.entered(c,attempt.toString(),stage)
                val started=ShizukuStart.launch(c){
                    (wanted()&&ShizukuStart.chosen(c)&&ShizukuStart.state(c)==ShizukuStart.State.READY).also{if(!it){
                        withdrawal=withdrawal?:if(ShizukuStart.chosen(c))"SHIZUKU_UNAVAILABLE" else "VISIT_ENDED"
                        refusedBeforeLease=true
                    }}
                }
                if(!started&&refusedBeforeLease)return withdrawn()
                WatchLog.event("state","shizukuLaunch ok=$started")
                check(started){"Shizuku start failed"}
                stage="HANDSHAKE_WAIT"
                WatchEvidence.entered(c,attempt.toString(),stage)
                val contacted=attaching.await(10,TimeUnit.SECONDS)
                val ready=contacted&&available(c)
                if(!ready)stage=if(contacted)"HANDSHAKE_UNAVAILABLE" else "HANDSHAKE_TIMEOUT"
                check(ready){"Watch helper handshake failed"}
                WatchEvidence.availableAfterStart(c,attempt.toString())
                return true
            }
            if(!screenEligible||!WifiConnection.connected(c)){
                WatchEvidence.blocked(c,if(screenEligible)"WIFI_DISCONNECTED" else "SCREEN_NOT_ACTIVE")
                WatchLog.event("state","watchStartBlocked foreground=${ForegroundState.active} wifiConnected=${WifiConnection.connected(c)}");synchronized(queueLock){lastStart=0};lost(c);return available(c)
            }
            if(!wanted())return withdrawn()
            if(!automaticAllowed())return false
            admitted(false)
            WatchEvidence.entered(c,attempt.toString(),stage)
            var launched=false
            WirelessWork.run(c,true,hold=false,forceWireless=true,noScreen=afterRestart,stillWanted={
                wanted().also{if(!it)refusedBeforeLease=true}
            }){
                if(!wanted())return@run
                if(!available(c)&&c.getSharedPreferences("ui-state",0).getBoolean("watchRunning",false))
                    WatchDiagnostics.record(c,WatchDiagnostics.Event.RESTART_REQUESTED)
                stage="RESIDENT_LAUNCH"
                WatchEvidence.entered(c,attempt.toString(),stage)
                it.startWatch(attempt)
                launched=true
                stage="LAUNCH_CLEANUP"
            }
            if(!launched)return withdrawn()
            stage="HANDSHAKE_WAIT"
            WatchEvidence.entered(c,attempt.toString(),stage)
            val contacted=attaching.await(10,TimeUnit.SECONDS)
            val ready=contacted&&available(c)
            if(!ready)stage=if(contacted)"HANDSHAKE_UNAVAILABLE" else "HANDSHAKE_TIMEOUT"
            check(ready){"Watch helper handshake failed"}
            WatchEvidence.availableAfterStart(c,attempt.toString())
            return true
        }catch(e:Exception){
            if(refusedBeforeLease)return withdrawn()
            val detail=when(e){
                is LocalAdbStageException -> e.state.name
                is WirelessWork.ServiceNotFound -> "ADB_DISCOVERY_FAILED"
                is AdbIdentityCorruptException -> "KEY_CORRUPT"
                is WirelessWork.WirelessRequired -> "WIRELESS_REQUIRED"
                is AutoBlocker.EnableRefused -> "WIRELESS_ENABLE_REFUSED"
                is AutoBlocker.EnableFailed -> "WIRELESS_ENABLE_FAILED"
                is IllegalStateException -> when(e.message) {
                    "DEVELOPER_OPTIONS_OFF" -> "DEVELOPER_OPTIONS_OFF"
                    "WIRELESS_DEBUGGING_OFF" -> "WIRELESS_DEBUGGING_OFF"
                    "NOT_PAIRED" -> "NOT_PAIRED"
                    else -> stage
                }
                else -> stage
            }
            WatchEvidence.hostFailure(c,attempt.toString(),detail)
            WatchLog.event("state","watchStartFailed=${e.javaClass.simpleName}")
            if(e is WirelessWork.WirelessRequired)synchronized(queueLock){lastStartNeededWireless=true}
            // A refused key (the pairing expired) is not a try either: pairing again seconds later starts at once (Fold7 2026-10-29).
            if((e as? LocalAdbStageException)?.state==LocalAdbState.ADB_AUTHENTICATION_FAILED)synchronized(queueLock){lastStart=0}
            startupFailed(c);return available(c)}
        finally{
            synchronized(queueLock){activeStart=null}
            finished.complete(Unit)
        }
    }
    /** Drain a started operation, then discard the queue only if the stop is still required. */
    fun stop(c:Context,reason:WatchNotification.Reason=WatchNotification.Reason.STOPPED){
        val (owner,contactAtStop)=synchronized(queueLock){
            // OFF callers hold queueLock from their observation through this enqueue, so a
            // replacement cannot attach between that observation and durable cancellation.
            if(reason.debuggingOff)WatchRecoveryJob.cancel(c)
            if(reason.debuggingUnknown&&current?.let{deferUsbRecheck(c,it.binder)}==true)return
            current to current?.confirmedContacts
        }
        worker.execute{stopCurrent(c,reason,onlyIfDisabled=true,expectedOwner=owner,contactAtStop=contactAtStop)}
    }
    fun stopNow(c:Context,reason:WatchNotification.Reason=WatchNotification.Reason.STOPPED)=stopCurrent(c,reason,onlyIfDisabled=false)
    private fun stopCurrent(c:Context,reason:WatchNotification.Reason,onlyIfDisabled:Boolean,expectedOwner:Connection?=null,contactAtStop:Long?=null)=LocalAdbSession.exclusive {
        val (previous,receipts)=synchronized(queueLock){
            if(onlyIfDisabled&&current!==expectedOwner)return@exclusive
            val usb=transportState(c)
            if(onlyIfDisabled&&BackgroundWatch.enabled(c)&&!ShizukuStart.accessBlocked(c)){
                if(expectedOwner==null&&usb==UsbState.UNKNOWN&&reason.debuggingUnknown){
                    awaitReport(c)
                    return@exclusive
                }
                if(usb==UsbState.ON){
                    if(!BatchRuntime.state.value.busy)resumeDeferred(c)
                    return@exclusive
                }
                // A confirmed contact may have ended the outage that queued this stop.
                val recoveredSinceOff=reason.debuggingOff&&expectedOwner?.confirmedContacts!=contactAtStop
                if(usb==UsbState.UNKNOWN&&(reason.debuggingUnknown||recoveredSinceOff)&&
                    expectedOwner!=null&&deferUsbRecheck(c,expectedOwner.binder))return@exclusive
            }
            // Commit the observed OFF before a slow STOP RPC can outlive it. Owner/grace checks above
            // still prevent an old queued stop from cancelling a verified replacement.
            if(reason.debuggingOff||usb==UsbState.OFF)WatchRecoveryJob.cancel(c)
            pending.clear();deferred.clear()
            val old=current;old?.let{clearUsbRecheck(it);CurrentReadRecovery.cancelOwner(it)};current=null;clearReportWait();old to eventReceipts
        }
        if(previous!=null){
            WatchEvidence.stopRequested(c,previous.profile.optString("watchId"),reason,previous.profile.optString("startAttempt"))
            runCatching{timedRpc(c,previous,WatchProtocol.STOP,JSONObject(),10_000)}
            runCatching{previous.binder.unlinkToDeath(previous.death,0)}
        }
        synchronized(queueLock){
            if(eventReceipts!==receipts)return@synchronized
            val now=if(reason.debuggingOff||reason.debuggingUnknown)transportStopReason(c) else reason
            recordAvailability(c,now)
        }
    }
    internal fun usbMayBeBack(c:Context)=synchronized(queueLock){
        if(transportState(c)==UsbState.OFF)WatchRecoveryJob.cancel(c)
        if(reportCheck==null&&!WatchNotification.unconfirmed(c)&&!ShizukuStart.accessBlocked(c)&&transportEnabled(c)&&BackgroundWatch.enabled(c)&&!available(c))WatchNotification.usbBack(c)
    }
    /** Receiver/provider merely enqueue names. No Binder thread holds a client lock while calling back into the helper. */
    /** First change signal of the current queue (elapsedRealtime), for the B-4 timing line. */
    @Volatile private var firstSignalAt=0L
    @Volatile private var workFailures=0
    /** Apps a watch run read to an end (still hidden, hidden again, or left for a reason); guarded by [queueLock]. An app
     *  skipped by the retry pause, put off for the app's own work or not reached is not here (GPT rc11 review). */
    private val checked=HashSet<String>()
    /** Only count confirmed rewrites from rounds that dequeued after this particular tap. Guarded by queueLock. */
    private class WidgetTap(val owner:Connection,val targets:Set<String>){val written=mutableSetOf<String>()}
    private var widgetTap:WidgetTap?=null
    /** Widget "지금 확인" (owner 2026-10-29): every app the watch guards goes through the same check as after a change
     *  event (an app still hidden is only read). [done] gets true only when every one of them was read to an end; an app
     *  waiting for its retry is not read here, so it keeps [done] false (Codex review 2026-11-06). */
    fun checkNow(c:Context,done:(Boolean,Int)->Unit){
        val eligible=JournalStore(c).entries().filter(WatchPolicy::eligible)
        val names=eligible.filterNot(WatchPolicy::retrying).map{it.identity.packageName}.toSet()
        val waiting=eligible.any(WatchPolicy::retrying)
        val owner=current
        if(owner==null||!available(c)){done(false,0);return}
        val tap=WidgetTap(owner,names)
        val failures=workFailures
        synchronized(queueLock){checked-=names;widgetTap=tap}
        signal(c,names)
        // The single worker runs this after the queue that holds [names].
        worker.execute{
            val (complete,count)=synchronized(queueLock){
                if(widgetTap===tap)widgetTap=null
                (current===owner&&checked.containsAll(names)) to tap.written.size
            }
            done(!waiting&&complete&&available(c)&&workFailures==failures,count)
        }
    }
    internal fun receiveEvents(c:Context,binder:IBinder,packet:Map<String,Long>,eligible:Set<String>):WatchReceipt=synchronized(queueLock){
        if(current?.binder!=binder||!available(c))return WatchReceipt()
        val work=eventReceipts.receive(packet,eligible)
        if(work.isNotEmpty())signal(c,work)
        eventReceipts.receipt(packet,eligible)
    }
    internal fun signal(c:Context,packages:Set<String>):Boolean {
        if(!available(c))return false
        synchronized(queueLock){if(pending.isEmpty())firstSignalAt=SystemClock.elapsedRealtime();pending+=packages;if(queued)return true;queued=true}
        worker.execute{
            var inFlight=emptySet<String>()
            var admissionOwner:WatchReceipts?=null
            var withoutRevision=emptySet<String>()
            try{
                while(true){
                    admissionOwner=null
                    val signalAt=synchronized(queueLock){firstSignalAt};val workerAt=SystemClock.elapsedRealtime()
                    val tap:WidgetTap?
                    val (names,receipts,revisions)=synchronized(queueLock){
                        tap=widgetTap
                        val batch=pending.toSet()
                        pending.clear()
                        Triple(batch,eventReceipts,eventReceipts.starting(batch))
                    }
                    inFlight=names
                    if(names.isEmpty())break
                    if(!availableForQueued(c,names)){CurrentReadRecovery.end(names);runCatching{ReapplyNotification.watchFinished(c,names)};break}
                    admissionOwner=receipts
                    withoutRevision=names-revisions.keys
                    exclusive(c){session->
                        val lockAt=SystemClock.elapsedRealtime()
                        if(BatchRuntime.state.value.busy){synchronized(queueLock){deferred+=names};return@exclusive}
                        session.run{active->
                            // From this point the per-target accounting below owns retries.
                            admissionOwner=null
                            val handled=mutableSetOf<String>()
                            val errors=mutableSetOf<String>()
                            val settled=mutableSetOf<String>()
                            val readOwner=current
                            val endedReadFailures=mutableSetOf<String>()
                            val needsTimer=mutableSetOf<String>()
                            try {
                                val readyAt=SystemClock.elapsedRealtime();val firstRead=HashMap<String,Long>();val rewrote=HashSet<String>()
                                val holds=mutableMapOf<String,Int>()
                                val started=SystemClock.elapsedRealtime()
                                val wall=System.currentTimeMillis()
                                val confirmedWrites=HashSet<String>()
                                val entries=JournalStore(c).entries()
                                CurrentReadRecovery.reconcile(c,entries)
                                val retrying=entries.filter(WatchPolicy::retrying).associateBy{it.identity.packageName}
                                val allowed=names.filter{p->cooldown.allowed(p,started)&&retrying[p]?.let{retry(c).allowed(it,wall,synchronized(queueLock){settledNow.remove(p)})}!=false&&CurrentReadRecovery.admit(p)}.toSet()
                                if(revisions.isNotEmpty()){
                                    // A restored/incomplete group has no unit. Journal-owned retries keep
                                    // their existing timer and budget instead of running on each heartbeat.
                                    val units=WatchPolicy.units(entries,revisions.keys).flatten().mapTo(mutableSetOf()){it.identity.packageName}
                                    handled+=revisions.keys-units
                                    needsTimer+=(revisions.keys intersect retrying.keys)-allowed
                                }
                                // A temporary permission mismatch or an interrupted check is not a success.
                                for (entry in entries) {
                                    if (entry.identity.packageName in names && (entry.restoreRequested || !entry.enabled ||
                                            entry.state==TargetState.APPLIED && entry.settlingVerified))
                                        retry(c).succeeded(entry.identity.packageName)
                                }
                                WatchEngine(active,JournalStore(c),System::currentTimeMillis,{BootSession.current(c)},observe={phase,s,wrote->if(wrote)rewrote+=s.identity.packageName;active.recordVerification(phase,s,wrote)},
                                    onVerificationRetry={summary->
                                        WatchDiagnostics.verificationRetry(c,summary)
                                        WatchLog.event("verificationRetry","waits="+summary.waits+" plannedMs="+summary.plannedMs+
                                            " attempts="+summary.attempts+" verified="+summary.verified)
                                    },
                                    onSkip={pkgs,reason->
                                        if(reason!="stillHidden")holds[reason]=(holds[reason]?:0)+pkgs.size
                                        if(reason==WatchEngine.INTERRUPTED)settled+=pkgs else {
                                            handled+=pkgs
                                            synchronized(queueLock){checked+=pkgs}
                                        }
                                        WatchLog.event("skip","pkg=${pkgs.joinToString(",")} reason=$reason")
                                    },
                                    beforeAttempt={entries->entries.filter(WatchPolicy::retrying).forEach{retry(c).tried(it.identity.packageName,System.currentTimeMillis())}},
                                    onReread={pkgs,matched->WatchLog.event("reread","pkg=${pkgs.joinToString(",")} matched=$matched")},
                                    onRead={pkgs->CurrentReadRecovery.complete(c,pkgs);pkgs.forEach{firstRead.putIfAbsent(it,SystemClock.elapsedRealtime())}},
                                    onReadUnavailable={unit,error->
                                        val owner=readOwner
                                        if(!CurrentReadIssue.retryable(error)){CurrentReadRecovery.end(unit.map{it.identity.packageName});false}
                                        else {
                                            val waiting=owner!=null&&CurrentReadRecovery.defer(c,owner,unit,error,
                                                isCurrent={current===owner&&owner.binder.isBinderAlive&&available(c)},
                                                signal={signal(c,it)},finished={runCatching{ReapplyNotification.watchFinished(c,it)}})
                                            if(!waiting){
                                                val failedNames=unit.map{it.identity.packageName}
                                                CurrentReadRecovery.end(failedNames)
                                                if(owner!=null&&current===owner&&owner.binder.isBinderAlive&&available(c)&&
                                                    CurrentReadRecovery.unconfirmedNames(c).containsAll(failedNames))endedReadFailures+=failedNames
                                            }
                                            waiting
                                        }
                                    })
                                    .reapply(allowed,{availableForQueued(c,names)&&!BatchRuntime.state.value.busy},
                                        {_->},
                                        {result->val doneAt=SystemClock.elapsedRealtime();cooldown.result(result.packageName,doneAt,result.success)
                                            if(result.entry?.let(WatchPolicy::retrying)==true)needsTimer+=result.packageName
                                            else if(result.entry!=null)handled+=result.packageName
                                            else if(result.packageName in endedReadFailures)handled+=result.packageName
                                            else if(available(c)&&!BatchRuntime.state.value.busy)errors+=result.packageName
                                            if(result.success&&result.packageName in rewrote){
                                                confirmedWrites+=result.packageName
                                                if(tap!=null&&result.packageName in tap.targets)synchronized(queueLock){
                                                    if(widgetTap===tap&&current===tap.owner)tap.written+=result.packageName
                                                }
                                            }
                                            if(result.success){retry(c).succeeded(result.packageName);StatusWidget.watchConfirmed(c)}
                                            synchronized(queueLock){if(result.success)checked+=result.packageName else checked-=result.packageName}
                                            WatchLog.event("timing","pkg=${result.packageName} ok=${result.success} toWorker=${workerAt-signalAt}ms lockWait=${lockAt-workerAt}ms connect=${readyAt-lockAt}ms checks=${doneAt-(firstRead[result.packageName]?:readyAt)}ms total=${doneAt-signalAt}ms verifiedWrite=${result.success&&result.packageName in rewrote}")
                                            ReapplyHistoryStore(c).record(result,ReapplySource.BACKGROUND,rewrote=result.packageName in rewrote)})
                                if(firstRead.isNotEmpty())WatchDiagnostics.watchWork(c,firstRead.size,confirmedWrites.size)
                                if(holds.isNotEmpty())WatchDiagnostics.watchHolds(c,holds)
                                // Every app of this round, not only those with a result: the watch passes over some without one
                                // (an old record it cannot take, the retry delay, a check cut short; Claude review 2026-10-31).
                                // An interrupted hide just settled as "hide again" goes straight into the next round (no notice in between).
                                val again=JournalStore(c).entries().filter{WatchPolicy.retrying(it)&&it.identity.packageName in settled}.map{it.identity.packageName}.toSet()
                                if(again.isNotEmpty())synchronized(queueLock){pending+=again;settledNow+=again}
                                handled+=settled-again
                                runCatching{ReapplyNotification.watchFinished(c,names-again-CurrentReadRecovery.pendingNames())}
                                retryLater(c,names-again)
                                handled+=needsTimer-again
                                // The engine can stop after one target fails without throwing to this scope.
                                // Replay only eligible, unstarted work without a helper-owned revision.
                                val unfinished=WatchPolicy.units(entries,allowed).flatten().map{it.identity.packageName}.toSet()-revisions.keys-handled-errors-needsTimer-settled-CurrentReadRecovery.pendingNames()
                                synchronized(queueLock){
                                    if(receipts===eventReceipts)current?.retryOnContact?.addAll(unfinished)
                                }
                            } catch(e:Exception){
                                synchronized(queueLock){
                                    if(receipts===eventReceipts)current?.retryOnContact?.addAll(names-revisions.keys-handled-errors)
                                }
                                throw e
                            } finally {
                                // A journal error can happen before the first read or after a target finished.
                                // Keep each observed outcome; only an actual target failure spends its budget.
                                if(revisions.isNotEmpty())synchronized(queueLock){receipts.finish(revisions,handled,errors)}
                            }
                        }
                    }
                    CurrentReadRecovery.resumePending(names)
                    LifecycleEvents.changed()
                }
            }catch(e:Exception){
                // One unit or session failure must not spend another unit's pending read-only retry.
                CurrentReadRecovery.resumePending(inFlight)
                val awaitingContact=synchronized(queueLock){
                    val owner=current
                    if(admissionOwner!==eventReceipts||owner==null||!owner.binder.isBinderAlive||!BackgroundWatch.enabled(c))false
                    else{
                        owner.retryOnContact.addAll(withoutRevision)
                        !owner.usbOffSeen&&transportState(c).let { usb ->
                            if(usb==UsbState.OFF)WatchRecoveryJob.cancel(c)
                            usb!=UsbState.OFF
                        }
                    }
                }
                availableForQueued(c,inFlight);workFailures++;WatchLog.event("state","watchWorkFailed=${e.javaClass.simpleName}")
                if(!awaitingContact)runCatching{ReapplyNotification.show(c,null,checkInApp=true)}
                if(current?.binder?.isBinderAlive!=true)lost(c)
            }
            finally{synchronized(queueLock){queued=false};val remaining=synchronized(queueLock){pending.toSet()};if(remaining.isNotEmpty()&&!signal(c,remaining))runCatching{ReapplyNotification.watchFinished(c,remaining)}}
        }
        return true
    }
    private fun availableForQueued(c:Context,names:Set<String>):Boolean=synchronized(queueLock){
        if(!BackgroundWatch.enabled(c)||ShizukuStart.accessBlocked(c)||!connected())return false
        val usb=transportState(c)
        if(usb==UsbState.ON)return true
        if(usb==UsbState.OFF){current?.usbOffSeen=true;WatchRecoveryJob.cancel(c)}
        deferred+=names
        if(usb==UsbState.UNKNOWN&&current?.let{deferUsbRecheck(c,it.binder)}!=true)
            stop(c,transportStopReason(c,UsbState.UNKNOWN))
        false
    }
    /** A hide that failed safely is tried again later even without a new event (owner 2026-10-31). A killed app process
     *  drops the timer; the next event, watch start or app visit tries again. */
    private fun retryLater(c:Context,names:Set<String>){
        val now=System.currentTimeMillis()
        JournalStore(c).entries().filter{WatchPolicy.retrying(it)&&it.identity.packageName in names}.forEach{e->
            val pkg=e.identity.packageName;val delay=retry(c).wait(e,now)?:return@forEach
            if(!synchronized(queueLock){retryTimers.add(pkg)})return@forEach
            // A due retry skipped before an attempt spends no quota, but must not become a 30-second polling loop.
            val next=if(delay==0L)10*60_000L else maxOf(delay,30_000L)
            val posted=handler.postDelayed({
                synchronized(queueLock){
                    retryTimers-=pkg
                    if(!signal(c,setOf(pkg))&&BackgroundWatch.enabled(c))current?.retryOnContact?.add(pkg)
                }
            },next)
            if(!posted){synchronized(queueLock){retryTimers-=pkg};error("RETRY_TIMER_NOT_SCHEDULED")}
        }
    }
    internal fun reportState(c:Context){state(c)}
    fun startFromSwitch(c:Context,done:(Boolean)->Unit){worker.execute{done(ensureStarted(c,true))}}
    fun foregroundIdle(){app?.let(::resumeDeferred)}
    private fun resumeDeferred(c:Context)=synchronized(queueLock){
        if(deferred.isNotEmpty()&&signal(c,deferred.toSet()))deferred.clear()
    }
}
