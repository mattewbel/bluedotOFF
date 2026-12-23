package app.bluedotoff

import android.app.AlarmManager
import android.content.Intent
import android.content.ComponentName
import android.content.pm.PackageManager
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HolidayIconTest {
    private fun date(value: String, zone: String = "Asia/Seoul") =
        ZonedDateTime.parse(value).withZoneSameLocal(ZoneId.of(zone))

    @Test fun christmasUsesLocalMidnightAndNextYear() {
        val eve = date("2026-12-24T23:59:59+09:00")
        val day = date("2026-12-25T00:00:00+09:00")
        val end = date("2026-12-26T00:00:00+09:00")
        assertEquals(HolidayIcon.Plan(false, day.toInstant().toEpochMilli()), HolidayIcon.plan(eve))
        assertEquals(HolidayIcon.Plan(true, end.toInstant().toEpochMilli()), HolidayIcon.plan(day))
        assertEquals(HolidayIcon.Plan(false, date("2027-12-25T00:00:00+09:00").toInstant().toEpochMilli()), HolidayIcon.plan(end))
        val delayed = date("2027-01-02T12:00:00+09:00")
        assertEquals(HolidayIcon.plan(end), HolidayIcon.plan(delayed))
    }

    @Test fun sameInstantCanHaveDifferentLocalHolidayState() {
        val instant = date("2026-12-25T00:30:00+09:00").toInstant()
        val seoul = instant.atZone(ZoneId.of("Asia/Seoul"))
        val la = instant.atZone(ZoneId.of("America/Los_Angeles"))
        assertTrue(HolidayIcon.plan(seoul).festive)
        assertFalse(HolidayIcon.plan(la).festive)
        assertEquals(la.toLocalDate().plusDays(1).atStartOfDay(la.zone).toInstant().toEpochMilli(), HolidayIcon.plan(la).next)
    }

    @Test fun allAliasPairsConvergeToOneLauncherInOneBatch() {
        val regular = ComponentName("app.bluedotoff", HolidayIcon.REGULAR)
        val christmas = ComponentName("app.bluedotoff", HolidayIcon.SEASONAL)
        val on=PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val off=PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val default=PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        val states = listOf(default, on, off)
        for (a in states) for (b in states) {
            val before=mapOf(regular to a, christmas to b)
            val changes=HolidayIcon.aliasChanges(regular,christmas,a,b)
            val expected=if ((a!=off) != (b==on)) before else mapOf(regular to default,christmas to default)
            assertEquals(if(before==expected)0 else 2,changes.size)
            assertTrue(changes.all{it.enabledFlags==PackageManager.DONT_KILL_APP})
            assertEquals(expected, before+changes.associate{it.componentName to it.enabledState})
        }
    }

    @Test fun bothLauncherMenusKeepTheirIdsAndOpenTheRealActivity() {
        val context = RuntimeEnvironment.getApplication()
        val original=ComponentName(context, MainActivity::class.java)
        for (festive in listOf(false,true,false)) {
            val owner=ComponentName(context, if(festive) HolidayIcon.SEASONAL else HolidayIcon.REGULAR)
            val actions=HomeShortcuts.items(context,festive)
            assertEquals(mapOf("history" to "HISTORY","add" to "PICK"),
                actions.associate { it.id to it.intent?.getStringExtra("page") })
            for(action in actions) {
                assertEquals(owner,action.activity)
                assertEquals(original,action.intent?.component)
                assertEquals("app.bluedotoff.SHORTCUT",action.intent?.action)
                val flags = requireNotNull(action.intent).flags
                assertTrue(flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
                assertEquals(0, flags and (Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            }
        }
    }

    @Test fun manifestKeepsRealActivityAndOnlyOneDefaultLauncher() {
        val file = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml", "bluedotOFF-github/app/src/main/AndroidManifest.xml")
            .map(::File).first { it.isFile }
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val doc = factory.newDocumentBuilder().parse(file)
        val ns = "http://schemas.android.com/apk/res/android"
        fun elements(tag: String): List<Element> {
            val nodes = doc.getElementsByTagName(tag)
            return (0 until nodes.length).map { nodes.item(it) as Element }
        }
        fun Element.attr(key: String) = getAttributeNS(ns, key)
        val main = elements("activity").single { it.attr("name") == ".MainActivity" }
        assertNotEquals("false", main.attr("enabled"))
        assertEquals("true", main.attr("exported"))
        val aliases = elements("activity-alias")
        assertEquals(2, aliases.size)
        for (alias in aliases) {
            assertEquals("@mipmap/ic_launcher", alias.attr("icon"))
            assertEquals(".MainActivity", alias.attr("targetActivity"))
            assertEquals("true", alias.attr("exported"))
            val filters = alias.getElementsByTagName("action")
            assertTrue((0 until filters.length).any { (filters.item(it) as Element).attr("name") == Intent.ACTION_MAIN })
            val categories = alias.getElementsByTagName("category")
            assertTrue((0 until categories.length).any { (categories.item(it) as Element).attr("name") == Intent.CATEGORY_LAUNCHER })
        }
        assertEquals("true", aliases.single { it.attr("name") == ".RegularLauncher" }.attr("enabled"))
        assertEquals("false", aliases.single { it.attr("name") == ".ChristmasLauncher" }.attr("enabled"))
    }

    @Test fun upgradeCancelsTheOldBoundaryWithoutSchedulingOrLaunching() {
        val context = RuntimeEnvironment.getApplication()
        val manager = requireNotNull(context.getSystemService(AlarmManager::class.java))
        val alarms = shadowOf(manager)
        val intent = Intent(context, HolidayIconReceiver::class.java).setAction(HolidayIcon.TICK)
        val op = android.app.PendingIntent.getBroadcast(context,0,intent,android.app.PendingIntent.FLAG_IMMUTABLE)
        manager.set(AlarmManager.RTC, System.currentTimeMillis()+86_400_000, op)
        assertEquals(1, alarms.scheduledAlarms.size)
        for (legacy in listOf(false,true)) {
            context.getSharedPreferences(HolidayIcon.PREFERENCES,0).edit().putBoolean("christmas",legacy).commit()
            for (action in listOf(Intent.ACTION_MY_PACKAGE_REPLACED,HolidayIcon.TICK,Intent.ACTION_TIME_CHANGED)) {
                HolidayIconReceiver().onReceive(context,Intent(action))
                assertEquals(0, alarms.scheduledAlarms.size)
            }
        }
        assertNull(shadowOf(context).nextStartedActivity)
        assertNull(shadowOf(context).nextStartedService)
    }
}
