package app.bluedotoff

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkCapabilities
import android.os.*
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import app.bluedotoff.adb.*
import app.bluedotoff.core.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowJobService
import android.app.Notification
import android.app.job.JobService
import java.util.concurrent.atomic.AtomicBoolean

/** R-1 after the Codex reviews (2026-10-19; the boot, stop and watch tests follow Codex's probes). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class RestartRecoveryJobTest {
    private val c get()=ApplicationProvider.getApplicationContext<Application>().also{it.applicationInfo.sourceDir="/data/app/~~fixture/bluedot/base.apk"}
    private val manager get()=c.getSystemService(NotificationManager::class.java)
    private fun pending(state:TargetState=TargetState.PENDING_HIDE)=Entry(Identity("demo.pending",0,10050,listOf("fixture"),1,1,1),"Pending app",256,true,state,1,"firmware","count:1",true,invariantDigest="fixture",settlingVerified=true)
    private fun eligible(){
        Settings.Global.putInt(c.contentResolver,Settings.Global.ADB_ENABLED,1);BackgroundWatch.set(c,true);WirelessControls(c).setConsent(true)
        shadowOf(c).grantPermissions(WirelessControls.PERMISSION,Manifest.permission.POST_NOTIFICATIONS);assertTrue(RestartRecoveryJob.eligible(c))
    }
    private class Server:Binder(){
        var requests=0
        init{attachInterface(null,WatchProtocol.DESCRIPTOR)}
        override fun onTransact(code:Int,data:Parcel,reply:Parcel?,flags:Int):Boolean{data.enforceInterface(WatchProtocol.DESCRIPTOR);data.readString();requests++;reply!!.writeNoException();reply.writeString(JSONObject().put("configured",true).toString());return true}
    }
    private fun attach(server:Server){
        val p=JSONObject().put("pid",100).put("uid",2000).put("selinux","u:r:shell:s0").put("abiVerified",true)
            .put("fingerprint",Build.FINGERPRINT).put("oneUi","90000").put("profileId","fixture").put("watchProtocol",1)
            .put("watchId","fixture-id").put("appUpdatedAt",c.packageManager.getPackageInfo(c.packageName,0).lastUpdateTime)
        assertTrue(WatchClient.attach(c,server,p,c.applicationInfo.sourceDir,BuildConfig.VERSION_CODE.toLong()))
    }
    private fun service()=Robolectric.buildService(RestartRecoveryJob::class.java).create().get()
    private fun recover(canStart:()->Boolean)=RestartRecoveryJob::class.java.declaredMethods.single{it.name=="recover"}.apply{isAccessible=true}.invoke(service(),c,null,canStart) as Boolean
    @After fun clean(){BackgroundWatch.set(c,false);WatchClient.stopNow(c);ForegroundState.stopped()}

    @Test fun waitsForAnyWifiIncludingMeteredAndUnderAVpn(){
        RestartRecoveryJob.schedule(c).getOrThrow()
        val job=c.getSystemService(JobScheduler::class.java).getPendingJob(RestartRecoveryJob.ID)!!
        assertTrue(job.isExpedited)
        val network=job.requiredNetwork!!
        assertTrue(network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        assertFalse(network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertFalse(network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
    }
    @Test fun aWriteAnInterruptedRunLeftUnconfirmedKeepsTheRestartNotice(){
        assertEquals(0,UiModel(entries=listOf(pending())).reapplyCount)
        for(state in listOf(TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE,TargetState.PENDING_SHOW))assertEquals(1,RestartRecoveryJob.left(listOf(pending(state))))
        assertEquals(0,RestartRecoveryJob.left(listOf(pending().copy(state=TargetState.APPLIED))))
        assertEquals(0,RestartRecoveryJob.left(listOf(pending().copy(enabled=false))))
    }
    /** A safe failure (rolled back) or a lock next to a success still needs the user: the restart notice stays (Codex rc8). */
    @Test fun aSafeFailureOrALockNextToASuccessKeepsTheRestartNotice(){
        fun record(pkg:String,state:TargetState,enabled:Boolean=true)=Entry(Identity(pkg,0,10050,listOf("fixture"),1,1,1),pkg,256,enabled,state,1,"firmware","count:2",true,settlingVerified=state==TargetState.APPLIED)
        val done=record("demo.done",TargetState.APPLIED)
        for(state in listOf(TargetState.FAILED_SAFE,TargetState.FAILED_ROLLBACK,TargetState.NEEDS_REVIEW,TargetState.SHARED_UID_CHANGED))
            assertEquals(state.name,1,RestartRecoveryJob.left(listOf(done,record("demo.failed",state))))
        assertEquals(0,RestartRecoveryJob.left(listOf(done,record("demo.restored",TargetState.NOT_APPLIED,enabled=false),record("demo.gone",TargetState.MISSING_TARGET))))
    }
    @Test fun foregroundDeferralsKeepTicketAndRetryBudgetEvenOnTheLastTry(){
        eligible()
        Settings.Global.putInt(c.contentResolver,Settings.Global.BOOT_COUNT,2)
        val p=c.getSharedPreferences("ui-state",0)
        val state=c.getSharedPreferences("restart-follow-up",0)
        state.edit().clear().commit()
        BootFollowUp.arm(c,"count:2",listOf(pending(TargetState.APPLIED)))
        val ticket=checkNotNull(BootFollowUp.active(c))
        p.edit().putInt("restartRecoveryTries",2).commit()
        ForegroundState.started()
        try {
            repeat(3){
                val job=service()
                val shadow=org.robolectric.shadow.api.Shadow.extract<ShadowJobService>(job)
                val params=jobParams()
                params.extras.putString("recoveryBoot",ticket.boot)
                params.extras.putLong("recoveryStart",ticket.start)
                assertTrue(job.onStartJob(params))
                val end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
                while(!shadow.isJobFinished&&System.nanoTime()<end)Thread.sleep(10)
                assertTrue(shadow.isJobFinished)
                assertTrue(shadow.isRescheduleNeeded)
                assertEquals(2,p.getInt("restartRecoveryTries",-1))
                assertEquals(ticket,BootFollowUp.active(c))
            }
            val stale=jobParams()
            stale.extras.putString("recoveryBoot",ticket.boot)
            stale.extras.putLong("recoveryStart",ticket.start)
            BootFollowUp.cancel(c,ticket)
            assertFalse(service().onStartJob(stale))
        } finally {
            ForegroundState.stopped()
            state.edit().clear().commit()
            p.edit().remove("restartRecoveryTries").commit()
        }
    }

    private fun jobParams(): JobParameters {
        val constructor=JobParameters::class.java.declaredConstructors.filter{!it.parameterTypes.contains(Parcel::class.java)}.maxBy{it.parameterCount}.apply{isAccessible=true}
        val args=constructor.parameterTypes.map{type->when(type){
            java.lang.Integer.TYPE->RestartRecoveryJob.ID
            java.lang.Boolean.TYPE->false
            java.lang.Long.TYPE->0L
            PersistableBundle::class.java->PersistableBundle()
            Bundle::class.java->Bundle()
            else->null
        }}.toTypedArray()
        return constructor.newInstance(*args) as JobParameters
    }
    /** Start and stop arrive as separate JobParameters objects: the stop must still reach the running run. */
    @Test fun aParcelledStopReachesTheRunningRun(){
        val started=jobParams()
        val parcel=Parcel.obtain()
        val stopped=try{started.writeToParcel(parcel,0);parcel.setDataPosition(0);JobParameters.CREATOR.createFromParcel(parcel)}finally{parcel.recycle()}
        assertNotEquals(started,stopped)
        val service=service()
        val token=AtomicBoolean(false)
        RestartRecoveryJob::class.java.getDeclaredField("current").apply{isAccessible=true}.set(service,token)
        service.onStopJob(stopped)
        assertTrue(token.get())
    }

    @Implements(JobService::class)
    class NoticeJob : ShadowJobService() {
        var note: Notification? = null
        var policy: Int? = null
        @Implementation(minSdk = 34)
        override fun setNotification(params: JobParameters, id: Int, notification: Notification, endPolicy: Int) {
            note = notification
            policy = endPolicy
        }
    }

    @Test @Config(shadows = [NoticeJob::class])
    fun optedInRecoveryNoticeIsQuietAndRemovedByTheScheduler() {
        shadowOf(c).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val service = service()
        val job = org.robolectric.shadow.api.Shadow.extract<NoticeJob>(service)
        RestartProgressNotification.show(service, jobParams())
        val note = requireNotNull(job.note)
        assertEquals(JobService.JOB_END_NOTIFICATION_POLICY_REMOVE, job.policy)
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(note.channelId).importance)
        assertTrue(note.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertTrue(note.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue(note.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertEquals(UiText.text(c, "재적용 중"), note.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(UiText.text(c, "등록한 앱을 확인하고, 필요한 앱에 다시 적용해요."),
            note.extras.getCharSequence(Notification.EXTRA_TEXT))
    }

    @Test @Config(shadows = [NoticeJob::class])
    fun ineligibleRecoveryAndDeniedNotificationDoNotPostProgress() {
        shadowOf(c).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val service = service()
        val job = org.robolectric.shadow.api.Shadow.extract<NoticeJob>(service)
        val params = jobParams()
        assertFalse(service.onStartJob(params))
        assertNull(job.note)
        shadowOf(c).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        RestartProgressNotification.show(service, params)
        assertNull(job.note)
        assertNull(manager.getNotificationChannel("restart_progress"))
    }
    @Test fun anAlreadyStoppedRunDoesNotStartTheWatch(){
        eligible();ForegroundState.stopped()
        val last=WatchClient::class.java.getDeclaredField("lastStart").apply{isAccessible=true};last.setLong(WatchClient,-1000L)
        assertTrue(recover{false})
        assertEquals(-1000L,last.getLong(WatchClient))
    }

    private fun replacedBroadcast(){
        val receiver=LifecycleReceiver()
        c.registerReceiver(receiver,IntentFilter(Intent.ACTION_MY_PACKAGE_REPLACED),android.content.Context.RECEIVER_NOT_EXPORTED)
        try{c.sendBroadcast(Intent(Intent.ACTION_MY_PACKAGE_REPLACED).setPackage(c.packageName));shadowOf(Looper.getMainLooper()).idle()}
        finally{c.unregisterReceiver(receiver)}
    }
    @Test fun anUpdateWithoutOldSafetyOrDeathRecordsSchedulesRecoveryWithoutOpeningTheApp(){
        eligible();ForegroundState.stopped()
        assertNull(WatchSafetyNetJob.arm(c));assertNull(WatchRecoveryJob.episode(c));assertFalse(WatchClient.available(c))
        replacedBroadcast()
        val scheduler=c.getSystemService(JobScheduler::class.java)
        val job=requireNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertTrue(job.requiredNetwork!!.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        assertNull(WatchSafetyNetJob.arm(c));assertNull(WatchRecoveryJob.episode(c))
        assertFalse(WatchClient.available(c)) // A scheduler admission is not a claimed helper start.
    }
    @Test fun repeatedUpdateBroadcastPreservesPendingJobAndBothAttemptHistories(){
        eligible()
        val prefs=c.getSharedPreferences("ui-state",0);prefs.edit().putInt("restartRecoveryTries",2).commit()
        val history=c.getSharedPreferences("watch-recovery",0)
        history.edit().putString("historyBoot",BootSession.current(c)).putString("starts","10,20").putString("safetyStarts","10").commit()
        val before=history.all.toMap()
        replacedBroadcast()
        val scheduler=c.getSystemService(JobScheduler::class.java);val job=scheduler.getPendingJob(RestartRecoveryJob.ID)
        assertNotNull(job);replacedBroadcast()
        assertSame(job,scheduler.getPendingJob(RestartRecoveryJob.ID))
        assertEquals(2,prefs.getInt("restartRecoveryTries",-1));assertEquals(before,history.all)
    }
    @Test fun updateAdmissionRespectsDisabledOptionsManualPcAndUnknownTransport(){
        val scheduler=c.getSystemService(JobScheduler::class.java);val prefs=c.getSharedPreferences("ui-state",0)
        val gates=listOf<()->Unit>(
            {BackgroundWatch.set(c,false)}, {prefs.edit().putBoolean("autoReapply",false).commit()},
            {prefs.edit().putBoolean("pcStart",true).commit()}, {WirelessControls(c).setConsent(false)},
            {shadowOf(c).denyPermissions(WirelessControls.PERMISSION)},
            {Settings.Global.putInt(c.contentResolver,Settings.Global.ADB_ENABLED,0)},
            {Settings.Global.putString(c.contentResolver,Settings.Global.ADB_ENABLED,"unreadable")})
        gates.forEachIndexed { index,gate ->
            scheduler.cancel(RestartRecoveryJob.ID);prefs.edit().putBoolean("autoReapply",true).putBoolean("pcStart",false).commit();eligible()
            gate();replacedBroadcast()
            assertNull("gate $index",scheduler.getPendingJob(RestartRecoveryJob.ID))
        }
    }
    @Test fun lateUpdateBroadcastDoesNotRestartAnAlreadyAuthenticatedNewHelper(){
        eligible();val server=Server();attach(server)
        assertTrue(WatchClient.available(c));replacedBroadcast()
        assertNull(c.getSystemService(JobScheduler::class.java).getPendingJob(RestartRecoveryJob.ID))
        assertTrue(WatchClient.available(c))
    }
    @Test fun updateAdmissionPreservesAnExistingPeriodicReservation(){
        eligible();Settings.Global.putInt(c.contentResolver,Settings.Global.BOOT_COUNT,2)
        val arm=c.getSharedPreferences("watch-safety-net",0)
        arm.edit().putString("token","previous-verified-owner").putString("boot",BootSession.current(c)).putString("mode","wireless").commit()
        WatchSafetyNetJob.resume(c)
        val before=arm.all.toMap();val scheduler=c.getSystemService(JobScheduler::class.java)
        val periodic=scheduler.getPendingJob(WatchSafetyNetJob.ID)
        replacedBroadcast()
        assertNotNull(scheduler.getPendingJob(RestartRecoveryJob.ID));assertSame(periodic,scheduler.getPendingJob(WatchSafetyNetJob.ID))
        assertEquals(before,arm.all)
    }
    @Test fun disablingAutomaticReapplyAfterUpdateAdmissionPreventsJobStart(){
        eligible();replacedBroadcast()
        assertNotNull(c.getSystemService(JobScheduler::class.java).getPendingJob(RestartRecoveryJob.ID))
        c.getSharedPreferences("ui-state",0).edit().putBoolean("autoReapply",false).commit()
        val last=WatchClient::class.java.getDeclaredField("lastStart").apply{isAccessible=true};val previous=last.getLong(WatchClient)
        assertFalse(service().onStartJob(jobParams()));assertEquals(previous,last.getLong(WatchClient))
    }
    @Test fun switchingToManualPcAfterUpdateAdmissionPreventsJobStart(){
        eligible();replacedBroadcast()
        assertNotNull(c.getSystemService(JobScheduler::class.java).getPendingJob(RestartRecoveryJob.ID))
        c.getSharedPreferences("ui-state",0).edit().putBoolean("pcStart",true).commit()
        val last=WatchClient::class.java.getDeclaredField("lastStart").apply{isAccessible=true};val previous=last.getLong(WatchClient)
        assertFalse(RestartRecoveryJob.eligible(c));assertFalse(service().onStartJob(jobParams()))
        assertEquals(previous,last.getLong(WatchClient))
    }
    @Test fun unreadableJournalOnTheLastRetryFinishesTheJobWithoutCrashingItsWorker(){
        eligible();ForegroundState.stopped();val server=Server();attach(server)
        val cm=c.getSystemService(android.net.ConnectivityManager::class.java);val network=requireNotNull(cm.activeNetwork)
        val caps=NetworkCapabilities()
        NetworkCapabilities::class.java.getMethod("addTransportType",Int::class.javaPrimitiveType).invoke(caps,NetworkCapabilities.TRANSPORT_WIFI)
        NetworkCapabilities::class.java.getMethod("addCapability",Int::class.javaPrimitiveType).invoke(caps,NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
        shadowOf(cm).setNetworkCapabilities(network,caps)
        shadowOf(cm).setLinkProperties(network,android.net.LinkProperties().apply{interfaceName="wlan0"})
        assertTrue(WifiConnection.connected(c)) // Without Wi-Fi the attempt is deliberately not consumed.
        JournalTestFiles.clear(c)
        val file=java.io.File(c.noBackupFilesDir,"original-bit-journal.json");file.writeText("unreadable journal")
        c.getSharedPreferences("ui-state",0).edit().putInt("restartRecoveryTries",2).commit()
        val service=service();val job=org.robolectric.shadow.api.Shadow.extract<ShadowJobService>(service)
        try{
            assertTrue(service.onStartJob(jobParams()))
            val until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
            while(!job.isJobFinished&&System.nanoTime()<until)Thread.sleep(10)
            assertTrue("journal failure must still finish the final scheduled attempt",job.isJobFinished)
            assertFalse(job.isRescheduleNeeded)
            assertEquals("unreadable journal",file.readText())
            val runs=RestartRecoveryJob::class.java.getDeclaredField("runs").apply{isAccessible=true}.get(service) as Set<*>
            assertTrue(runs.isEmpty())
        }finally{JournalTestFiles.clear(c)}
    }
    @Test fun unexpectedFinishFailureStillReleasesTheRunAndFinishesWithoutAnotherRetry(){
        eligible();ForegroundState.stopped();attach(Server());JournalTestFiles.clear(c)
        c.getSharedPreferences("ui-state",0).edit().putString("restartRecoveryTries","wrong stored type").commit()
        val service=service();val job=org.robolectric.shadow.api.Shadow.extract<ShadowJobService>(service)
        try{
            assertTrue(service.onStartJob(jobParams()))
            val until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
            while(!job.isJobFinished&&System.nanoTime()<until)Thread.sleep(10)
            assertTrue(job.isJobFinished);assertFalse(job.isRescheduleNeeded)
            val runs=RestartRecoveryJob::class.java.getDeclaredField("runs").apply{isAccessible=true}.get(service) as Set<*>
            assertTrue(runs.isEmpty())
            assertTrue(org.robolectric.shadows.ShadowLog.getLogsForTag("bluedotOFF").any{it.msg.contains("finishFailed=ClassCastException")})
            assertTrue(JournalStore(c).entries().isEmpty())
        }finally{c.getSharedPreferences("ui-state",0).edit().remove("restartRecoveryTries").commit();JournalTestFiles.clear(c)}
    }
    /** Only unconfirmed writes after a new boot (e.g. power lost mid-write): kept as they are, and the user is told. */
    @Test fun unconfirmedWritesOnlyOnANewBootStayAndNotifyTheUser(){
        eligible();ForegroundState.stopped();manager.cancelAll();Settings.Global.putInt(c.contentResolver,Settings.Global.BOOT_COUNT,2)
        assertTrue(JournalStore(c).commit(pending()))
        val receiver=LifecycleReceiver();c.registerReceiver(receiver,IntentFilter(Intent.ACTION_BOOT_COMPLETED),android.content.Context.RECEIVER_NOT_EXPORTED)
        try {
            c.sendBroadcast(Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(c.packageName));shadowOf(Looper.getMainLooper()).idle()
            val until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(3)
            while(c.getSystemService(JobScheduler::class.java).getPendingJob(RestartRecoveryJob.ID)==null&&System.nanoTime()<until)Thread.sleep(10)
            assertNotNull(c.getSystemService(JobScheduler::class.java).getPendingJob(RestartRecoveryJob.ID))
            val server=Server();attach(server)
            assertFalse(recover{true})
            assertEquals(TargetState.PENDING_HIDE,JournalStore(c).entries().single().state)
            assertEquals(0,server.requests)
            val shown=shadowOf(manager).allNotifications.single()
            assertEquals("Some apps still need their location indicator settings checked. Open the app to see why.",shown.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString())
        } finally{c.unregisterReceiver(receiver)}
    }

    private val ordinary get()=c.getSystemService(JobScheduler::class.java).getPendingJob(RestartRecoveryJob.ID)
    private fun seedBoot(shizuku:Boolean=false) {
        ForegroundState.stopped()
        Settings.Global.putInt(c.contentResolver,Settings.Global.BOOT_COUNT,7)
        eligible()
        if(shizuku)ShizukuStart.choose(c,true)
        c.getSharedPreferences("restart-follow-up",0).edit().putLong("start",SystemClock.elapsedRealtime())
            .putString("boot",BootSession.current(c)).putString("mode",WatchRecoveryJob.mode(c)).commit()
        assertNotNull(BootFollowUp.active(c))
    }
    private fun autoCycle(){
        val ui=c.getSharedPreferences("ui-state",0)
        ui.edit().putBoolean("autoReapply",false).apply()
        BootFollowUp.cancel(c);UpdateRecheck.cancel(c)
        ui.edit().putBoolean("autoReapply",true).apply()
    }
    @Test fun cancelledBootCannotSwallowNewUpdateOrSecondUpdate(){
        seedBoot()
        assertTrue(RestartRecoveryJob.schedule(c).getOrThrow())
        val old=requireNotNull(ordinary)
        val ui=c.getSharedPreferences("ui-state",0)
        ui.edit().putInt("restartRecoveryTries",2).commit()
        val history=c.getSharedPreferences("watch-recovery",0)
        val before=history.all.toMap()
        autoCycle()
        assertFalse(RestartRecoveryJob.accepts(c,old.extras))
        repeat(2) {
            val info=c.packageManager.getPackageInfo(c.packageName,0)
            info.lastUpdateTime+=3500
            shadowOf(c.packageManager).installPackage(info)
            replacedBroadcast()
            val job=requireNotNull(ordinary)
            assertNotSame(old,job)
            assertTrue(RestartRecoveryJob.accepts(c,job.extras))
            assertEquals(requireNotNull(UpdateRecheck.key(c)),job.extras.getString(UpdateRecheck.KEY))
            assertFalse(job.extras.containsKey("recoveryBoot"))
            assertEquals(2,ui.getInt("restartRecoveryTries",0))
            assertEquals(before,history.all)
        }
    }
    @Test fun readyWillNotJoinTaggedButCancelledWork(){
        seedBoot(true)
        replacedBroadcast()
        val old=requireNotNull(ordinary)
        assertTrue(old.extras.containsKey("recoveryBoot"))
        autoCycle()
        assertFalse(RestartRecoveryJob.accepts(c,old.extras))
        assertTrue(RestartRecoveryJob.schedule(c,resetTries=false).getOrThrow())
        assertNotSame(old,ordinary)
        assertTrue(RestartRecoveryJob.usablePending(c))
    }
    @Test fun normalRecoverySurvivesExpiryWithoutLosingItsOwner(){
        seedBoot(true)
        replacedBroadcast()
        val old=requireNotNull(ordinary)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(46))
        assertNull(BootFollowUp.active(c))
        assertTrue(RestartRecoveryJob.accepts(c,old.extras))
        assertTrue(RestartRecoveryJob.schedule(c,resetTries=false).getOrThrow())
        assertSame(old,ordinary)
    }
    @Test fun delayedRecheckReplacesInertBootAndNeverRearmsOptOut(){
        seedBoot()
        RestartRecoveryJob.schedule(c).getOrThrow()
        val old=requireNotNull(ordinary)
        autoCycle()
        val key=requireNotNull(UpdateRecheck.key(c))
        assertEquals(UpdateRecheck.Result.WAITING,UpdateRecheck.defer(c,key,SystemClock.elapsedRealtime()+5000){false})
        val retry=requireNotNull(c.getSystemService(JobScheduler::class.java).getPendingJob(UpdateRecheck.ID))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(6))
        UpdateRecheck.deliver(c,retry.extras)
        assertNotSame(old,ordinary)
        val submitted=requireNotNull(ordinary)
        assertTrue(RestartRecoveryJob.accepts(c,submitted.extras))
        BackgroundWatch.set(c,false)
        BackgroundWatch.set(c,true)
        assertFalse(RestartRecoveryJob.accepts(c,submitted.extras))
        UpdateRecheck.deliver(c,retry.extras)
        assertFalse(RestartRecoveryJob.usablePending(c))
    }

    @Test fun legacyJobOnlyBelongsToTheInitialGeneration(){
        eligible()
        val legacy=PersistableBundle()
        assertTrue(RestartRecoveryJob.accepts(c,legacy))
        autoCycle()
        assertFalse(RestartRecoveryJob.accepts(c,legacy))
        assertFalse(service().onStartJob(jobParams()))
        assertTrue(RestartRecoveryJob.schedule(c,resetTries=false).getOrThrow())
        assertTrue(RestartRecoveryJob.usablePending(c))
    }

    @Test fun switchToDirectKeepsOnlyAnEligibleExistingRequest(){
        seedBoot(true)
        replacedBroadcast()
        val old=requireNotNull(ordinary)
        val ui=c.getSharedPreferences("ui-state",0)
        ui.edit().putInt("restartRecoveryTries",2).commit()
        val history=c.getSharedPreferences("watch-recovery",0)
        val before=history.all.toMap()
        ShizukuStart.choose(c,false)
        val next=requireNotNull(ordinary)
        assertNotSame(old,next)
        assertTrue(RestartRecoveryJob.usablePending(c))
        assertFalse(RestartRecoveryJob.accepts(c,old.extras))
        assertNotNull(next.requiredNetwork)
        assertFalse(next.extras.containsKey("recoveryBoot"))
        assertFalse(next.extras.containsKey(UpdateRecheck.KEY))
        assertEquals(2,ui.getInt("restartRecoveryTries",0))
        assertEquals(before,history.all)
        ShizukuStart.choose(c,true)
        assertFalse(RestartRecoveryJob.usablePending(c))
        ShizukuStart.choose(c,false)
        assertFalse(RestartRecoveryJob.usablePending(c))
    }

    @Test fun switchAfterRevocationCannotStartFromOldWork(){
        seedBoot(true)
        replacedBroadcast()
        val old=requireNotNull(ordinary)
        val prior=requireNotNull(RestartRecoveryJob.leavingShizuku(c))
        autoCycle()
        ShizukuStart.choose(c,false)
        RestartRecoveryJob.directModeSelected(c,prior)
        assertSame(old,ordinary)
        assertFalse(RestartRecoveryJob.usablePending(c))
    }

    @Test fun sameRulesAcrossCancellationAndExpiryBoundaries(){
        seedBoot()
        assertTrue(RestartRecoveryJob.schedule(c).getOrThrow())
        val original=requireNotNull(ordinary)
        val ticket=requireNotNull(BootFollowUp.active(c))
        val g=BootFollowUp.generation(c)
        // Model the 115 share decision, bounded active repair and the independent
        // intent comparison. The comparison itself must never launch or schedule.
        fun compare(expectOld:Boolean,expectShare:Boolean,needFollowUp:Boolean){
            val pending=requireNotNull(ordinary)
            val old=pending.extras.getString(UpdateRecheck.KEY)?.let{it==UpdateRecheck.key(c)}?:true
            val shared=RestartRecoveryJob.usablePending(c)
            val wanted=BootFollowUp.active(c)!=null && !shared && RestartRecoveryJob.eligible(c)
            assertEquals(expectOld,old)
            assertEquals(expectShare,shared)
            assertEquals(needFollowUp,wanted)
            assertSame(pending,ordinary)
        }
        compare(true,true,false)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(46))
        compare(true,true,false)
        BootFollowUp.cancel(c,ticket)
        assertEquals(g,BootFollowUp.generation(c))
        compare(true,false,false)
        autoCycle()
        compare(true,false,false)
        RestartRecoveryJob.schedule(c,resetTries=false).getOrThrow()
        assertNotSame(original,ordinary)
        compare(true,true,false)
    }

    @Test fun retiringCompletedScanDoesNotRetireCurrentUpdate(){
        seedBoot()
        replacedBroadcast()
        val info=requireNotNull(ordinary)
        assertNotNull(info.extras.getString(UpdateRecheck.KEY))
        BootFollowUp.cancel(c,requireNotNull(BootFollowUp.active(c)))
        assertNull(BootFollowUp.active(c))
        assertTrue(RestartRecoveryJob.accepts(c,info.extras))
        autoCycle()
        assertFalse(RestartRecoveryJob.accepts(c,info.extras))
    }

    @Test fun oldDelayedDeliveryCannotStealOrScheduleAfterGenerationChange(){
        seedBoot()
        val key=requireNotNull(UpdateRecheck.key(c))
        val g=BootFollowUp.generation(c)
        assertEquals(UpdateRecheck.Result.WAITING,UpdateRecheck.defer(c,key,SystemClock.elapsedRealtime()+5000){false})
        val info=requireNotNull(c.getSystemService(JobScheduler::class.java).getPendingJob(UpdateRecheck.ID))
        // Stop between the two cancellation steps and replay the captured delivery.
        BootFollowUp.cancel(c)
        assertFalse(UpdateRecheck.pending(c,key))
        UpdateRecheck.deliver(c,info.extras)
        assertNull(ordinary)
        assertFalse(RestartRecoveryJob.schedule(c,resetTries=false,update=key,onlyIfMissing=true,expectedGeneration=g).getOrThrow())
        assertNull(ordinary)
        UpdateRecheck.cancel(c)
    }
}
