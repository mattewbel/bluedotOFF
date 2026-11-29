package app.bluedotoff

import android.app.Application
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import app.bluedotoff.core.*
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The widget's explicit refresh may reapply only reconciled, still-owned registrations. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class WidgetReapplyTest {
    private val c get()=ApplicationProvider.getApplicationContext<Application>()
    private val firmware=Firmware("samsung",37,"90000","widget-fingerprint","widget-build","fixture","widget-profile")
    private val packages=listOf("test.widget.reapply","test.widget.held","test.widget.restored")
    private val identities=packages.mapIndexed{i,p->Identity(p,0,10550+i,listOf("widget-signer-$i"),1_700_000_000_000L,7,1_700_000_100_000L)}
    private val sharedNames=packages.take(2).sorted()
    private val sharedIds=sharedNames.map{Identity(it,0,10600,listOf("shared-signer"),1_700_000_000_100L,3,1_700_000_100_200L)}
    private fun snapshot(i:Int,bit:Int=0x300):Snapshot {
        val id=identities[i];return Snapshot(id,"Widget fixture",listOf(id.packageName),true,true,true,false,bit,0x300,0,4,4,false,
            sharedUserId=null,peersAuthoritative=true,singletonVerified=true,applicationScope=ApplicationScope.ALL)
    }
    private inner class Port(initialBits:List<Int> = List(packages.size){0x300}):BinderBackend(c) {
        val bits=initialBits.toMutableList();val writes=mutableListOf<String>();var failOnPackage:String?=null;var sharedMode=false;var reads=0
        override fun liveShellServer()=true
        override fun verify()=firmware
        override fun compatibleFirmware()=firmware
        override fun read(packageName:String):Snapshot {
            reads++
            val i=packages.indexOf(packageName);require(i>=0)
            if(sharedMode&&packageName in sharedNames){val id=sharedIds[sharedNames.indexOf(packageName)];return Snapshot(id,"Widget shared fixture",sharedNames,true,true,true,false,bits[i],0x300,0,4,4,false,
                sharedUserId="widget.shared",peersAuthoritative=true,applicationScope=ApplicationScope.ALL)}
            return snapshot(i,bits[i])
        }
        override fun writeFineBit(packageName:String,originalBit:Int) {
            writes+=packageName
            if(packageName==failOnPackage)throw IllegalStateException("fixture setter failure")
            val i=packages.indexOf(packageName);bits[i]=(bits[i] and 0x100.inv()) or originalBit
        }
        override fun writeFineGroupChecked(expected:List<Snapshot>,wanted:Int){
            if(expected.any{it.identity.packageName==failOnPackage})throw IllegalStateException("fixture group setter failure")
            expected.forEach{val i=packages.indexOf(it.identity.packageName);writes+=it.identity.packageName;bits[i]=(bits[i] and 0x100.inv()) or wanted}
        }
        override fun <T> transact(service:String,descriptor:String,method:String,input:(Parcel)->Unit,output:(Parcel)->T):T=error("unexpected Binder transaction")
    }
    private fun entry(i:Int=0,bit:Int=0x300,state:TargetState=TargetState.NEEDS_REAPPLY_UPDATE,enabled:Boolean=true,
        retry:Boolean=false,restore:Boolean=false,group:List<Identity> = emptyList()):Entry {
        val s=snapshot(i,bit)
        return Entry(identities[i],"Widget fixture",0x100,enabled,state,System.currentTimeMillis(),firmware.key,BootSession.current(c),true,
            invariantDigest=s.invariantDigest(),settlingVerified=true,groupIdentities=group,retryHide=retry,restoreRequested=restore)
    }
    private fun save(vararg records:Entry) { val store=JournalStore(c);records.forEach{assertTrue(store.commit(it))} }
    private fun helpers(port:Port)=BatchHelpers { work -> work(port) }
    /** An app that is already off is registered too (as in 1.3.5): Android can turn it back on at a restart (Fold7, 2026-11-29). */
    @Test fun manualRegistrationAlsoRegistersAppsThatAreAlreadyOff() {
        val port=Port(listOf(0x200,0x200,0x200))
        save(entry(1,bit=0x200).copy(originalBit=0,changedByUs=false))
        val added=BatchPipeline.run(c,listOf(packages[0]),emptyMap(),true,false,false,false,emptySet(),
            ReapplySource.MANUAL,{true},false,{},connectedHelpers=helpers(port))
        assertTrue(added.results.single().success)
        assertNull(added.results.single().skippedAlreadyOff)
        val entries=JournalStore(c).entries().associateBy{it.identity.packageName}
        assertTrue(entries.getValue(packages[0]).enabled)
        assertEquals(0,entries.getValue(packages[0]).originalBit)
        assertTrue("The existing registration stays",entries.getValue(packages[1]).enabled)
        assertTrue(port.writes.isEmpty())
    }
    private fun run(port:Port,canStart:()->Boolean={true})=WidgetCheckService.refreshRegistered(c,helpers(port),canStart)
    private fun sharedEntry(i:Int,state:TargetState=TargetState.NEEDS_REAPPLY_UPDATE):Entry {
        val s=Port().apply{sharedMode=true}.read(sharedNames[i])
        return Entry(sharedIds[i],"Widget shared fixture",0x100,true,state,System.currentTimeMillis(),firmware.key,BootSession.current(c),true,
            invariantDigest=s.invariantDigest(),settlingVerified=true,sharedUserId="widget.shared",groupIdentities=sharedIds)
    }

    private var scopeBefore:Map<String,*> = emptyMap<String,Any?>()
    private var hadAutoPreference=false
    private var autoPreference=false

    @Before fun configureScope(){
        scopeBefore=c.getSharedPreferences("application-scope",0).all
        val ui=c.getSharedPreferences("ui-state",0);hadAutoPreference=ui.contains("autoReapply");autoPreference=ui.getBoolean("autoReapply",true)
        assertTrue(ScopePreferences(c).select(ApplicationScope.ALL))
        ui.edit().putBoolean("autoReapply",false).commit()
        File(c.filesDir,"reapply-history.jsonl").delete()
    }

    @After fun cleanJournal(){
        File(c.noBackupFilesDir,"original-bit-journal.json").delete();File(c.filesDir,"reapply-history.jsonl").delete()
        val scope=c.getSharedPreferences("application-scope",0);val edit=scope.edit().clear()
        scopeBefore.forEach{(key,value)->when(value){is Boolean->edit.putBoolean(key,value);is Int->edit.putInt(key,value);is Long->edit.putLong(key,value);is String->edit.putString(key,value);is Set<*>->edit.putStringSet(key,value.filterIsInstance<String>().toSet())}}
        edit.commit()
        val ui=c.getSharedPreferences("ui-state",0).edit();if(hadAutoPreference)ui.putBoolean("autoReapply",autoPreference)else ui.remove("autoReapply");ui.commit()
    }

    @Test fun checkedRefreshReappliesOnlyAfterAFullSuccessfulReadAndVerifiedWrite(){
        save(entry())
        val port=Port()
        val result=run(port)
        assertTrue(result.checked)
        assertEquals(1,result.reapplied)
        assertEquals(listOf(packages[0]),port.writes)
        assertEquals(0x100,JournalStore(c).entries().single().originalBit)
        assertEquals(TargetState.APPLIED,JournalStore(c).entries().single().state)
        assertEquals("successful hide retains all non-target permission flags",0x200,port.bits[0])
        assertFalse("an explicit widget tap is independent of app-open reapply preference",c.getSharedPreferences("ui-state",0).getBoolean("autoReapply",true))
        assertEquals(ReapplySource.MANUAL,ReapplyHistoryStore(c).entries().single{it.packageName==packages[0]}.source)
    }

    @Test fun alreadyHiddenRegistrationIsCheckedButNotCountedAsReapplied(){
        save(entry(bit=0x200))
        val port=Port(listOf(0x200,0x300,0x300))
        val result=run(port)
        assertTrue(result.checked)
        assertEquals(0,result.reapplied)
        assertTrue(port.writes.isEmpty())
    }

    @Test fun fullCheckNearServiceTimeoutKeepsTheTargetPendingWithoutStartingAWrite(){
        val tap=10_000L
        assertTrue(WidgetCheckService.timeForWrite(tap,tap+149_999L))
        assertFalse(WidgetCheckService.timeForWrite(tap,tap+150_000L))
        save(entry())
        val port=Port()
        val result=WidgetCheckService.refreshRegistered(c,helpers(port),{true}){WidgetCheckService.timeForWrite(tap,tap+150_000L)}
        assertTrue(result.checked)
        assertEquals(0,result.reapplied)
        assertTrue(port.writes.isEmpty())
        assertTrue(UiModel(entries=JournalStore(c).entries()).reapplyEntries.any{it.identity.packageName==packages[0]})
    }

    @Test fun cancellationBeforeWorkCannotClaimACompleteCheckOrChangeTheJournal(){
        val saved=entry();save(saved)
        val port=Port();val result=run(port){false}
        assertFalse(result.checked)
        assertEquals(0,result.reapplied)
        assertTrue(port.writes.isEmpty())
        assertEquals(saved,JournalStore(c).entries().single())
    }

    @Test fun manualHoldAndRestoredEntryAreNeverWidgetReapplyTargets(){
        val held=entry(state=TargetState.FAILED_SAFE).copy(retryHide=false)
        val restored=entry(i=2,state=TargetState.NOT_APPLIED,enabled=false)
        save(held,restored)
        val port=Port();val result=run(port)
        assertTrue(result.checked)
        assertEquals(0,result.reapplied)
        assertTrue(port.writes.isEmpty())
        assertEquals(held,JournalStore(c).entries().first{it.identity.packageName==held.identity.packageName})
    }

    @Test fun aSetterFailureDoesNotProduceAReappliedSuccess(){
        save(entry())
        val port=Port().apply{failOnPackage=packages[0]}
        val result=run(port)
        assertTrue(result.checked)
        assertEquals(0,result.reapplied)
        assertTrue(port.writes.isNotEmpty())
        assertNotEquals(TargetState.APPLIED,JournalStore(c).entries().single().state)
    }

    @Test fun eligibilityWithdrawnAfterFullScanButBeforeFirstSetterPreventsTheWrite(){
        save(entry())
        val port=Port()
        // First read is the complete widget scan, second is SafetyEngine's fresh before-read, and third is its
        // preflight immediately before canStart gates the setter.
        val result=run(port){port.reads<3}
        assertTrue("the read-only full scan completed",result.checked)
        assertEquals(0,result.reapplied)
        assertTrue("the target setter must not run after eligibility is withdrawn",port.writes.isEmpty())
        assertEquals(0x300,port.bits[0])
        assertNotEquals(TargetState.APPLIED,JournalStore(c).entries().single().state)
    }

    @Test(timeout=20_000) fun onlyEarlierVerifiedChangesCountWhenALaterTargetFails(){
        save(entry(0),entry(1))
        val port=Port().apply{failOnPackage=packages[1]}
        // Production waits on Android elapsed time between verifications. Advance Robolectric's paused clock as it waits.
        val clock=java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
        val result=try{
            clock.scheduleAtFixedRate({org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(100))},
                0,100,java.util.concurrent.TimeUnit.MILLISECONDS)
            run(port)
        }finally{clock.shutdownNow()}
        assertTrue(result.checked)
        assertTrue(result.failed)
        assertEquals("only the earlier target passed settle verification",1,result.reapplied)
        assertEquals(0x200,port.bits[0])
        assertEquals(0x300,port.bits[1])
        val saved=JournalStore(c).entries().associateBy{it.identity.packageName}
        assertEquals(TargetState.APPLIED,saved.getValue(packages[0]).state)
        assertNotEquals(TargetState.APPLIED,saved.getValue(packages[1]).state)
    }

    @Test fun aSafeSharedGroupIsCountedByItsVerifiedChangedMembers(){
        val first=sharedEntry(0);val second=sharedEntry(1);save(first,second)
        val port=Port().apply{sharedMode=true}
        val result=run(port)
        assertTrue(result.checked)
        assertEquals("both members changed through one verified group operation",2,result.reapplied)
        assertEquals(sharedNames.toSet(),port.writes.toSet())
        assertEquals(2,port.writes.size)
        assertTrue(JournalStore(c).entries().all{it.state==TargetState.APPLIED})
    }

    @Test fun aBlockedSharedPeerDoesNotPreventAnIndependentEligibleApp(){
        save(sharedEntry(0),sharedEntry(1,TargetState.FAILED_ROLLBACK),entry(2))
        val port=Port().apply{sharedMode=true}
        val result=run(port)
        assertTrue(result.checked)
        assertEquals(1,result.reapplied)
        assertEquals(listOf(packages[2]),port.writes)
        assertEquals(TargetState.FAILED_ROLLBACK,JournalStore(c).entries().first{it.identity.packageName==sharedNames[1]}.state)
    }
}
