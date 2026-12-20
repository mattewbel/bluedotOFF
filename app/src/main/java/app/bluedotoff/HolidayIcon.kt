package app.bluedotoff

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build
import java.time.LocalDate
import java.time.ZonedDateTime

/** This does not start or stop a watch. Never disable the real activity, used by widgets and notices. */
internal object HolidayIcon {
    const val PREFERENCES = "home-appearance"
    const val TICK = "app.bluedotoff.HOLIDAY_BOUNDARY"
    const val REGULAR = "app.bluedotoff.RegularLauncher"
    const val SEASONAL = "app.bluedotoff.ChristmasLauncher"

    // Always use local dates, even after an upgrade from a build with the old opt-out.
    internal data class Plan(val festive: Boolean, val next: Long)
    internal fun plan(now: ZonedDateTime): Plan {
        val date = now.toLocalDate()
        val christmas = LocalDate.of(date.year, 12, 25)
        val next = when {
            date < christmas -> christmas
            date == christmas -> christmas.plusDays(1)
            else -> christmas.plusYears(1)
        }
        return Plan(date == christmas, next.atStartOfDay(now.zone).toInstant().toEpochMilli())
    }

    // Older platforms lack atomic alias changes. Keep the default launcher on unsupported devices.
    @androidx.annotation.RequiresApi(33)
    private fun setAlias(context: Context, festive: Boolean): Boolean {
        val pm = context.packageManager
        val regular = ComponentName(context, REGULAR)
        val christmas = ComponentName(context, SEASONAL)
        val changes = aliasChanges(regular, christmas, pm.getComponentEnabledSetting(regular),
            pm.getComponentEnabledSetting(christmas), festive)
        if (changes.isEmpty()) return false
        pm.setComponentEnabledSettings(changes)
        return true
    }

    @androidx.annotation.RequiresApi(33)
    internal fun aliasChanges(regular: ComponentName, christmas: ComponentName, status: Int,
        other: Int, festive: Boolean): List<PackageManager.ComponentEnabledSetting> {
        val on = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val off = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val default = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        val desired = if (festive) off else default
        val alternate = if (festive) on else default
        if (status == desired && other == alternate) return emptyList()
        return listOf(
            PackageManager.ComponentEnabledSetting(regular, desired, PackageManager.DONT_KILL_APP),
            PackageManager.ComponentEnabledSetting(christmas, alternate, PackageManager.DONT_KILL_APP)
        )
    }

    /** Recompute from actual local date, including late deliveries and manual clock changes. */
    fun reconcile(context: Context, now: ZonedDateTime = ZonedDateTime.now(), refreshShortcuts: Boolean = false) {
        if (Build.VERSION.SDK_INT < 33) {
            if (refreshShortcuts) HomeShortcuts.publish(context)
            return
        }
        val state = plan(now)
        // Keep the next correction even if an OEM rejects a component change.
        val scheduled = runCatching {
            val alarms = context.getSystemService(AlarmManager::class.java)
            val intent = Intent(context, HolidayIconReceiver::class.java).setAction(TICK)
            val operation = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            alarms.set(AlarmManager.RTC, state.next, operation)
        }.isSuccess
        // A temporary icon must have a scheduled way back. Reverting never depends on alarm success.
        val switched = runCatching { setAlias(context, state.festive && scheduled) }.getOrDefault(false)
        if (switched || refreshShortcuts) HomeShortcuts.publish(context)
    }
}

class HolidayIconReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, HolidayIcon.TICK ->
                HolidayIcon.reconcile(context, refreshShortcuts = intent.action == Intent.ACTION_MY_PACKAGE_REPLACED)
        }
    }
}

/** The launcher owns the long-press menu. Each tap still opens the real activity through its usual setup gates. */
internal object HomeShortcuts {
    const val ACTION = "app.bluedotoff.SHORTCUT"

    fun publish(context: Context) {
        runCatching {
            val holiday = ComponentName(context, HolidayIcon.SEASONAL)
            val festive = context.packageManager.getComponentEnabledSetting(holiday) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            val manager = context.getSystemService(ShortcutManager::class.java)
            manager.dynamicShortcuts = items(context, festive)
        }
    }

    internal fun items(context: Context, festive: Boolean): List<ShortcutInfo> {
        val owner = ComponentName(context, if (festive) HolidayIcon.SEASONAL else HolidayIcon.REGULAR)
        fun item(id: String, label: String, page: Page) = ShortcutInfo.Builder(context, id)
            .setActivity(owner)
            .setShortLabel(UiText.text(context, label))
            .setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher))
            // Deliver the shortcut to the existing top activity after the launcher brings its task forward.
            .setIntent(Intent(context, MainActivity::class.java).setAction(ACTION)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("page", page.name))
            .build()
        return listOf(item("history", "기록 보기", Page.HISTORY), item("add", "앱 추가", Page.PICK))
    }
}
