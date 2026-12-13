package app.bluedotoff

import android.app.Application
import app.bluedotoff.core.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class JournalRecoveryTest {
    private val c get()=RuntimeEnvironment.getApplication()
    private val base get()=File(c.noBackupFilesDir,"original-bit-journal.json")
    private val mirror get()=File(base.path+".mirror")
    private val fence get()=File(base.path+".fence")
    private fun record(original:Int=256)=Entry(Identity("test.recovery",0,10300,listOf("cert"),100,2,200),"Test",original,true,
        TargetState.FAILED_ROLLBACK,300,"old-firmware","count:1",true,error="retained failure",invariantDigest="a".repeat(64),restoreRequested=true)
    @Before fun clear(){JournalTestFiles.clear(c)}
    private fun freshCache(){
        @Suppress("UNCHECKED_CAST")
        (JournalFiles::class.java.getDeclaredField("trusted").apply{isAccessible=true}.get(null) as MutableMap<Any,Any>).clear()
    }
    private fun rejects(){assertThrows(IllegalStateException::class.java){JournalStore(c).entries()};assertFalse(JournalStore(c).commit(record()))}

    @Test fun singleFileLossOrDamageRecoversCompleteLatestIntentForBothOriginalBits(){
        for(original in listOf(0,256))for(slot in listOf("base","mirror"))for(damage in listOf("missing","corrupt")){
            clear();val store=JournalStore(c);val e=record(original);assertTrue(store.commit(e))
            assertTrue(store.changeManagement(listOf(e),true));val expected=store.entries().single()
            val bytes=base.readBytes();val target=if(slot=="base")base else mirror
            if(damage=="missing")assertTrue(target.delete())else target.writeText("truncated")
            freshCache();assertEquals(listOf(expected),JournalStore(c).entries())
            assertArrayEquals(bytes,base.readBytes());assertArrayEquals(bytes,mirror.readBytes())
            assertTrue(expected.managementExcluded);assertTrue(expected.restoreRequested);assertEquals(TargetState.FAILED_ROLLBACK,expected.state)
            assertTrue(UiModel(entries=listOf(expected)).reapplyTargetPackages.isEmpty())
        }
    }
    @Test fun staleValidSnapshotNeverReplacesNewerRestoreOrExclusionIntent(){
        val store=JournalStore(c);val e=record().copy(restoreRequested=false)
        assertTrue(store.commit(e));val old=base.readBytes()
        assertTrue(store.changeManagement(listOf(e),true));val latest=store.entries().single()
        val newFence=fence.readBytes();assertTrue(base.delete());mirror.writeBytes(old)
        rejects();assertArrayEquals(newFence,fence.readBytes());assertArrayEquals(old,mirror.readBytes())
        assertTrue(latest.managementExcluded)
    }
    @Test fun missingOrCorruptAuthorityCannotBeReconstructedFromHealthyCopies(){
        for(kind in listOf("missing","corrupt")){
            clear();assertTrue(JournalStore(c).commit(record()));val saved=base.readBytes()
            if(kind=="missing")assertTrue(fence.delete())else fence.writeText("bad fence")
            freshCache();rejects();assertArrayEquals(saved,base.readBytes());assertArrayEquals(saved,mirror.readBytes())
        }
    }
    @Test fun missingMainAndMirrorWithAuthorityIsNeverFreshRegistration(){
        assertTrue(JournalStore(c).commit(record()));assertTrue(base.delete());assertTrue(mirror.delete());rejects()
    }
    @Test fun fullyAbsentLocalHistoryDoesNotInventAnyRegisteredApp(){assertTrue(JournalStore(c).entries().isEmpty())}
    @Test fun unreadableDirectoryOrFileIsNeverTreatedAsMissingHistory(){
        for(kind in listOf("list","read")){
            clear()
            val blocked=object:JournalFileIo(){
                override fun list(directory:File):Array<File>{if(kind=="list")throw IOException("unreadable directory");return super.list(directory)}
                override fun read(file:File):ByteArray?{if(kind=="read")throw IOException("unreadable file");return super.read(file)}
            }
            val store=JournalStore(c,blocked)
            assertThrows(IllegalStateException::class.java){store.entries()};assertFalse(store.commit(record()))
            assertFalse(base.exists());assertFalse(fence.exists());assertFalse(mirror.exists())
        }
        val directory=File(base.parentFile,"directory-probe");assertTrue(directory.mkdir())
        try{assertThrows(IOException::class.java){JournalFileIo().read(directory)}}finally{assertTrue(directory.delete())}
    }
    @Test fun genuinelyAbsentDirectoryCanCreateItsFirstJournalButNonDirectoryCannot(){
        val dir=File(c.cacheDir,"journal-first-"+java.util.UUID.randomUUID())
        val context=object:android.content.ContextWrapper(c){override fun getNoBackupFilesDir()=dir}
        assertFalse(dir.exists());assertTrue(JournalStore(context).entries().isEmpty())
        try{assertTrue(JournalStore(context).commit(record(0)));assertEquals(listOf(record(0)),JournalStore(context).entries())}
        finally{dir.listFiles().orEmpty().forEach{assertTrue(it.delete())};assertTrue(dir.delete())}
        dir.writeText("not a directory")
        try{assertThrows(IOException::class.java){JournalFileIo().list(dir)}}finally{assertTrue(dir.delete())}
    }

    private class CutIo(private val ordinal:Int,private val after:Boolean):JournalFileIo(){
        var n=0
        override fun publish(file:File,bytes:ByteArray){
            if(!file.name.contains(".evidence-")){n++;if(n==ordinal&&!after)throw IOException("cut before publish")}
            super.publish(file,bytes)
            if(n==ordinal&&after)throw IOException("cut after publish")
        }
    }
    @Test fun eachDurableCommitBoundaryRecoversOnlyTheFenceSelectedGeneration(){
        for(n in 1..3)for(after in listOf(false,true)){
            clear();val old=record().copy(restoreRequested=false);assertTrue(JournalStore(c).commit(old))
            val next=old.copy(restoreRequested=true,error="new explicit request")
            val cut=CutIo(n,after);assertFalse(JournalStore(c,cut).commit(next))
            freshCache();val expected=if(n>2||n==2&&after)next else old
            assertEquals("boundary $n after=$after",listOf(expected),JournalStore(c).entries())
            assertArrayEquals(base.readBytes(),mirror.readBytes())
        }
    }
    @Test fun firstMigrationAfterDurableBootstrapRetainsTheExactLegacyOriginal(){
        for(n in 1..4)for(after in listOf(false,true)){
            clear();val old=record(0);assertTrue(Legacy103JournalStore(c).commit(old))
            val cut=CutIo(n,after)
            assertThrows(IllegalStateException::class.java){JournalStore(c,cut).entries()}
            freshCache();assertEquals("migration $n after=$after",listOf(old),JournalStore(c).entries())
            assertEquals(3,JSONObject(base.readText()).getInt("schema"))
        }
    }
    @Test fun failedFenceSyncMustBeStabilizedBeforeOldMirrorIsOverwritten(){
        val old=record().copy(restoreRequested=false);assertTrue(JournalStore(c).commit(old))
        val next=old.copy(restoreRequested=true)
        val cut=CutIo(2,true);assertFalse(JournalStore(c,cut).commit(next))
        val oldMirror=mirror.readBytes();val events=mutableListOf<String>()
        val denied=object:JournalFileIo(){
            override fun stabilize(file:File,bytes:ByteArray){events+="sync:"+file.name;if(file==fence)throw IOException("directory sync failed");super.stabilize(file,bytes)}
            override fun publish(file:File,bytes:ByteArray){events+="publish:"+file.name;super.publish(file,bytes)}
        }
        assertThrows(IllegalStateException::class.java){JournalStore(c,denied).entries()}
        assertArrayEquals(oldMirror,mirror.readBytes());assertFalse(events.any{it.startsWith("publish:")})
        assertEquals(listOf(next),JournalStore(c).entries())
    }
    @Test fun actualOld103And99CannotReadOrWriteTheNewProtectedFormat(){
        assertTrue(JournalStore(c).commit(record()));val bytes=base.readBytes()
        val old103=Legacy103JournalStore(c);val old99=Legacy99JournalStore(c)
        assertThrows(IllegalStateException::class.java){old103.entries()};assertFalse(old103.commit(record()));assertFalse(old103.transform{it.copy(error="old")})
        assertThrows(IllegalStateException::class.java){old99.entries()};assertFalse(old99.commit(record()));assertFalse(old99.transform{it.copy(error="old")})
        assertArrayEquals(bytes,base.readBytes())
    }
    @Test fun interruptedBootstrapTempMayResumeOnlyFromTheUnchangedVerifiedLegacyFile(){
        val old=record(0);assertTrue(Legacy103JournalStore(c).commit(old))
        val cut=object:JournalFileIo(){override fun publish(file:File,bytes:ByteArray){
            if(file==fence){File(file.path+".new").writeBytes(bytes);throw IOException("before initial rename")}
            super.publish(file,bytes)
        }}
        assertThrows(IllegalStateException::class.java){JournalStore(c,cut).entries()}
        assertFalse(fence.exists());assertEquals(1,JSONObject(base.readText()).getInt("schema"))
        assertEquals(listOf(old),JournalStore(c).entries())
        assertEquals(3,JSONObject(base.readText()).getInt("schema"))
    }
    @Test fun standaloneBootstrapTempCannotInventLostOriginalsOrPermanentlyBlockFirstRegistration(){
        val cut=object:JournalFileIo(){override fun publish(file:File,bytes:ByteArray){
            if(file==fence){File(file.path+".new").writeBytes(bytes);throw IOException("before initial rename")}
            super.publish(file,bytes)
        }}
        assertFalse(JournalStore(c,cut).commit(record()));assertFalse(base.exists())
        assertTrue(JournalStore(c).entries().isEmpty())
        assertTrue(JournalStore(c).commit(record(0)));assertEquals(listOf(record(0)),JournalStore(c).entries())
    }
    @Test fun partialBootstrapTempsNeverReplaceLegacyOriginalsOrBlockAnUncommittedFirstRegistration(){
        for(temp in listOf("", "{\"format\":", "not-json"))for(legacy in listOf(false,true)){
            clear();val old=record(0)
            if(legacy)assertTrue(Legacy103JournalStore(c).commit(old))
            File(fence.path+".new").writeText(temp)
            File(base.path+".new").writeText("uncommitted")
            assertEquals(if(legacy)listOf(old)else emptyList<Entry>(),JournalStore(c).entries())
            if(!legacy){assertTrue(JournalStore(c).commit(old));assertEquals(listOf(old),JournalStore(c).entries())}
        }
    }
    @Test fun validLegacyRecordBesideProtectedAuthorityIsAConflictNotCorruption(){
        for(slot in listOf(base,mirror)){
            clear();val old=record(0);assertTrue(Legacy103JournalStore(c).commit(old));val legacy=base.readBytes()
            assertEquals(listOf(old),JournalStore(c).entries());val savedFence=fence.readBytes()
            slot.writeBytes(legacy);rejects()
            assertArrayEquals(legacy,slot.readBytes());assertArrayEquals(savedFence,fence.readBytes())
        }
    }
    @Test fun validSameGenerationConflictIsPreservedAndDoesNotUseTheByteCache(){
        assertTrue(JournalStore(c).commit(record()));JournalStore(c).entries()
        val o=JSONObject(base.readText());val rows=org.json.JSONArray(o.getString("payload"))
        rows.getJSONObject(0).put("originalBit",0)
        val payload=rows.toString();val checksum=BinderBackend.digest(payload.toByteArray())
        o.put("payload",payload).put("checksum",checksum)
        o.put("integrity",BinderBackend.digest(listOf(o.getString("lineage"),o.getLong("generation"),o.getString("installation"),checksum).joinToString("\n").toByteArray()))
        base.writeText(o.toString());val changed=base.readBytes();rejects();assertArrayEquals(changed,base.readBytes())
    }
    @Test fun aSharedGroupIsRecoveredAsOneCompleteSnapshot(){
        val a=record(0);val b=record(256).copy(identity=a.identity.copy(packageName="test.recovery.peer"))
        val ids=listOf(a.identity,b.identity).sortedBy{it.packageName}
        val group=listOf(a,b).map{it.copy(groupIdentities=ids,sharedUserId="test.shared")}
        assertTrue(JournalStore(c).commitGroup(group));assertTrue(base.delete());freshCache()
        assertEquals(group.toSet(),JournalStore(c).entries().toSet());assertArrayEquals(base.readBytes(),mirror.readBytes())
    }
    @Test fun concurrentReadersAndTransformsNeverLoseOriginalOrRestoreIntent(){
        val e=record();assertTrue(JournalStore(c).commit(e));val pool=Executors.newFixedThreadPool(4)
        try{
            val work=(1..24).map{n->pool.submit{
                val store=JournalStore(c)
                if(n%3==0)assertTrue(store.transform{it.copy(lastVerifiedTime=it.lastVerifiedTime+1)})
                else{val read=store.entries().single();assertEquals(e.originalBit,read.originalBit);assertTrue(read.restoreRequested);assertEquals(e.state,read.state)}
            }}
            work.forEach{it.get(10,TimeUnit.SECONDS)}
            assertEquals(e.lastVerifiedTime+8,JournalStore(c).entries().single().lastVerifiedTime)
        }finally{pool.shutdownNow()}
    }
    @Test fun duplicateIdentityTransformIsRejectedBeforePublication(){
        val a=record();val b=a.copy(identity=a.identity.copy(packageName="test.other"))
        val store=JournalStore(c);assertTrue(store.commit(a));assertTrue(store.commit(b));val before=base.readBytes()
        assertFalse(store.transform{it.copy(identity=a.identity)});assertArrayEquals(before,base.readBytes())
        freshCache();assertEquals(setOf(a,b),JournalStore(c).entries().toSet())
    }
}
