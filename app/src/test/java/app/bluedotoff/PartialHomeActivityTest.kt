package app.bluedotoff

import android.app.Application
import android.os.Looper
import android.provider.Settings
import app.bluedotoff.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PartialHomeActivityTest {
    @Test fun sixAutomatic() = checkBatch(6)
    @Test fun oneManual() = checkBatch(1)
    @Test fun noEvidenceReplayedIntoNewVisit() = checkBatch(6,true)

    @Test fun changingScopeDropsEarlierEvidence() = checkBatch(6,scopeChange=true)

    private fun checkBatch(n:Int,leave:Boolean=false,scopeChange:Boolean=false){
        val type=MainActivity::class.java
        val controller=Robolectric.buildActivity(type).create()
        try {
            val a=controller.get()
            Settings.Global.putInt(a.contentResolver,"adb_wifi_enabled",1)
            val all=(1..216).map { i->
                val id=Identity("demo.item$i",0,11000+i,listOf("test"),12,2,35)
                Snapshot(id,"Item $i",listOf(id.packageName),true,true,true,false,0,256,0,4,4,false,singletonVerified=true)
            }
            val rows=all.map { s->Entry(s.identity,s.label,256,true,TargetState.APPLIED,42,"fw","count:1",true,
                invariantDigest=s.invariantDigest(),settlingVerified=true) }
            val pre=rows.mapIndexed { i,e->if(i<n)e.copy(state=TargetState.NEEDS_REAPPLY_POLICY) else e }
            val scopes=ScopePreferences(a)
            assertTrue(scopes.select(ApplicationScope.ALL))
            val m=UiModel(gate=Gate.READY,entries=pre,connected=true,freshPackages=all.map{it.identity.packageName}.toSet(),
                applicationScope=scopes.current,scopeResolved=scopes.resolved)
            if(scopeChange)assertTrue(scopes.select(ApplicationScope.NORMAL))
            fun read()=type.getDeclaredMethod("getModel").apply{isAccessible=true}.invoke(a) as UiModel
            val visit=type.getDeclaredField("watchVisit").apply{isAccessible=true}
            fun resume()=visit.set(a,visit.type.getDeclaredConstructor().apply{isAccessible=true}.newInstance())
            resume()
            type.getDeclaredMethod("setModel",UiModel::class.java).apply{isAccessible=true}.invoke(a,m)
            val results=rows.take(n).map { BatchResult.of(it.identity.packageName,it) }
            assertTrue(BatchRuntime.start(n,auto=n>1){
                BatchOutcome(true,results,rows,all.take(n),auto=n>1,confirmedWrites=n,attemptedCount=n)
            })
            type.getDeclaredMethod("rememberBatch").apply{isAccessible=true}.invoke(a)
            if(leave)resume()
            val until=System.nanoTime()+5_000_000_000L
            while(read().completion==null && System.nanoTime()<until){shadowOf(Looper.getMainLooper()).idle();Thread.sleep(10)}
            val after=read()
            assertNotNull(after.completion)
            assertTrue(after.connected)
            assertEquals(if(leave||scopeChange)0 else 216,after.freshPackages.size)
            assertEquals(if(leave||scopeChange)"지난번엔 모두 숨겨졌어요" else "모두 숨겨졌어요",HomeOverview(after).headline)
        } finally {controller.destroy()}
    }
}
