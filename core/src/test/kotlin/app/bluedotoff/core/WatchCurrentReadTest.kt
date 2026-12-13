package app.bluedotoff.core

import org.junit.Assert.*
import org.junit.Test

class WatchCurrentReadTest {
    private val firmware=Firmware("samsung",37,"90000","fixture-fingerprint","fixture-build","model","verified")
    private val identity=Identity("test.watch.read",0,10456,listOf("signer"),10,1,20)
    private fun snapshot(id:Identity=identity,flags:Int=0x300,peers:List<String> = listOf(id.packageName),
        shared:String?=null)=Snapshot(id,id.packageName,peers,true,true,true,false,flags,0x300,0,4,4,false,
        sharedUserId=shared,peersAuthoritative=true,singletonVerified=shared!=null)
    private fun entry(s:Snapshot=snapshot(),state:TargetState=TargetState.NEEDS_REAPPLY_UPDATE,
        group:List<Identity> = emptyList())=Entry(s.identity,s.label,SENSITIVITY_BIT,true,state,100,
        firmware.key,"boot",true,invariantDigest=s.invariantDigest(),settlingVerified=true,
        sharedUserId=s.sharedUserId,groupIdentities=group)

    private class MemoryJournal(initial:List<Entry>):Journal {
        var rows=initial
        override fun entries()=rows.toList()
        override fun commit(entry:Entry):Boolean { rows=rows.filterNot{it.identity.packageName==entry.identity.packageName}+entry;return true }
        override fun commitGroup(entries:List<Entry>):Boolean {
            val names=entries.map{it.identity.packageName}.toSet()
            rows=rows.filterNot{it.identity.packageName in names}+entries
            return true
        }
    }

    private open inner class FakePort(initial:Map<String,Snapshot>):TargetPort {
        val states=initial.toMutableMap()
        val reads=mutableListOf<String>()
        val writes=mutableListOf<Pair<String,Int>>()
        var readError:((String)->Exception?)?=null
        var writeError:((String,Int)->Exception?)?=null
        override fun compatibleFirmware()=firmware
        override fun read(packageName:String):Snapshot {
            reads+=packageName
            readError?.invoke(packageName)?.let{throw it}
            return checkNotNull(states[packageName])
        }
        override fun writeFineBit(packageName:String,originalBit:Int) {
            writes+=packageName to originalBit
            writeError?.invoke(packageName,originalBit)?.let{throw it}
            val current=checkNotNull(states[packageName])
            states[packageName]=current.copy(fineFlags=(current.fineFlags and SENSITIVITY_BIT.inv()) or originalBit)
        }
    }

    @Test fun transientInitialReadDefersWithoutChangingRecordAndNextSessionAppliesIt() {
        val saved=entry()
        val journal=MemoryJournal(listOf(saved))
        val port=FakePort(mapOf(identity.packageName to snapshot(identity.copy(versionCode=2,lastUpdateTime=30))))
        port.readError={CurrentStateUnavailableException("temporary getter failure")}
        var deferred=0
        val firstResults=mutableListOf<BatchResult>()

        WatchEngine(port,journal,{200},{"boot"},wait={},onReadUnavailable={unit,error->
            deferred++;assertEquals(listOf(saved),unit);assertTrue(error is CurrentStateUnavailableException);true
        }).reapply(setOf(identity.packageName),{true},{},firstResults::add)

        assertEquals(1,deferred)
        assertEquals(saved,journal.entries().single())
        assertTrue(port.writes.isEmpty())
        assertTrue(firstResults.isEmpty())

        port.readError=null
        val nextResults=mutableListOf<BatchResult>()
        WatchEngine(port,journal,{300},{"boot"},wait={}).reapply(setOf(identity.packageName),{true},{},nextResults::add)

        assertEquals(listOf(identity.packageName to 0),port.writes)
        assertEquals(TargetState.APPLIED,journal.entries().single().state)
        assertEquals(1,nextResults.size)
        assertTrue(nextResults.single().success)
    }

    @Test fun ordinaryInitialReadFailureUsesTheExistingFailureResult() {
        val saved=entry()
        val journal=MemoryJournal(listOf(saved))
        val port=FakePort(mapOf(identity.packageName to snapshot()))
        port.readError={IllegalStateException("confirmed ordinary failure")}
        var deferred=0
        val results=mutableListOf<BatchResult>()

        WatchEngine(port,journal,{200},{"boot"},wait={},onReadUnavailable={_,_->deferred++;false})
            .reapply(setOf(identity.packageName),{true},{},results::add)

        assertEquals(1,deferred)
        assertEquals(saved,journal.entries().single())
        assertTrue(port.writes.isEmpty())
        assertEquals(1,results.size)
        assertFalse(results.single().success)
        assertEquals("confirmed ordinary failure",results.single().error)
    }

    @Test fun typedSetterAndSettlingFailuresUseRollbackWithoutCallingReadDeferral() {
        for(failAt in listOf("setter","settling")) {
            val saved=entry()
            val journal=MemoryJournal(listOf(saved))
            val port=FakePort(mapOf(identity.packageName to snapshot()))
            var thrown=false
            var setterAttempted=false
            port.writeError={_,_->
                setterAttempted=true
                if(failAt=="setter"&&!thrown){thrown=true;CurrentStateUnavailableException("setter phase")}
                else null
            }
            port.readError={pkg->
                if(failAt=="settling"&&setterAttempted&&!thrown){thrown=true;CurrentStateUnavailableException("settling phase")}
                else null
            }
            var deferred=0
            val results=mutableListOf<BatchResult>()

            WatchEngine(port,journal,{200},{"boot"},wait={},onReadUnavailable={_,_->deferred++;true})
                .reapply(setOf(identity.packageName),{true},{},results::add)

            assertTrue("$failAt exception injected",thrown)
            assertEquals("$failAt failure is not an initial getter defer",0,deferred)
            assertEquals(SENSITIVITY_BIT,journal.entries().single().originalBit)
            assertEquals(TargetState.FAILED_SAFE,journal.entries().single().state)
            assertEquals(SENSITIVITY_BIT,port.states.getValue(identity.packageName).bit)
            assertEquals(1,results.size)
            assertFalse(results.single().success)
        }
    }

    @Test fun oneTransientReadFailureDefersTheWholeSharedUnitWithoutPartialWrites() {
        val names=listOf("test.watch.group.a","test.watch.group.b").sorted()
        val ids=names.mapIndexed{i,name->Identity(name,0,10600+i,listOf("shared-signer"),20L+i,1,40L+i)}
        val snapshots=ids.associate { id->id.packageName to snapshot(id,peers=names,shared="watch.shared") }
        val rows=ids.map{entry(snapshots.getValue(it.packageName),group=ids)}
        val journal=MemoryJournal(rows)
        val port=FakePort(snapshots)
        port.readError={pkg->if(pkg==names.last())CurrentStateUnavailableException("one shared member unavailable") else null}
        var deferred=0
        var deferredUnit:List<Entry> = emptyList()
        val results=mutableListOf<BatchResult>()

        WatchEngine(port,journal,{200},{"boot"},wait={},onReadUnavailable={unit,error->
                deferred++;deferredUnit=unit
                assertTrue(error is CurrentStateUnavailableException)
                true
            }).reapply(names.toSet(),{true},{},results::add)

        assertEquals(1,deferred)
        assertEquals(rows,deferredUnit)
        assertEquals(rows,journal.entries())
        assertTrue(port.writes.isEmpty())
        assertTrue(results.isEmpty())
    }
}
