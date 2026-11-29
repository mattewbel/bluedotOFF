package app.bluedotoff

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log

internal object RestartProgressNotification {
    private const val CHANNEL = "restart_progress"
    private const val ID = 4102

    fun show(service: JobService, params: JobParameters) {
        if (Build.VERSION.SDK_INT < 34) return
        try {
            if (service.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val manager = service.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) return
            val title = UiText.text(service, "재적용 중")
            manager.createNotificationChannel(NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_LOW))
            if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return
            val body = UiText.text(service, "휴대폰 재시작 후 등록한 앱을 확인하고, 필요한 앱에 다시 적용해요.")
            val note = Notification.Builder(service, CHANNEL)
                .setSmallIcon(R.drawable.ic_dot)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(Notification.BigTextStyle().bigText(body))
                .setProgress(0, 0, true)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
            service.packageManager.getLaunchIntentForPackage(service.packageName)?.let { open ->
                note.setContentIntent(PendingIntent.getActivity(service, ID, open, PendingIntent.FLAG_IMMUTABLE))
            }
            // Android removes this job's notice on completion, cancellation or process death.
            service.setNotification(params, ID, note.build(), JobService.JOB_END_NOTIFICATION_POLICY_REMOVE)
        } catch (e: RuntimeException) {
            Log.w("bluedotOFF", "Could not show restart progress: ${e.javaClass.simpleName}")
        }
    }
}
