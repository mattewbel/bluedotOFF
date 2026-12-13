package app.bluedotoff

import android.app.Application
import app.bluedotoff.core.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** Real journal/A-F-B commit boundaries crossed through the core safety and management paths. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class JournalCommitBoundaryIntegrationTest {
    private val context get()=RuntimeEnvironment.getApplication()
    private val pkg="test.commit.boundary"
    private val id=Identity(pkg,0,10_501,listOf("fixture-signer"),1_700_000_000_000L,4,1_700_000_000_010L)
    private val firmware=Firmware("samsung",37,"90000","new-fingerprint","new-build","fixture","verified-profile")
    private fun snapshot(bit:Int=SENSITIVITY_BIT)=Snapshot(id,"Boundary fixture",listOf(pkg),true,true,true,false,
        0x200 or bit,0x300,0,4,4,false,applicationScope=ApplicationScope.ALL)
    private fun applied(original:Int=SENSITIVITY_BIT)=Entry(id,"Boundary fixture",original,true,TargetState.APPLIED,
        1,firmware.key,"count:1",true,invariantDigest=snapshot().invariantDigest(),settlingVerified=true)
    private fun locked(original:Int=SENSITIVITY_BIT)=applied(original).copy(state=TargetState.FAILED_ROLLBACK,
        restoreRequested=true,settlingVerified=false,error="prior rollback lock")
    private fun store(io:JournalFileIo=JournalFileIo())=JournalStore(context,io)

    /** Throw only after the requested fence generation has been written and synced successfully. */
    private class FailAfterFencePublication(private val ordinal:Int=1):JournalFileIo(){
        var fencePublications=0;private set
        var fired=false;private set
        override fun publish(file:File,bytes:ByteArray){
            super.publish(file,bytes)
            if(file.name.endsWith(".fence")&&++fencePublications==ordinal){
                fired=true
                throw IOException("simulated process-visible failure after fence publication")
            }
        }
    }
    private inner class Port(private var current:Snapshot):TargetPort {
        val writes=mutableListOf<Int>()
        var reads=0
        override fun read(packageName:String):Snapshot{reads++;require(packageName==current.identity.packageName);return current}
        override fun writeFineBit(packageName:String,originalBit:Int){
            require(packageName==current.identity.packageName)
            writes+=originalBit
            current=current.copy(fineFlags=(current.fineFlags and SENSITIVITY_BIT.inv()) or originalBit)
        }
        override fun compatibleFirmware()=firmware
    }
    private class ObservedJournal(private val delegate:JournalStore):Journal by delegate {
        var managementReturned:Boolean?=null
        override fun changeManagement(expected:List<Entry>,exclude:Boolean)=delegate.changeManagement(expected,exclude).also{managementReturned=it}
    }

    @Before fun clear(){JournalTestFiles.clear(context)}

    @Test fun restoreRequestRemainsDurableWhenCommitReportsFailureAfterFencePublication(){
        val initial=applied()
        assertTrue(store().commit(initial))
        val failure=FailAfterFencePublication()
        val requestStore=store(failure)

        val result=runCatching{SafetyEngine.requestRestore(requestStore,setOf(pkg))}
        assertTrue("requestRestore must report the failed commit to its caller",result.isFailure)
        assertTrue(failure.fired)

        val recovered=store().entries().single()
        assertTrue(recovered.restoreRequested)
        assertEquals(initial.originalBit,recovered.originalBit)
        assertEquals(initial.state,recovered.state)
        assertFalse("a retained restore intent cannot be automatically re-hidden",WatchPolicy.eligible(recovered))
        assertTrue(WatchPolicy.units(listOf(recovered),setOf(pkg)).isEmpty())
    }

    @Test fun failedPendingHideCommitNeverCallsTheSetterEvenWhenTheIntentIsRecoverable(){
        val sentinel=applied(original=0).copy(identity=id.copy(packageName="test.commit.sentinel",uid=10_502),
            label="Sentinel",enabled=false,state=TargetState.NOT_APPLIED,changedByUs=false,settlingVerified=false)
        assertTrue(store().commit(sentinel)) // Ensure this request uses an ordinary A/F/B update, not first-time bootstrap.
        val failure=FailAfterFencePublication()
        val port=Port(snapshot())
        val result=runCatching{SafetyEngine(port,store(failure),{100L},{"count:2"},wait={}).userHide(pkg)}

        assertTrue("the API must not report a hide after its pending commit returned false",result.isFailure)
        assertTrue(failure.fired)
        assertTrue("no permission setter may run before a durable pending record",port.writes.isEmpty())
        val entries=store().entries()
        val pending=entries.single{it.identity.packageName==pkg}
        assertEquals(TargetState.PENDING_HIDE,pending.state)
        assertEquals(SENSITIVITY_BIT,pending.originalBit)
        assertTrue(entries.any{it.identity.packageName==sentinel.identity.packageName})
    }

    @Test fun failedFinalHideCommitKeepsTheSettledIntentAndDoesNotRollBackTheSingleSetter(){
        val initial=applied()
        assertTrue(store().commit(initial))
        val failure=FailAfterFencePublication(ordinal=2) // First fence is PENDING_HIDE; second is APPLIED.
        val port=Port(snapshot())

        val result=runCatching{SafetyEngine(port,store(failure),{200L},{"count:2"},wait={}).userHide(pkg)}

        assertTrue("a failed final journal commit must not claim success",result.isFailure)
        assertTrue(failure.fired)
        assertEquals("only the requested hide setter ran; no rollback setter followed",listOf(0),port.writes)
        assertEquals(0,port.read(pkg).bit)
        val recovered=store().entries().single()
        assertEquals(TargetState.APPLIED,recovered.state)
        assertTrue(recovered.settlingVerified)
        assertEquals(initial.originalBit,recovered.originalBit)
        assertEquals("count:2",recovered.bootSession)
    }

    @Test fun exclusionAndResumeReportFailureButRetainFenceSelectedRevisionAndRestoreIntent(){
        val initial=locked(original=0)
        assertTrue(store().commit(initial))

        val excludeFailure=FailAfterFencePublication()
        val observedExclude=ObservedJournal(store(excludeFailure))
        val excludeResult=runCatching{ManagementExclusion.change(observedExclude,listOf(initial),true)}
        assertTrue(excludeResult.isFailure)
        assertTrue(excludeFailure.fired)
        assertEquals(false,observedExclude.managementReturned)

        val excluded=store().entries().single()
        assertTrue(excluded.managementExcluded)
        assertEquals(1L,excluded.managementRevision)
        assertEquals(initial.state,excluded.state)
        assertTrue(excluded.restoreRequested)
        assertEquals(initial.originalBit,excluded.originalBit)
        assertFalse(WatchPolicy.eligible(excluded))

        val resumeFailure=FailAfterFencePublication()
        val observedResume=ObservedJournal(store(resumeFailure))
        val resumeResult=runCatching{ManagementExclusion.change(observedResume,listOf(excluded),false)}
        assertTrue(resumeResult.isFailure)
        assertTrue(resumeFailure.fired)
        assertEquals(false,observedResume.managementReturned)

        val resumed=store().entries().single()
        assertFalse(resumed.managementExcluded)
        assertEquals(2L,resumed.managementRevision)
        assertEquals(initial.state,resumed.state)
        assertTrue(resumed.restoreRequested)
        assertEquals(initial.originalBit,resumed.originalBit)
        assertFalse("resuming management does not clear restore intent or unlock a rollback",WatchPolicy.eligible(resumed))
    }
}
