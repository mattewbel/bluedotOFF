package app.bluedotoff

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Looper
import app.bluedotoff.core.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class CurrentReadNotificationTest {
    private val context get()=RuntimeEnvironment.getApplication()
    private val manager get()=context.getSystemService(NotificationManager::class.java)
    private val owner=Any()
    private val id=Identity("test.current.notice",0,10792,listOf("cert"),1,1,1)
    private val firmware=Firmware("samsung",37,"90000","notice-fingerprint","notice-build","fixture","verified")
    private val snapshot=Snapshot(id,"Test",listOf(id.packageName),true,true,true,false,0x300,0x300,0,4,4,false)
    private val entry=Entry(id,"Test",SENSITIVITY_BIT,true,TargetState.NEEDS_REAPPLY_UPDATE,1,firmware.key,
        "boot",true,invariantDigest=snapshot.invariantDigest(),settlingVerified=true)
    private val journalFile get()=File(context.noBackupFilesDir,"original-bit-journal.json")
    private val prefs get()=context.getSharedPreferences("current-read-recovery",0)
    private val noticePrefs get()=context.getSharedPreferences("reapply-notices",0)

    @Before fun setUp() {
        CurrentReadRecovery.cancelOwner(owner)
        manager.cancelAll()
        prefs.edit().clear().commit();noticePrefs.edit().clear().commit()
        context.getSharedPreferences("ui-state",0).edit().putBoolean("reapplyNotify",true).commit()
        journalFile.delete();File(journalFile.path+".new").delete()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ForegroundState.stopped()
        assertTrue(JournalStore(context).commit(entry))
    }

    @After fun tearDown() {
        CurrentReadRecovery.cancelOwner(owner)
        manager.cancelAll()
        prefs.edit().clear().commit();noticePrefs.edit().clear().commit()
        journalFile.delete();File(journalFile.path+".new").delete()
    }

    private fun advance(ms:Long)=shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun reminders()=manager.activeNotifications.filter{it.notification.channelId==ReapplyNotification.CHANNEL&&it.id==4101}

    @Test fun pendingRetryIsQuietThenExhaustionNotifiesOnceAndDismissalSurvivesUntilSuccess() {
        val readStart=android.os.SystemClock.elapsedRealtime()
        val callTimes=mutableListOf<Long>()
        lateinit var signal:(Set<String>)->Boolean
        signal={names->
            assertEquals(setOf(id.packageName),names)
            assertTrue("scheduled read should be admitted at its due time",CurrentReadRecovery.admit(id.packageName))
            callTimes+=android.os.SystemClock.elapsedRealtime()-readStart
            val rescheduled=CurrentReadRecovery.defer(context,owner,listOf(entry),
                CurrentStateUnavailableException("temporary current read failure"),{true},signal,{done->
                    ReapplyNotification.watchFinished(context,done)
                })
            if(!rescheduled)ReapplyNotification.watchFinished(context,names)
            true
        }
        assertTrue(CurrentReadRecovery.defer(context,owner,listOf(entry),
            CurrentStateUnavailableException("initial temporary current read failure"),{true},signal,{done->
                ReapplyNotification.watchFinished(context,done)
            }))

        ReapplyNotification.watchFinished(context,listOf(id.packageName))
        assertTrue("active retry work is excluded from the reminder",reminders().isEmpty())
        advance(5_000)
        assertTrue(reminders().isEmpty())
        advance(14_999)
        assertTrue(reminders().isEmpty())
        advance(1)
        assertTrue(reminders().isEmpty())
        advance(29_999)
        assertTrue(reminders().isEmpty())
        advance(1)

        assertEquals(listOf(5_000L,20_000L,50_000L),callTimes)
        assertEquals(1,reminders().size)
        assertTrue(CurrentReadRecovery.pendingNames().isEmpty())
        assertEquals(setOf(id.packageName),CurrentReadRecovery.unconfirmedNames(context))
        assertEquals(listOf(entry),JournalStore(context).entries())

        val issueToken=noticePrefs.all.filterKeys{it.startsWith("issue:")}.values.single()
        val shown=reminders().single().notification
        val delete=shadowOf(shown.deleteIntent).savedIntent
        manager.cancelAll() // Android removes a notification before broadcasting its delete intent.
        LifecycleReceiver().onReceive(context,delete)
        assertTrue(noticePrefs.getStringSet("dismissed",emptySet()).orEmpty().contains(issueToken))
        ReapplyNotification.watchFinished(context,listOf(id.packageName))
        assertTrue("dismissal remains quiet for the same unresolved episode",reminders().isEmpty())

        CurrentReadRecovery.complete(context,listOf(id.packageName))
        assertTrue(JournalStore(context).commit(entry.copy(state=TargetState.APPLIED)))
        ReapplyNotification.watchFinished(context,listOf(id.packageName))
        assertTrue("verified completion removes the reminder episode",reminders().isEmpty())
        assertTrue(CurrentReadRecovery.unconfirmedNames(context).isEmpty())
        assertFalse(noticePrefs.all.keys.any{it.startsWith("issue:")})
    }

    @Test fun dismissedIssueTokenSurvivesTemporaryPendingSuppressionAndRetryExhaustion() {
        ReapplyNotification.show(context,entry)
        assertEquals(1,reminders().size)
        val token=noticePrefs.all.filterKeys{it.startsWith("issue:")}.values.single() as String
        val delete=shadowOf(reminders().single().notification.deleteIntent).savedIntent
        manager.cancelAll()
        LifecycleReceiver().onReceive(context,delete)
        assertTrue(noticePrefs.getStringSet("dismissed",emptySet()).orEmpty().contains(token))

        lateinit var retrySignal:(Set<String>)->Boolean
        retrySignal={names->
            assertTrue(CurrentReadRecovery.admit(id.packageName))
            val next=CurrentReadRecovery.defer(context,owner,listOf(entry),
                CurrentStateUnavailableException("retry still unavailable"),{true},retrySignal,{finished->
                    ReapplyNotification.watchFinished(context,finished)
                })
            if(!next)ReapplyNotification.watchFinished(context,names)
            true
        }
        assertTrue(CurrentReadRecovery.defer(context,owner,listOf(entry),
            CurrentStateUnavailableException("first temporary failure"),{true},retrySignal,{}))
        // The active watch pass excludes pending reads when it recomputes the normal notice list.
        ReapplyNotification.watchFinished(context,emptyList())
        assertTrue(reminders().isEmpty())
        assertEquals("temporary suppression must retain the dismissed issue episode",token,
            noticePrefs.all.filterKeys{it.startsWith("issue:")}.values.singleOrNull())
        assertTrue(noticePrefs.getStringSet("dismissed",emptySet()).orEmpty().contains(token))

        advance(5_000)
        advance(15_000)
        advance(30_000)

        assertTrue(CurrentReadRecovery.pendingNames().isEmpty())
        assertEquals(setOf(id.packageName),CurrentReadRecovery.unconfirmedNames(context))
        assertEquals("the same unresolved episode keeps its dismissed token",token,
            noticePrefs.all.filterKeys{it.startsWith("issue:")}.values.singleOrNull())
        assertTrue(noticePrefs.getStringSet("dismissed",emptySet()).orEmpty().contains(token))
        assertTrue("retry exhaustion must not revive the dismissed reminder",reminders().isEmpty())
    }

    @Test fun foregroundClearUpdatesExistingSummaryButDoesNotRepostAfterRemoval() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val otherId=Identity("test.current.notice.other",0,10793,listOf("other-cert"),2,1,2)
        val otherSnapshot=snapshot.copy(identity=otherId,label="Other")
        val other=entry.copy(identity=otherId,label="Other",invariantDigest=otherSnapshot.invariantDigest())
        assertTrue(JournalStore(context).commit(other))
        ReapplyNotification.show(context,entry)
        assertEquals(1,reminders().size)
        assertTrue(reminders().single().notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString().contains("2"))

        ForegroundState.started()
        try {
            assertTrue(JournalStore(context).commit(other.copy(enabled=false,state=TargetState.NOT_APPLIED)))
            ReapplyNotification.clear(context)
            assertEquals(1,reminders().size)
            assertTrue("the existing summary reflects the remaining unresolved app",
                reminders().single().notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString().contains("1"))

            manager.cancelAll()
            ReapplyNotification.clear(context)
            ReapplyNotification.watchFinished(context,listOf(id.packageName))
            assertTrue("foreground processing must not create a replacement notification",reminders().isEmpty())
        } finally {
            ForegroundState.stopped()
        }
    }
}
