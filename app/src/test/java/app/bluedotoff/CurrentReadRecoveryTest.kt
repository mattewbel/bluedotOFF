package app.bluedotoff

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class CurrentReadRecoveryTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private val journalFile get()=File(app.noBackupFilesDir,"original-bit-journal.json")
    private val owner=Any()
    private val id=Identity("test.current.read",0,10456,listOf("cert"),10,2,30)
    private val firmware="fingerprint|build|oneui|37|model|verified"
    private val entry=Entry(id,"Test",SENSITIVITY_BIT,true,TargetState.NEEDS_REAPPLY_UPDATE,100,
        firmware,"boot",true,invariantDigest=Snapshot(id,"Test",listOf(id.packageName),true,true,true,false,
            0x200,0x200,0,4,4,false).invariantDigest(),settlingVerified=true)
    private val error get()=CurrentStateUnavailableException("temporarily unavailable")

    @Before fun setUp() {
        CurrentReadRecovery.cancelOwner(owner)
        app.getSharedPreferences("current-read-recovery",0).edit().clear().commit()
        journalFile.delete();File(journalFile.path+".new").delete()
        assertTrue(JournalStore(app).commit(entry))
    }

    @After fun tearDown() {
        CurrentReadRecovery.cancelOwner(owner)
        app.getSharedPreferences("current-read-recovery",0).edit().clear().commit()
        journalFile.delete();File(journalFile.path+".new").delete()
    }

    private fun advance(ms:Long)=shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun scheduledDispatch():Runnable {
        val holder=CurrentReadRecovery::class.java.getDeclaredField("tickets").apply{isAccessible=true}.get(CurrentReadRecovery) as Map<*,*>
        val ticket=checkNotNull(holder.values.single())
        return checkNotNull(ticket.javaClass.getDeclaredField("dispatch").apply{isAccessible=true}.get(ticket)) as Runnable
    }

    @Test fun retriesAtFiveFifteenAndThirtySecondsThenSuccessClearsTheEpisode() {
        val start=android.os.SystemClock.elapsedRealtime()
        val times=mutableListOf<Long>()
        var finished=0
        lateinit var signal:(Set<String>)->Boolean
        signal={ names ->
            assertTrue(CurrentReadRecovery.admit(id.packageName))
            assertEquals(setOf(id.packageName),names)
            times += android.os.SystemClock.elapsedRealtime()-start
            if(times.size<3) {
                assertTrue(CurrentReadRecovery.defer(app,owner,listOf(entry),error,{true},signal,{finished++}))
            } else CurrentReadRecovery.complete(app,names)
            true
        }
        assertTrue(CurrentReadRecovery.defer(app,owner,listOf(entry),error,{true},signal,{finished++}))
        assertEquals(setOf(id.packageName),CurrentReadRecovery.pendingNames())
        assertFalse(CurrentReadRecovery.interrupted(app))

        advance(4_999)
        assertTrue(times.isEmpty())
        advance(1)
        advance(14_999)
        assertEquals(listOf(5_000L),times)
        advance(1)
        advance(29_999)
        assertEquals(listOf(5_000L,20_000L),times)
        advance(1)
        assertEquals(listOf(5_000L,20_000L,50_000L),times)
        assertTrue(CurrentReadRecovery.pendingNames().isEmpty())
        assertFalse(CurrentReadRecovery.interrupted(app))
        assertEquals(0,finished)
    }

    @Test fun duplicateInitialFailureDoesNotMoveTheScheduledReadOrConsumeRetryBudget() {
        var signals=0
        lateinit var signal:(Set<String>)->Boolean
        signal={ names ->
            assertTrue(CurrentReadRecovery.admit(id.packageName))
            signals++
            if(signals==1) assertTrue(CurrentReadRecovery.defer(app,owner,listOf(entry),error,{true},signal,{}))
            true
        }
        repeat(4) { assertTrue(CurrentReadRecovery.defer(app,owner,listOf(entry),error,{true},signal,{})) }
        advance(4_999)
        assertEquals(0,signals)
        advance(1)
        assertEquals(1,signals)
        advance(14_999)
        assertEquals(1,signals)
        advance(1)
        assertEquals(2,signals)
        assertEquals(setOf(id.packageName),CurrentReadRecovery.pendingNames())
    }

    @Test fun cancellingOwnerStopsCallbacksAndLeavesAVisibleUnconfirmedEpisode() {
        var signals=0
        var finished=0
        assertTrue(CurrentReadRecovery.defer(app,owner,listOf(entry),error,{true},{signals++;true},{finished++}))
        CurrentReadRecovery.cancelOwner(owner)
        assertTrue(CurrentReadRecovery.pendingNames().isEmpty())
        assertTrue(CurrentReadRecovery.interrupted(app))
        advance(60_000)
        assertEquals(0,signals)
        assertEquals(0,finished)
        assertTrue(CurrentReadRecovery.interrupted(app))
    }

    @Test fun journalChangeEndsTheEpisodeWithoutSendingItsSavedTarget() {
        var signals=0
        var finished=0
        assertTrue(CurrentReadRecovery.defer(app,owner,listOf(entry),error,{true},{signals++;true},{finished++}))
        assertTrue(JournalStore(app).commit(entry.copy(restoreRequested=true)))
        advance(5_000)
        assertEquals(0,signals)
        assertEquals(1,finished)
        assertTrue(CurrentReadRecovery.pendingNames().isEmpty())
        assertTrue(CurrentReadRecovery.interrupted(app))
    }

    @Test fun lifetimeExpiryEndsPendingWorkAndReportsItAsUnconfirmed() {
        var signals=0
        var finished=0
        assertTrue(CurrentReadRecovery.defer(app,owner,listOf(entry),error,{true},{signals++;true},{finished++}))
        advance(CurrentReadRetry.MAX_LIFETIME_MS)
        assertEquals(1,signals)
        assertEquals(1,finished)
        assertTrue(CurrentReadRecovery.pendingNames().isEmpty())
        assertTrue(CurrentReadRecovery.interrupted(app))
    }

    @Test fun ordinaryExceptionDoesNotEnterRetryQueue() {
        var signals=0
        var finished=0
        assertFalse(CurrentReadRecovery.defer(app,owner,listOf(entry),IllegalStateException("not transient"),{true},
            {signals++;true},{finished++}))
        advance(60_000)
        assertEquals(0,signals)
        assertEquals(0,finished)
        assertTrue(CurrentReadRecovery.pendingNames().isEmpty())
        assertFalse(CurrentReadRecovery.interrupted(app))
    }
    @Test fun unstartedWorkerAdmissionGetsAnotherSignalWithoutSpendingARead() {
        var signals=0
        val names=setOf(id.packageName)
        assertTrue(CurrentReadRecovery.defer(app,owner,listOf(entry),error,{true},{signals++;true},{}))
        advance(5_000);assertEquals(1,signals)
        CurrentReadRecovery.resumePending(names)
        advance(999);assertEquals(1,signals)
        advance(1);assertEquals(2,signals)
        assertTrue(CurrentReadRecovery.admit(id.packageName))
        assertTrue(CurrentReadRecovery.defer(app,owner,listOf(entry),error,{true},{signals++;true},{}))
        advance(14_999);assertEquals(2,signals)
        advance(1);assertEquals(3,signals)
    }
    @Test fun elapsedExpiryDoesNotNeedTheMainTimerToRunBeforeRevealingUnknown() {
        var finished=0
        assertTrue(CurrentReadRecovery.defer(app,owner,listOf(entry),error,{true},{true},{finished++}))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(120_000))
        assertTrue(CurrentReadRecovery.pendingNames().isEmpty())
        assertTrue(CurrentReadRecovery.interrupted(app))
        assertEquals("expiry is delivered after main looper processing",0,finished)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1,finished)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("one episode has one terminal callback",1,finished)
        assertTrue(CurrentReadRecovery.admit(id.packageName))
        assertFalse(CurrentReadRecovery.defer(app,owner,listOf(entry),error,{true},{true},{}))
    }
    @Test fun aDifferentFailureEndsSuppressionAndCannotReviveAnInactiveTicket() {
        assertTrue(CurrentReadRecovery.defer(app,owner,listOf(entry),error,{true},{true},{}))
        CurrentReadRecovery.end(setOf(id.packageName))
        assertTrue(CurrentReadRecovery.pendingNames().isEmpty())
        assertTrue(CurrentReadRecovery.interrupted(app))
        assertFalse(CurrentReadRecovery.defer(app,owner,listOf(entry),error,{true},{true},{}))
    }

    @Test fun staleDispatchBlockedInJournalReadCannotReplaceOrFireTheNewDueAttempt() {
        val entered=CountDownLatch(1)
        val release=CountDownLatch(1)
        val shouldBlock=AtomicBoolean(false)
        val threadFailure=AtomicReference<Throwable?>(null)
        val blockedContext=object:ContextWrapper(app) {
            override fun getApplicationContext():Context=this
            override fun getNoBackupFilesDir():File {
                if(shouldBlock.compareAndSet(true,false)) {
                    entered.countDown()
                    check(release.await(5,TimeUnit.SECONDS)){"test did not release the blocked journal read"}
                }
                return super.getNoBackupFilesDir()
            }
        }
        var signals=0
        lateinit var signal:(Set<String>)->Boolean
        signal={names->
            assertTrue(CurrentReadRecovery.admit(id.packageName))
            signals++
            assertTrue(CurrentReadRecovery.defer(blockedContext,owner,listOf(entry),error,{true},signal,{}))
            true
        }
        assertTrue(CurrentReadRecovery.defer(blockedContext,owner,listOf(entry),error,{true},signal,{}))
        val oldDispatch=scheduledDispatch()

        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        shouldBlock.set(true)
        val staleThread=Thread {
            try { oldDispatch.run() } catch(error:Throwable) { threadFailure.set(error) }
        }
        try {
            staleThread.start()
            assertTrue("old dispatch reached the gated JournalStore read",entered.await(5,TimeUnit.SECONDS))

            assertTrue("retry due time was admitted while old dispatch was blocked",CurrentReadRecovery.admit(id.packageName))
            assertTrue("the failed retry schedules the next +15 second attempt",CurrentReadRecovery.defer(
                blockedContext,owner,listOf(entry),error,{true},signal,{}))
            val newDispatch=scheduledDispatch()
            assertNotSame("rescheduling creates a distinct due action",oldDispatch,newDispatch)

            release.countDown()
            staleThread.join(5_000)
            assertFalse("blocked old dispatch terminates",staleThread.isAlive)
            threadFailure.get()?.let{throw IllegalStateException("stale dispatch failed",it)}
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("stale D1 must not fire or clear D2",0,signals)

            org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(14_999))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("D2 does not run before its new due time",0,signals)
            org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(1))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("D2 fires once at its own due time",1,signals)
        } finally {
            release.countDown()
            staleThread.join(5_000)
            CurrentReadRecovery.cancelOwner(owner)
        }
    }

}
