package app.bluedotoff

import android.app.Application
import android.os.Parcel
import app.bluedotoff.core.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Real pipeline and journal. Only the device transport and Android's second policy update are simulated. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class ReconnectSettlementTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private val firmware=Firmware("samsung",37,"90000","test","fixture","fixture","verified")
    private val store get()=JournalStore(app)
    private val names=listOf("test.stable","test.returned")
    private val ids=names.mapIndexed { i,p-> Identity(p,0,10500+i,listOf("test"),1234L,7,4567L) }
    private fun snapshot(i:Int)=Snapshot(ids[i],"fixture",listOf(names[i]),
        true,true,true,false,0x300,0x300,0,4,4,false,
        peersAuthoritative=true,singletonVerified=true,applicationScope=ApplicationScope.ALL)
    private fun entry(i:Int)=Entry(ids[i],"fixture",SENSITIVITY_BIT,true,TargetState.NEEDS_REAPPLY_POLICY,
        1L,firmware.key,BootSession.current(app),true,invariantDigest=snapshot(i).invariantDigest(),settlingVerified=true)
    private inner class Port:BinderBackend(app) {
        val state=names.indices.associate{names[it] to snapshot(it)}.toMutableMap()
        val writes=mutableListOf<String>()
        var reads=0
        var repeats=1
        var during="settled_500ms"
        var onReturn:()->Unit={}
        override fun liveShellServer()=true
        override fun verify()=firmware
        override fun compatibleFirmware()=firmware
        override fun read(packageName:String):Snapshot { reads++;return state.getValue(packageName) }
        override fun writeFineBit(packageName:String,originalBit:Int) {
            writes+=packageName
            val old=state.getValue(packageName)
            state[packageName]=old.copy(fineFlags=(old.fineFlags and SENSITIVITY_BIT.inv()) or originalBit)
        }
        override fun recordVerification(phase:String,s:Snapshot,wrote:Boolean) {
            if(phase==during && wrote && s.identity.packageName==names.last() && repeats>0){
                repeats--
                state[names.last()]=snapshot(1)
                onReturn()
            }
        }
        override fun <T> transact(service:String,descriptor:String,method:String,input:(Parcel)->Unit,output:(Parcel)->T):T=
            error("unexpected Binder access")
    }
    @Before fun prepare(){
        JournalTestFiles.clear(app)
        android.provider.Settings.Global.putInt(app.contentResolver,android.provider.Settings.Global.BOOT_COUNT,1)
        assertTrue(ScopePreferences(app).select(ApplicationScope.ALL))
        names.indices.forEach{assertTrue(store.commit(entry(it)))}
    }
    @After fun finish(){
        JournalTestFiles.clear(app)
        java.io.File(app.filesDir,"reapply-history.jsonl").delete()
    }
    private fun run(port:Port,single:Boolean=false,allowed:(()->Boolean)?=null):BatchOutcome {
        val targets=if(single)names.takeLast(1) else names
        val timer=java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
        timer.scheduleAtFixedRate({
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(100))
        },0,10,java.util.concurrent.TimeUnit.MILLISECONDS)
        return try { BatchPipeline.run(app,targets,emptyMap(),true,false,true,false,targets.toSet(),
            ReapplySource.APP_OPEN,{true},false,{},ids.associateBy{it.packageName},BatchHelpers{it(port)},reconnectRetry=allowed) } finally { timer.shutdownNow() }
    }
    private fun original(single:Boolean){
        val port=Port()
        if(single)port.during="immediate"
        val result=run(port,single)
        val last=result.results.last()
        println("controlled single=$single reads="+port.reads+" writes="+port.writes.size+" success="+result.results.count{it.success}+" state="+last.entry?.state)
        assertEquals(TargetState.FAILED_SAFE,last.entry?.state)
        assertTrue(last.entry!!.retryHide)
        assertEquals(1,port.writes.count{it==names.last()})
        assertEquals(SENSITIVITY_BIT,port.state.getValue(names.last()).bit)
    }
    @Test fun ordinarySingle()=original(true)
    @Test fun ordinaryWindow()=original(false)
    private fun returnsOnce(single:Boolean) {
        val port=Port()
        if(single)port.during="immediate"
        val result=run(port,single){true}
        val expected=if(single)names.takeLast(1) else names
        println("reconnect single=$single reads="+port.reads+" writes="+port.writes.size+" success="+result.results.count{it.success})
        assertTrue(result.error,result.cleanAutomaticHide())
        assertEquals(expected, result.results.map{it.packageName})
        assertEquals(expected.size,result.confirmedWrites)
        assertEquals(expected+names.last(),port.writes)
        assertTrue(expected.all{port.state.getValue(it).bit==0})
        val rows=ReapplyHistoryStore(app).entries()
        assertEquals(expected.size,rows.size)
        assertTrue(rows.all{it.success && it.rewrote && it.source==ReapplySource.APP_OPEN})
        assertTrue(store.entries().filter{it.identity.packageName in expected}.all{
            it.state==TargetState.APPLIED && it.settlingVerified && it.originalBit==SENSITIVITY_BIT && !it.retryHide
        })
    }
    @Test fun oneAppReturnsDuringFirstHalfSecond()=returnsOnce(true)
    @Test fun otherVerifiedTargetIsNotRewritten()=returnsOnce(false)
    @Test fun secondReversionStopsWithoutThirdWrite(){
        val port=Port().apply{repeats=2}
        val result=run(port,true){true}
        assertEquals(2,port.writes.size)
        assertFalse(result.cleanAutomaticHide())
        assertTrue(result.results.single().entry!!.retryHide)
        assertFalse(ReapplyHistoryStore(app).entries().single().success)
    }
    @Test fun lostVisitDoesNotReapply(){
        val port=Port()
        val result=run(port,true){false}
        assertEquals(1,port.writes.size)
        assertFalse(result.cleanAutomaticHide())
        assertTrue(result.results.single().entry!!.retryHide)
    }
}
