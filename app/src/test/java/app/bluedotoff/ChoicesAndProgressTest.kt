package app.bluedotoff

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.bluedotoff.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class ChoicesAndProgressTest {
    private val c get()=ApplicationProvider.getApplicationContext<Application>()
    private val id=Identity("demo.original",0,10707,listOf("a".repeat(64)),100,1,100)
    private val snapshot=Snapshot(id,"Original",listOf(id.packageName),true,true,true,false,0x300,0x300,0,0,0,false,applicationScope=ApplicationScope.NORMAL)
    private fun entry(p:String)=Entry(id.copy(packageName=p),p,256,true,TargetState.APPLIED,200,"fw","boot",true,settlingVerified=true)

    @Test fun reminderAfterDeathBetweenRealWriteAndAcknowledgment(){
        val names=(1..100).map{"demo.app$it"}
        val before=names.map(::entry)
        assertTrue(UnfinishedWork.begin(c,names.toSet(),false))
        val after=before.mapIndexed{i,e->if(i<73)e.copy(enabled=false,state=TargetState.NOT_APPLIED) else e.copy(restoreRequested=true)}
        val remaining=UnfinishedWork.read(c,after)
        assertEquals(names.drop(73).toSet(),remaining.restore)
        assertEquals(27,remaining.size)
        assertTrue(UnfinishedWork.dismiss(c,remaining))
        assertEquals(0,UnfinishedWork.read(c,after).size)
        assertTrue(after.last().restoreRequested)
    }
    @Test fun interruptedAdditionHidesVerifiedAndRevokedRows(){
        val names=setOf("demo.a","demo.b","demo.c","demo.d")
        assertTrue(UnfinishedWork.begin(c,names,true))
        val rows=listOf(entry("demo.a"),entry("demo.b").copy(managementExcluded=true),entry("demo.c").copy(restoreRequested=true))
        assertEquals(setOf("demo.d"),UnfinishedWork.read(c,rows).add)
        assertTrue(UnfinishedWork.begin(c,setOf("demo.d"),false))
        assertTrue(UnfinishedWork.read(c,rows).add.isEmpty())
    }
    @Test fun onlyExplicitConfirmedNewInstallationIsAdmitted(){
        val fw=Firmware("samsung",37,"90000","fixture","b","m","abi")
        var current=snapshot
        var record:Entry?=null
        val writes=mutableListOf<Int>()
        val journal=object:Journal{
            override fun entries()=listOfNotNull(record)
            override fun commit(entry:Entry):Boolean{record=entry;return true}
        }
        val port=object:TargetPort{
            override fun read(packageName:String)=current
            override fun compatibleFirmware()=fw
            override fun writeFineBit(packageName:String,originalBit:Int){
                writes+=originalBit;current=current.copy(fineFlags=(current.fineFlags and 256.inv()) or originalBit)
            }
        }
        val engine=SafetyEngine(port,journal,{300},{"boot"},wait={},imported=mapOf(id.packageName to snapshot))
        for(changed in listOf(snapshot.copy(identity=id.copy(firstInstallTime=4)),snapshot.copy(identity=id.copy(signers=listOf("b".repeat(64)))),
            snapshot.copy(fineFlags=0x200),snapshot.copy(peers=listOf(id.packageName,"other")),snapshot.copy(fineGranted=false))){
            current=changed
            assertThrows(SafetyException::class.java){engine.userHide(id.packageName)}
            assertTrue(writes.isEmpty());assertNull(record)
        }
        current=snapshot
        record=entry(id.packageName).copy(restoreRequested=true)
        assertThrows(SafetyException::class.java){engine.userHide(id.packageName)}
        assertTrue(writes.isEmpty())
        record=null
        assertEquals(TargetState.APPLIED,engine.userHide(id.packageName).state)
        assertEquals(256,record?.originalBit)
        assertEquals(listOf(0),writes)
    }
    @Test fun portableListRoundTripRequiresOneCurrentPickableRowAndOneExactInstall(){
        val file=ChoiceList.encode(listOf(entry(id.packageName)))
        val items=ChoiceList.decode(file)
        val row=DiscoveredApp(id.packageName,"Fixture",id.uid,launcher=true)
        fun pick(fresh:List<Snapshot>,rows:List<DiscoveredApp> = listOf(row),journal:List<Entry> = emptyList())=
            ChoiceTransfer.eligible(items,ApplicationScope.NORMAL,journal,rows,fresh).apps
        assertEquals(listOf(snapshot),pick(listOf(snapshot)))
        assertEquals(listOf(snapshot),pick(listOf(snapshot,snapshot.copy(identity=id.copy(userId=1,uid=110707)))))
        assertTrue(pick(listOf(snapshot,snapshot)).isEmpty())
        assertTrue(pick(listOf(snapshot),listOf(row,row)).isEmpty())
        assertTrue(pick(listOf(snapshot),listOf(row.copy(authoritative=false))).isEmpty())
        assertTrue(pick(listOf(snapshot),journal=listOf(entry(id.packageName).copy(managementExcluded=true))).isEmpty())
        assertTrue(pick(listOf(snapshot.copy(fineFlags=0x200))).isEmpty())
        assertTrue(pick(listOf(snapshot.copy(applicationScope=ApplicationScope.ALL))).isEmpty())
    }

    @Test fun readAtMostLimitAndRejectFileScheme(){
        val file=ByteArray(ChoiceList.MAX_BYTES)
        assertArrayEquals(file,ChoiceTransfer.bounded(file.inputStream()))
        assertThrows(IllegalArgumentException::class.java){ChoiceTransfer.bounded((file+file).inputStream())}
        val uri=android.net.Uri.parse("file:///not-a-document")
        assertThrows(IllegalArgumentException::class.java){ChoiceTransfer.read(c,uri)}
        assertThrows(IllegalArgumentException::class.java){ChoiceTransfer.write(c,uri,file)}
    }
    @Test fun lastObservationNeverMistakesAppOpenOrReadOnlyForBackground(){
        val row=ReapplyHistoryItem("a","demo.a","A",900,true,ReapplySource.APP_OPEN,true)
        val check=row.copy(id="b",at=910,source=ReapplySource.BACKGROUND,rewrote=false)
        assertEquals(row,HistoryInsights.last(listOf(check,row,row.copy(id="c",at=1050)),"demo.a",1000))
        assertEquals("앱을 열면서 다시 숨겼어요.",HistoryInsights.message(row))
        assertEquals(check,HistoryInsights.last(listOf(check,row.copy(success=false)),"demo.a",1000))
        assertEquals("마지막 확인을 마쳤어요.",HistoryInsights.message(check))
        val m=UiModel(entries=listOf(entry("demo.a")),backgroundWatch=true,watchRunning=true,wifiConnected=false)
        assertEquals("감시가 연결되어 있어요.",HistoryInsights.watch(m))
        assertFalse(HistoryInsights.watch(m.copy(watchRunning=false,shizuku=true)).contains("Wi-Fi"))
        assertTrue(HistoryInsights.showWatch(m,"demo.a"))
        assertFalse(HistoryInsights.showWatch(m.copy(entries=listOf(entry("demo.a").copy(restoreRequested=true))),"demo.a"))
        assertFalse(HistoryInsights.showWatch(m.copy(entries=listOf(entry("demo.a").copy(managementExcluded=true))),"demo.a"))
        assertFalse(HistoryInsights.status(m.copy(journalProblem=true),"demo.a").contains("숨겨져"))
        assertTrue(HistoryInsights.status(m.copy(entries=listOf(entry("demo.a").copy(restoreRequested=true))),"demo.a").contains("복원"))
    }

    @Test fun pickerRecreationOnlyRebuildsIdenticalBytes(){
        val rows=listOf(entry(id.packageName))
        val file=ChoiceList.encode(rows)
        val digest=BinderBackend.digest(file)
        assertArrayEquals(file,ChoiceTransfer.exportBytes(digest,null){rows})
        assertThrows(IllegalArgumentException::class.java) {
            ChoiceTransfer.exportBytes(digest,null){rows+entry("demo.extra")}
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChoiceTransfer.exportBytes("",file){rows}
        }
    }
    @Test fun remindersDoNotReturnWhenACompletedAppIsLaterRestoredOrReinstalled(){
        val rows=listOf(entry("demo.a"),entry("demo.b").copy(enabled=false),entry("demo.c").copy(state=TargetState.MISSING_TARGET))
        assertTrue(UnfinishedWork.begin(c,rows.map{it.identity.packageName}.toSet(),true))
        assertEquals(0,UnfinishedWork.read(c,rows).size)
        assertEquals(0,UnfinishedWork.read(c,emptyList()).size)
        assertTrue(UnfinishedWork.begin(c,setOf("demo.a"),false))
        assertEquals(0,UnfinishedWork.read(c,listOf(rows.first().copy(enabled=false))).size)
        assertEquals(0,UnfinishedWork.read(c,rows).size)
    }
}
