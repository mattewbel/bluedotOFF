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

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class JournalStoreTest {
    private val context get()=RuntimeEnvironment.getApplication()
    private val file get()=File(context.noBackupFilesDir,"original-bit-journal.json")
    private val entry=Entry(Identity("test.location",0,10792,listOf("cert"),1,1,1),"Test",256,true,TargetState.PENDING_HIDE,2,"fp","boot",false)
    @Before fun clean(){JournalTestFiles.clear(context)}
    private val settled get()=entry.copy(state=TargetState.APPLIED,changedByUs=true,settlingVerified=true,invariantDigest="ok")
    @Test fun unchangedSettledHomeReadsPublishNothingButNormalCommitsStillPublish(){
        var writes=0
        val store=JournalStore(context,object:JournalFileIo(){
            override fun publish(file:File,bytes:ByteArray){writes++;super.publish(file,bytes)}
        })
        val rows=(1..216).map{settled.copy(identity=entry.identity.copy(packageName="demo.app$it",uid=11000+it))}
        rows.forEach{assertTrue(store.commit(it))}
        val before=file.readBytes()
        writes=0
        var reads=0
        assertTrue(store.reconcileHome{reads++;it.copy()})
        assertEquals(216,reads);assertEquals(0,writes);assertArrayEquals(before,file.readBytes())
        assertTrue(store.reconcileHome{if(it==rows.first())it.copy(label="changed") else it})
        assertEquals(3,writes);assertEquals("changed",store.entries().first().label)
        writes=0;assertTrue(store.transform{it});assertEquals(3,writes)
    }
    @Test fun homeReadAlwaysRepairsAndHonoursManagementAndPendingGuards(){
        val store=JournalStore(context)
        assertTrue(store.commit(settled))
        val original=file.readBytes()
        file.writeText("broken")
        assertTrue(store.reconcileHome{it});assertArrayEquals(original,file.readBytes())
        assertFalse(store.reconcileHome{it.copy(managementExcluded=true)})
        assertEquals(listOf(settled),store.entries())
        assertTrue(store.commit(entry))
        val pending=file.readBytes()
        assertTrue(store.reconcileHome{it});assertFalse(pending.contentEquals(file.readBytes()))
    }
    /** The store reuses its last parsed list; a changed file stamp must force a real parse that yields the same entries. */
    /** Same size and timestamp damage must be detected and repaired from the latest verified replica, not served from cache. */
    @Test fun corruptionWithTheSameStampIsNotServedFromCache(){
        val store=JournalStore(context);assertTrue(store.commit(entry));store.entries()
        val text=file.readText();val stamp=file.lastModified()
        val i=text.indexOf("\"checksum\":\"")+12;val flipped=text.substring(0,i)+(if(text[i]=='a')'b' else 'a')+text.substring(i+1)
        file.writeText(flipped);file.setLastModified(stamp);assertEquals(text.length,file.readText().length)
        assertEquals(listOf(entry),JournalStore(context).entries());assertEquals(text,file.readText())
        assertTrue(context.noBackupFilesDir.listFiles()!!.any{it.name.contains(".evidence-")&&it.readText()==flipped})
    }
    /** An unfinished "표시 켜기" must still read as one after the app restarts (value before OFF, state PENDING_SHOW). */
    @Test fun pendingShowSurvivesARestart(){
        val show=entry.copy(originalBit=0,state=TargetState.PENDING_SHOW)
        assertTrue(JournalStore(context).commit(show))
        // Loss of the main file forces a validated replica read and complete-record recovery.
        JournalTestFiles.forceReplicaRead(context)
        val reread=JournalStore(context).entries()
        assertEquals(TargetState.PENDING_SHOW,reread.single().state);assertEquals(0,reread.single().originalBit);assertTrue(reread.single().enabled)
    }
    @Test fun cachedEntriesMatchAFreshParseOfTheStoredBytes(){
        val member=Identity("test.peer",0,10792,listOf("cert"),1,1,1)
        val rich=listOf(entry.copy(error="오류",invariantDigest="b".repeat(64),settlingVerified=true,sharedUserId="test.shared"),
            entry.copy(identity=member,groupIdentities=listOf(entry.identity,member).sortedBy{it.packageName},state=TargetState.APPLIED))
        val store=JournalStore(context);rich.forEach{assertTrue(store.commit(it))}
        val cached=store.entries()
        assertTrue(file.setLastModified(file.lastModified()-5000))
        assertEquals(cached,JournalStore(context).entries())
    }
    @Test fun reusedEntryTextKeepsThePayloadInStandardJsonArrayForm(){
        val store=JournalStore(context);(0..4).forEach{n->assertTrue(store.commit(entry.copy(identity=entry.identity.copy(packageName="test.app$n"))))}
        assertTrue(store.commit(entry.copy(identity=entry.identity.copy(packageName="test.app2"),state=TargetState.APPLIED)))
        val payload=org.json.JSONObject(file.readText()).getString("payload")
        assertEquals(org.json.JSONArray(payload).toString(),payload);assertEquals(5,JournalStore(context).entries().size)
    }
    @Test fun durableRoundTripAcrossNewStoreInstance(){assertTrue(JournalStore(context).commit(entry));assertEquals(listOf(entry),JournalStore(context).entries())}
    @Test fun oldManualHoldLearnsOneRevisionWithoutLosingItsRestoreEvidence() {
        val store=JournalStore(context)
        val record=entry.copy(state=TargetState.FAILED_SAFE,error="manual",invariantDigest="original")
        assertTrue(Legacy103JournalStore(context).commit(record))
        val root=org.json.JSONObject(file.readText())
        val rows=org.json.JSONArray(root.getString("payload"))
        rows.getJSONObject(0).remove("holdUpdateKnown")
        val payload=rows.toString()
        file.writeText(root.put("payload",payload).put("checksum",BinderBackend.digest(payload.toByteArray())).toString())
        val old=store.entries().single()
        assertTrue(old.manualHold)
        assertFalse(old.holdUpdateKnown)
        assertEquals(old,Reconcile.observedUpdate(old,null))
        val latest=old.identity.copy(versionCode=4,lastUpdateTime=100)
        assertEquals(old,Reconcile.observedUpdate(old,latest.copy(firstInstallTime=200)))
        assertTrue(store.transform { Reconcile.observedUpdate(it,latest) })
        JournalTestFiles.forceReplicaRead(context) // Recover from the verified replica, bypassing the current file cache.
        val held=store.entries().single()
        assertEquals(record.copy(identity=latest),held)
        assertEquals(held,Reconcile.observedUpdate(held,latest))
        assertTrue(Reconcile.observedUpdate(held,latest.copy(lastUpdateTime=101)).needsReapply)
    }
    @Test fun singletonNamespaceAndReviewStatePersist(){val e=entry.copy(sharedUserId="test.shared",state=TargetState.NEEDS_REVIEW);assertTrue(JournalStore(context).commit(e));assertEquals(e,JournalStore(context).entries().single())}
    @Test fun test4JournalWithoutNamespaceRetainsOriginalAndIdentity(){Legacy103JournalStore(context).commit(entry);val root=org.json.JSONObject(file.readText());val payload=org.json.JSONArray(root.getString("payload"));payload.getJSONObject(0).remove("sharedUserId");val text=payload.toString();file.writeText(root.put("payload",text).put("checksum",BinderBackend.digest(text.toByteArray())).toString());assertEquals(entry,JournalStore(context).entries().single())}
    @Test fun metadataSnapshotIsNotAStoredRestoreValue(){JournalStore(context).commit(entry);assertTrue(file.readText().contains("originalBit"));assertFalse(file.readText().contains("fineFlags"));assertFalse(file.readText().contains("coarseFlags"))}
    @Test fun corruptedJournalNeverLooksLikeEmptyFreshRegistration(){JournalStore(context).commit(entry);file.writeText("{\"schema\":1,\"payload\":\"[]\",\"checksum\":\"invalid\"}");File(file.path+".mirror").delete();try{JournalStore(context).entries();fail("Corruption must stop writes")}catch(_:Exception){};assertFalse(JournalStore(context).commit(entry))}
    @Test fun bootMarkerIsDurableWithoutNotificationPermission(){JournalStore(context).commit(entry.copy(state=TargetState.APPLIED));assertTrue(JournalStore(context).transform(Reconcile::boot));assertEquals(TargetState.NEEDS_REAPPLY_BOOT,JournalStore(context).entries().single().state);ReapplyNotification.show(context,null);assertEquals(256,JournalStore(context).entries().single().originalBit)}
    @Test fun updateMarkerPreservesOriginalInstallIdentity(){JournalStore(context).commit(entry);JournalStore(context).transform(Reconcile::update);val result=JournalStore(context).entries().single();assertEquals(entry.identity,result.identity);assertEquals(256,result.originalBit)}
    @Test fun repeatedCommitsPublishTheLatestVerifiedState(){val store=JournalStore(context);listOf(TargetState.PENDING_HIDE,TargetState.APPLIED,TargetState.PENDING_RESTORE,TargetState.NOT_APPLIED).forEach{state->assertTrue(store.commit(entry.copy(state=state)));assertEquals(state,JournalStore(context).entries().single().state)}}
    @Test fun interruptedTemporaryFileCannotReplacePublishedJournal(){JournalStore(context).commit(entry);File(file.path+".new").writeText("incomplete");assertEquals(listOf(entry),JournalStore(context).entries())}
    @Test fun verificationDigestRoundTripsWithoutStoredFullFlags(){val e=entry.copy(invariantDigest="a".repeat(64));assertTrue(JournalStore(context).commit(e));assertEquals(e,JournalStore(context).entries().single());assertFalse(file.readText().contains("coarseFlags"))}
    /** The automatic re-hide mark (owner 2026-10-31) survives a restart and moves the app to the reapply list. */
    @Test fun theRetryMarkIsStoredAndListedForReapply(){
        val marked=entry.copy(state=TargetState.FAILED_SAFE,retryHide=true)
        assertTrue(JournalStore(context).commit(marked))
        val read=JournalStore(context).entries().single()
        assertTrue(read.retryHide)
        assertEquals(listOf(read),UiModel(entries=listOf(read)).reapplyEntries)
        assertTrue(UiModel(entries=listOf(read.copy(retryHide=false))).reapplyEntries.isEmpty())
    }
    @Test fun restoreIntentSurvivesReloadAndExcludesOpenAndRestartAutomaticTargets(){
        val requested=entry.copy(state=TargetState.NEEDS_REAPPLY_UPDATE,restoreRequested=true,retryHide=false)
        assertTrue(JournalStore(context).commit(requested));JournalTestFiles.forceReplicaRead(context)
        val read=JournalStore(context).entries().single()
        assertEquals(requested,read)
        assertFalse(WatchPolicy.eligible(read))
        assertTrue(UiModel(entries=listOf(read)).reapplyTargetPackages.isEmpty())
        assertEquals(1,UiModel(entries=listOf(read)).otherCheckCount)
    }

    @Test fun exactHashAndEscapedPayloadSurviveProtectedWritesAndColdRead(){
        for(bytes in listOf(byteArrayOf(),ByteArray(256){it.toByte()},"복원".toByteArray())){
            val expected=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
            assertEquals(expected,BinderBackend.digest(bytes))
        }
        val store=JournalStore(context)
        assertTrue(store.commit(entry))
        val updated=entry.copy(label="지도 \"앱\" / \\ \n🌙",error="\t<테스트>",restoreRequested=true)
        assertTrue(store.commit(updated))
        val raw=file.readBytes()
        val doc=org.json.JSONObject(String(raw))
        assertEquals(3,doc.getInt("schema"))
        assertEquals(2L,doc.getLong("generation"))
        assertEquals(BinderBackend.digest(doc.getString("payload").toByteArray()),doc.getString("checksum"))
        assertArrayEquals(raw,File(file.path+".mirror").readBytes())
        assertEquals(BinderBackend.digest(raw),org.json.JSONObject(org.json.JSONObject(File(file.path+".fence").readText()).getString("payload")).getString("snapshot"))
        JournalTestFiles.forceReplicaRead(context)
        assertEquals(listOf(updated),JournalStore(context).entries())
    }
}
