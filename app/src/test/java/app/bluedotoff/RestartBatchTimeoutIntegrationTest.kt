package app.bluedotoff

import android.app.Application
import android.os.Parcel
import app.bluedotoff.core.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** The restart wait timeout gates the real batch pipeline between two durable targets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class RestartBatchTimeoutIntegrationTest {
    private val c get()=RuntimeEnvironment.getApplication()
    private val firmware=Firmware("samsung",37,"90000","timeout-fingerprint","timeout-build","fixture","verified-profile")
    private val packages=listOf("test.restart.timeout.first","test.restart.timeout.second")
    private val identities=packages.mapIndexed{i,p->Identity(p,0,10_620+i,listOf("timeout-signer-$i"),1_700_000_000_000L,7,1_700_000_100_000L)}
    private val scopePrefs get()=c.getSharedPreferences("application-scope",0)
    private val uiPrefs get()=c.getSharedPreferences("ui-state",0)
    private var oldScope:Map<String,Any?> = emptyMap()
    private var oldUi:Map<String,Any?> = emptyMap()

    private fun snapshot(i:Int,bit:Int=0x100)=Snapshot(identities[i],"Restart timeout fixture",listOf(packages[i]),
        true,true,true,false,0x200 or bit,0x300,0,4,4,false,
        peersAuthoritative=true,singletonVerified=true,applicationScope=ApplicationScope.ALL)

    private fun entry(i:Int)=Entry(identities[i],"Restart timeout fixture",SENSITIVITY_BIT,true,
        TargetState.NEEDS_REAPPLY_UPDATE,1,firmware.key,BootSession.current(c),true,
        invariantDigest=snapshot(i).invariantDigest(),settlingVerified=true)

    private inner class Port:BinderBackend(c) {
        val current=packages.indices.associateWith{snapshot(it)}.toMutableMap()
        val writes=java.util.Collections.synchronizedList(mutableListOf<String>())
        val phases=java.util.Collections.synchronizedList(mutableListOf<Pair<String,String>>())
        val firstSetter=CountDownLatch(1)
        val releaseFirst=CountDownLatch(1)

        override fun liveShellServer()=true
        override fun verify()=firmware
        override fun compatibleFirmware()=firmware
        override fun read(packageName:String)=current.getValue(packages.indexOf(packageName))
        override fun writeFineBit(packageName:String,originalBit:Int) {
            writes+=packageName
            if(packageName==packages[0]) {
                firstSetter.countDown()
                check(releaseFirst.await(5,TimeUnit.SECONDS)){"test did not release the admitted first setter"}
            }
            val i=packages.indexOf(packageName)
            val before=current.getValue(i)
            current[i]=before.copy(fineFlags=(before.fineFlags and SENSITIVITY_BIT.inv()) or originalBit)
        }
        override fun recordVerification(phase:String,s:Snapshot,wrote:Boolean){phases+=s.identity.packageName to phase}
        override fun <T> transact(service:String,descriptor:String,method:String,input:(Parcel)->Unit,output:(Parcel)->T):T=
            error("unexpected Binder transaction in fake restart backend")
    }

    @Before fun prepare(){
        JournalTestFiles.clear(c)
        android.provider.Settings.Global.putInt(c.contentResolver,android.provider.Settings.Global.BOOT_COUNT,1)
        oldScope=scopePrefs.all.toMap();oldUi=uiPrefs.all.toMap()
        assertTrue("the fake snapshots exercise the explicit ALL-scope write path",ScopePreferences(c).select(ApplicationScope.ALL))
        uiPrefs.edit().putBoolean("autoReapply",true).putBoolean("pcStart",false).commit()
    }

    @After fun cleanup(){
        JournalTestFiles.clear(c)
        java.io.File(c.filesDir,"reapply-history.jsonl").delete()
        restore(scopePrefs,oldScope);restore(uiPrefs,oldUi)
    }

    private fun restore(prefs:android.content.SharedPreferences,values:Map<String,Any?>){
        val edit=prefs.edit().clear()
        values.forEach{(key,value)->when(value){is Boolean->edit.putBoolean(key,value);is Int->edit.putInt(key,value);is Long->edit.putLong(key,value);is Float->edit.putFloat(key,value);is String->edit.putString(key,value);is Set<*>->edit.putStringSet(key,value.filterIsInstance<String>().toSet())}}
        edit.commit()
    }

    @Test fun timeoutClosesAdmissionAfterFirstSetterAndRealBatchSettlesOnlyThatTarget(){
        val store=JournalStore(c)
        packages.indices.forEach{assertTrue(store.commit(entry(it)))}
        val port=Port()
        val helpers=BatchHelpers{work->work(port)}
        val done=CountDownLatch(1)
        val permit=AtomicBoolean(true)
        val outcome=AtomicReference<BatchOutcome?>()
        val workerFailure=AtomicReference<Throwable?>()
        val expected=identities.mapIndexed{i,id->packages[i] to id}.toMap()

        assertTrue(BatchRuntime.start(packages.size,hide=true,auto=true){report->
            try{
                BatchPipeline.run(c,packages,emptyMap(),hide=true,show=false,auto=true,beforeUninstall=false,
                    reapplying=emptySet(),autoSource=ReapplySource.RESTART,canStart={permit.get()},background=true,
                    report=report,expectedInstalls=expected,connectedHelpers=helpers).also{outcome.set(it)}
            }catch(error:Throwable){workerFailure.set(error);throw error}
            finally{done.countDown()}
        })

        try{
            assertTrue("the first target reached its checked setter",port.firstSetter.await(3,TimeUnit.SECONDS))
            val pending=JournalStore(c).entries().associateBy{it.identity.packageName}
            assertEquals(TargetState.PENDING_HIDE,pending.getValue(packages[0]).state)
            assertEquals(SENSITIVITY_BIT,pending.getValue(packages[0]).originalBit)
            assertEquals(TargetState.NEEDS_REAPPLY_UPDATE,pending.getValue(packages[1]).state)
            assertEquals(SENSITIVITY_BIT,pending.getValue(packages[1]).originalBit)

            assertFalse("the real restart wait expires while the first admitted write is blocked",
                RestartRecoveryJob.awaitBatch(done,permit,25))
            assertFalse("timeout must revoke admission before the first operation is released",permit.get())
        }finally{
            port.releaseFirst.countDown()
            val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(6)
            while(done.count>0&&System.nanoTime()<until){
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(100))
                done.await(10,TimeUnit.MILLISECONDS)
            }
            assertEquals("the started worker must drain before test cleanup",0L,done.count)
        }

        assertTrue("the started batch must drain its existing target",done.await(6,TimeUnit.SECONDS))
        assertNull("the pipeline callback should complete without a worker exception",workerFailure.get())
        val result=requireNotNull(outcome.get())
        val durable=JournalStore(c).entries().associateBy{it.identity.packageName}
        assertEquals(listOf(packages[0]),port.writes.toList())
        assertEquals(0,port.current.getValue(0).bit)
        assertEquals(0x100,port.current.getValue(1).bit)
        assertEquals(TargetState.APPLIED,durable.getValue(packages[0]).state)
        assertTrue(durable.getValue(packages[0]).settlingVerified)
        assertEquals(SENSITIVITY_BIT,durable.getValue(packages[0]).originalBit)
        assertEquals(TargetState.NEEDS_REAPPLY_UPDATE,durable.getValue(packages[1]).state)
        assertEquals(SENSITIVITY_BIT,durable.getValue(packages[1]).originalBit)
        assertTrue(port.phases.contains(packages[0] to "settled_500ms"))
        assertTrue(port.phases.contains(packages[0] to "settled_1500ms"))
        assertTrue(result.results.single{it.packageName==packages[0]}.success)
        assertFalse(result.results.single{it.packageName==packages[1]}.success)
    }
}
