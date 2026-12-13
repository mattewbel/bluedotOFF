package app.bluedotoff.adb

/** Local variant deliberately does not initialize a Shizuku provider or application class. */
class LocalAdbApplication:android.app.Application(){
    override fun onCreate(){
        super.onCreate()
        app.bluedotoff.StartupScanHandoff.observePackages(this)
        app.bluedotoff.LegacyTestLog.cleanup(this)
        app.bluedotoff.TestLog.init(this)
        // The reapply counter starts with the first run of 1.3.0, not with its first result (the screen names this date).
        runCatching{app.bluedotoff.ReapplyStats.since(this)}
        app.bluedotoff.LifecycleEvents.widget={app.bluedotoff.StatusWidget.update(this)}
        app.bluedotoff.BackgroundWatch.observeUsb(this)
        // Invalidate a previous-boot arm before Shizuku's sticky READY can start an ordinary boot recovery.
        runCatching{app.bluedotoff.WatchSafetyNetJob.resume(this)}
        ShizukuStart.observe(this)
        runCatching{WatchClient.initialize(this)}.onFailure{app.bluedotoff.WatchLog.event("state","watchInitFailed=${it.javaClass.simpleName}");WatchClient.initFailed(this)}
        runCatching{app.bluedotoff.WatchRecoveryJob.resume(this)}
        // The process may have died while holding wireless debugging on; turn it off unless a screen opens meanwhile.
        if(WirelessWork.held(this))android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({WirelessWork.release(this)},5000)
        val filter=android.content.IntentFilter().apply{addAction(android.content.Intent.ACTION_PACKAGE_REPLACED);addAction(android.content.Intent.ACTION_PACKAGE_REMOVED);addDataScheme("package")}
        androidx.core.content.ContextCompat.registerReceiver(this,app.bluedotoff.LifecycleReceiver(),filter,androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
    }
}
