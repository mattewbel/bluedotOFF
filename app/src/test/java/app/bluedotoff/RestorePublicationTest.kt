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
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class RestorePublicationTest {
    private val c get()=RuntimeEnvironment.getApplication()
    private fun entry(i:Int):Entry {
        val id=Identity("lab.restore$i",0,10501+i,listOf("fixture"),1700000000000L,4,1700000000010L)
        return Entry(id,"App $i",SENSITIVITY_BIT,true,TargetState.APPLIED,1,"fixture","count:1",true,
            invariantDigest="fake",settlingVerified=true)
    }
    private class ProbeIo(val failAt:Int=0,val after:Boolean=false):JournalFileIo() {
        var count=0
        var fences=0
        var bytes=0L
        var failRead=false
        override fun publish(file:File,bytes:ByteArray){
            val fail=file.name.endsWith(".fence") && ++fences==failAt
            if(fail && !after)throw IOException("fixture refused fence")
            super.publish(file,bytes)
            if(fail && after)throw IOException("fixture failed after fence")
            count++;this.bytes+=bytes.size
        }
        override fun read(file:File):ByteArray? {
            if(failRead)throw IOException("fixture read failed")
            return super.read(file)
        }
    }
    @Before fun reset(){JournalTestFiles.clear(c)}
    private fun seed(n:Int):Set<String>{
        val store=JournalStore(c)
        val rows=(1..n).map{entry(it)}
        rows.forEach{assertTrue(store.commit(it))}
        assertTrue(store.entries().all{WatchPolicy.eligible(it)})
        return rows.map{it.identity.packageName}.toSet()
    }

    @Test fun onePublicationPreservesUnselectedAndOriginals(){
        val all=seed(12)
        val before=JournalStore(c).entries()
        val io=ProbeIo(2)
        SafetyEngine.requestRestore(JournalStore(c,io),all-"lab.restore4")
        assertEquals(1,io.fences)
        assertEquals(before.map{it.copy(restoreRequested=it.identity.packageName!="lab.restore4")},JournalStore(c).entries())
    }
    @Test fun failureAtPublicationLeavesEitherAllOrNone(){
        for(after in listOf(false,true)){
            reset()
            val names=seed(3)
            val before=JournalStore(c).entries()
            runCatching{SafetyEngine.requestRestore(JournalStore(c,ProbeIo(1,after)),names)}
            assertEquals(before.map{it.copy(restoreRequested=after)},JournalStore(c).entries())
        }
    }
    @Test fun completeGroupAndSingleAreOneRequestAndStaleWritesFail(){
        val group=listOf(entry(1),entry(2)).map{it.identity.copy(uid=14001)}
        val rows=group.mapIndexed{i,id->entry(i+1).copy(identity=id,groupIdentities=group)}
        val store=JournalStore(c)
        assertTrue(store.commitGroup(rows))
        assertTrue(store.commit(entry(3)))
        assertFalse(store.requestRestores(listOf(rows.first(),entry(3))))
        val old=store.entries()
        SafetyEngine.requestRestore(store,setOf("lab.restore1","lab.restore3"))
        assertTrue(store.entries().all{it.restoreRequested})
        assertFalse(store.requestRestores(old))
    }

    @Test fun staleSingleRecordCannotOverwriteConcurrentReturn(){
        val store=JournalStore(c)
        val before=entry(1)
        assertTrue(store.commit(before))
        val newer=before.copy(state=TargetState.NEEDS_REAPPLY_POLICY)
        val changed=object:Journal by store{
            override fun entries():List<Entry>{
                val earlier=store.entries()
                assertTrue(store.commit(newer))
                return earlier
            }
        }
        assertThrows(SafetyException::class.java){
            SafetyEngine.requestRestore(changed,setOf(before.identity.packageName))
        }
        assertEquals(listOf(newer),store.entries())
        SafetyEngine.requestRestore(store,setOf(before.identity.packageName))
        assertEquals(listOf(newer.copy(restoreRequested=true)),store.entries())
    }
}
