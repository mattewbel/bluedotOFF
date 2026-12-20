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
import java.util.concurrent.atomic.AtomicBoolean

/** Post-boot convergence using the production journal and batch preflights. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class BootFollowUpTest {
    private val c get()=RuntimeEnvironment.getApplication()
    private val firmware=Firmware("samsung",37,"90000","timeout-fingerprint","timeout-build","fixture","verified-profile")
    private val packages=(0..15).map{"test.boot.p$it"}
    private val identities=packages.mapIndexed{i,p->Identity(p,0,10_620+i,listOf("timeout-signer-$i"),1_700_000_000_000L,7,1_700_000_100_000L)}
    private val scopePrefs get()=c.getSharedPreferences("application-scope",0)
    private val uiPrefs get()=c.getSharedPreferences("ui-state",0)
    private var oldScope:Map<String,Any?> = emptyMap()
    private var oldUi:Map<String,Any?> = emptyMap()

    private fun snapshot(i:Int,bit:Int=0x100)=Snapshot(identities[i],"Boot fixture",listOf(packages[i]),
        true,true,true,false,0x200 or bit,0x300,0,4,4,false,
        peersAuthoritative=true,singletonVerified=true,applicationScope=ApplicationScope.ALL)

    private fun entry(i:Int)=Entry(identities[i],"Boot fixture",SENSITIVITY_BIT,true,
        TargetState.NEEDS_REAPPLY_BOOT,1,firmware.key,"count:0",true,
        invariantDigest=snapshot(i).invariantDigest(),settlingVerified=true)

    private inner class Port:BinderBackend(c) {
        val current=packages.indices.associateWith{snapshot(it)}.toMutableMap()
        val writes=java.util.Collections.synchronizedList(mutableListOf<String>())
        val phases=java.util.Collections.synchronizedList(mutableListOf<Pair<String,String>>())
        var broken=-1

        override fun liveShellServer()=true
        override fun verify()=firmware
        override fun compatibleFirmware()=firmware
        override fun read(packageName:String):Snapshot {
            val i=packages.indexOf(packageName)
            check(i!=broken)
            return current.getValue(i)
        }
        override fun writeFineBit(packageName:String,originalBit:Int) {
            writes+=packageName
            val i=packages.indexOf(packageName)
            val before=current.getValue(i)
            current[i]=before.copy(fineFlags=(before.fineFlags and SENSITIVITY_BIT.inv()) or originalBit)
        }
        override fun recordVerification(phase:String,s:Snapshot,wrote:Boolean){phases+=s.identity.packageName to phase}
        override fun <T> transact(service:String,descriptor:String,method:String,input:(Parcel)->Unit,output:(Parcel)->T):T=
            error("unexpected Binder transaction in fake restart backend")
    }

    @Before fun prepare(){
        c.getSharedPreferences("restart-follow-up",0).edit().clear().commit()
        JournalTestFiles.clear(c)
        android.provider.Settings.Global.putInt(c.contentResolver,android.provider.Settings.Global.BOOT_COUNT,1)
        oldScope=scopePrefs.all.toMap();oldUi=uiPrefs.all.toMap()
        assertTrue("the fake snapshots exercise the explicit ALL-scope write path",ScopePreferences(c).select(ApplicationScope.ALL))
        uiPrefs.edit().putBoolean("autoReapply",true).putBoolean("pcStart",false).commit()
    }

    @After fun cleanup(){
        c.getSharedPreferences("restart-follow-up",0).edit().clear().commit()
        JournalTestFiles.clear(c)
        java.io.File(c.filesDir,"reapply-history.jsonl").delete()
        restore(scopePrefs,oldScope);restore(uiPrefs,oldUi)
    }

    private fun restore(prefs:android.content.SharedPreferences,values:Map<String,Any?>){
        val edit=prefs.edit().clear()
        values.forEach{(key,value)->when(value){is Boolean->edit.putBoolean(key,value);is Int->edit.putInt(key,value);is Long->edit.putLong(key,value);is Float->edit.putFloat(key,value);is String->edit.putString(key,value);is Set<*>->edit.putStringSet(key,value.filterIsInstance<String>().toSet())}}
        edit.commit()
    }


    private val store get()=JournalStore(c)
    private fun applied(i:Int)=entry(i).copy(state=TargetState.APPLIED,bootSession="count:1")
    private fun execute(port:Port,plan:RestartBatch.Plan):BatchOutcome {
        val done=AtomicBoolean(false)
        val clock=kotlin.concurrent.thread {
            while(!done.get()){
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(50))
                Thread.sleep(10)
            }
        }
        return try {
            BatchPipeline.run(c,plan.names,plan.groups,true,false,true,false,emptySet(),
                ReapplySource.RESTART,{true},true,{},plan.rows.mapValues{it.value.identity},BatchHelpers{it(port)},pinned=plan.rows)
        }finally{done.set(true);clock.join()}
    }
    private fun generation()=org.json.JSONObject(java.io.File(c.noBackupFilesDir,"original-bit-journal.json").readText()).getLong("generation")

    @Test fun onlyUnchangedVerifiedPinnedBootRowSkipsRedundantSave(){
        val port=Port()
        val rows=listOf(entry(0),entry(1),entry(2).copy(state=TargetState.NEEDS_REAPPLY_UPDATE),
            entry(3).copy(invariantDigest="old"),entry(4).copy(settlingVerified=false),entry(5).copy(bootSession="count:1"))
        rows.forEachIndexed{i,e->
            assertTrue(store.commit(e))
            if(i!=1)port.current[i]=snapshot(i,0)
        }
        val before=generation()
        val result=execute(port,RestartBatch.plan(store.entries()))
        assertEquals(rows.size,result.results.count{it.success})
        assertEquals(listOf(packages[1]),port.writes)
        assertEquals(11L,generation()-before)
        for(i in rows.indices){
            val checks=port.phases.filter{it.first==packages[i]}.map{it.second}
            assertTrue(checks.containsAll(listOf("immediate","settled_500ms","settled_1500ms")))
            val after=store.entries().single{it.identity==identities[i]}
            assertEquals(rows[i].originalBit,after.originalBit)
            assertTrue(after.settlingVerified && after.state==TargetState.APPLIED)
        }
    }

    private fun window(port:Port, row:Entry, journal:Journal=store, restart:Boolean=true, pinned:Boolean=true,
                       during:(Long)->Unit={}):HideWindowOutcome {
        var time=0L
        val p=row.identity.packageName
        val selection=AutomaticReapply(mapOf(p to row.identity),if(pinned)mapOf(p to row) else emptyMap(),restart)
        val engine=SafetyEngine(port,journal,{42L},{"count:1"},wait={time+=it;during(time)},automaticReapply=selection)
        return engine.userHideWindow(listOf(p),elapsed={time})
    }

    @Test fun interruptionLeavesBootMarkerAndFollowUpStillVerifies(){
        val row=entry(0).copy(originalBit=0,changedByUs=false)
        val port=Port().apply{current[0]=snapshot(0,0)}
        assertTrue(store.commit(row))
        class ProcessLost:Error()
        assertThrows(ProcessLost::class.java){window(port,row){if(it==1500L)throw ProcessLost()}}
        assertEquals(listOf(row),JournalStore(c).entries())
        assertEquals(listOf(packages[0]),RestartBatch.plan(store.entries()).names)
        assertTrue(window(port,row).results.single().success)
        val saved=store.entries().single()
        assertEquals(0,saved.originalBit)
        assertFalse(saved.changedByUs)
        assertTrue(port.writes.isEmpty())
    }

    @Test fun lateResetAndChangedOwnerNeverTakeTheNoWritePathToSuccess(){
        val port=Port()
        for(i in 0..1){
            val row=entry(i)
            assertTrue(store.commit(row))
            port.current[i]=snapshot(i,0)
            val result=window(port,row){time->
                if(time==1500L)port.current[i]=if(i==0)snapshot(i) else snapshot(i,0).copy(peers=listOf(packages[i],"other"))
            }
            assertFalse(result.results.single().success)
            val saved=store.entries().single{it.identity==row.identity}
            assertEquals(if(i==0)TargetState.FAILED_SAFE else TargetState.NEEDS_REVIEW,saved.state)
            assertEquals(i==0,saved.retryHide)
            assertEquals(FailureEvidence.Setter.NOT_INVOKED,saved.lastFailure?.setter)
            assertEquals(row.originalBit,saved.originalBit)
        }
        assertTrue(port.writes.isEmpty())
    }

    @Test fun newerRestoreExclusionOrCommitFailureCannotBecomeSuccess(){
        val port=Port()
        for(i in 0..3){
            val row=entry(i)
            assertTrue(store.commit(row))
            port.current[i]=snapshot(i,0)
            val journal=if(i==2)JournalStore(c,object:JournalFileIo(){
                override fun publish(file:java.io.File,bytes:ByteArray){throw java.io.IOException("full")}
            }) else store
            val result=window(port,row,journal){time->
                if(time==500L)when(i){
                    0->assertTrue(store.requestRestores(listOf(row)))
                    1->{
                        val review=row.copy(state=TargetState.NEEDS_REVIEW)
                        assertTrue(store.commit(review))
                        assertTrue(store.changeManagement(listOf(review),true))
                    }
                    3->{assertTrue(store.requestRestores(listOf(row)));port.current[i]=snapshot(i)}
                }
            }
            assertTrue(result.infrastructureFailure)
            assertFalse(result.results.single().success)
            assertEquals(row,result.results.single().entry)
            val after=store.entries().single{it.identity==row.identity}
            when(i){
                1->assertTrue(after.managementExcluded)
                2->assertEquals(row,after)
                else->assertTrue(after.restoreRequested)
            }
        }
        assertTrue(port.writes.isEmpty())
    }

    @Test fun jobStopDrainsOnlyInFlightVerificationsAndRetainsUntouchedMarkers(){
        val port=Port()
        val rows=packages.indices.associate{packages[it] to entry(it)}
        rows.values.forEachIndexed{i,e->assertTrue(store.commit(e));port.current[i]=snapshot(i,0)}
        var time=0L
        var allowed=true
        val verified=mutableListOf<String>()
        val engine=SafetyEngine(port,store,{42L},{"count:1"},wait={time+=it;allowed=false},
            observe={phase,s,_->if(phase=="settled_1500ms")verified+=s.identity.packageName},
            automaticReapply=AutomaticReapply(rows.mapValues{it.value.identity},rows,backgroundRestart=true))
        val out=engine.userHideWindow(packages,canStart={allowed},elapsed={time})
        assertTrue(out.stopped)
        assertEquals(HideWindowOutcome.MAX_IN_FLIGHT,out.started)
        assertEquals(packages.take(out.started),verified)
        assertTrue(out.results.all{it.success})
        val tail=packages.drop(out.started)
        assertEquals(rows.filterKeys{it in tail},RestartBatch.plan(store.entries()).rows)
        assertTrue(port.writes.isEmpty())
    }

    @Test fun foregroundUnpinnedAndActualWriteStillSavePendingBeforeVerification(){
        val port=Port()
        for(i in 0..2){
            val row=entry(i)
            assertTrue(store.commit(row))
            if(i!=2)port.current[i]=snapshot(i,0)
            val before=generation()
            val result=window(port,row,restart=i!=0,pinned=i!=1){
                assertEquals(TargetState.PENDING_HIDE,store.entries().single{it.identity==row.identity}.state)
            }
            assertTrue(result.results.single().success)
            assertEquals(2L,generation()-before)
        }
        assertEquals(listOf(packages[2]),port.writes)
    }

    @Test fun preflightFailureStopsOneWindowButFreshBatchCompletesUntouchedTail(){
        repeat(4){assertTrue(store.commit(entry(it)))}
        val port=Port().apply{broken=0}
        val calls=mutableListOf<List<String>>()
        val retry=RestartBatch.drain(RestartBatch.plan(store.entries()),store::entries,{true}){plan->
            calls+=plan.names
            execute(port,plan).also{if(calls.size==1) {
                assertEquals(1,it.attemptedCount)
                assertEquals(4,it.results.size)
                assertTrue(port.writes.isEmpty())
            }}
        }
        assertFalse(retry)
        assertEquals(listOf(packages.take(4),packages.slice(1..3)),calls)
        assertEquals(packages.slice(1..3),port.writes)
        assertEquals(3,store.entries().count{it.state==TargetState.APPLIED&&it.settlingVerified})
    }
    @Test fun bootWithDeniedMetadataChangedPreservesThoseNewFlagsAndBothOriginals(){
        val port=Port()
        for(i in 0..1) {
            assertTrue(store.commit(entry(i).copy(originalBit=i*256)))
            port.current[i]=snapshot(i).copy(fineFlags=0x100,coarseFlags=0x100)
        }
        val out=execute(port,RestartBatch.plan(store.entries()))
        assertEquals(2,out.results.count{it.success})
        for(i in 0..1){
            assertEquals(snapshot(i).copy(fineFlags=0,coarseFlags=0x100),port.current[i])
            val saved=store.entries().single{it.identity==identities[i]}
            assertEquals(i*256,saved.originalBit)
            assertEquals("count:1",saved.bootSession)
            assertTrue(saved.settlingVerified)
        }
    }
    @Test fun lateReadRequeuesOnlyExactEligibleReturnsAndNeverWritesItself(){
        val port=Port()
        val records=listOf(applied(0),applied(1),applied(2),applied(3),applied(4),
            applied(5).copy(restoreRequested=true),applied(6).copy(state=TargetState.FAILED_ROLLBACK),
            applied(7).copy(state=TargetState.PENDING_HIDE),applied(8).copy(bootSession="count:0"))
        records.forEach{assertTrue(store.commit(it))}
        port.current[1]=snapshot(1,0)
        port.current[2]=snapshot(2).copy(coarseFlags=0)
        port.current[3]=snapshot(3).copy(identity=identities[3].copy(firstInstallTime=1))
        port.broken=4
        assertTrue(BootFollowUp.scan(store,port,"count:1"){false}.interrupted)
        assertEquals(records,store.entries())
        val scan=BootFollowUp.scan(store,port,"count:1"){true}
        assertEquals(setOf(packages[0]),scan.returned.keys)
        assertEquals(setOf(packages[2],packages[3]),scan.changed)
        assertEquals(1,scan.unreadable)
        assertTrue(port.writes.isEmpty())
        assertEquals(records.drop(1),store.entries().drop(1))
        assertEquals(records[0].copy(state=TargetState.NEEDS_REAPPLY_POLICY),store.entries().first())
        val result=execute(port,RestartBatch.plan(store.entries()))
        assertEquals(1,result.attemptedCount)
        assertTrue(result.results.single().success)
        assertEquals(listOf(packages[0]),port.writes)
        assertTrue(BootFollowUp.scan(store,port,"count:1"){true}.returned.isEmpty())
    }
    @Test fun noStalePublicationOnRestoreOrCancellation(){
        val old=applied(0)
        assertTrue(store.commit(old))
        assertFalse(store.markReturned(listOf(old)){false})
        assertTrue(store.commit(old.copy(restoreRequested=true)))
        assertFalse(store.markReturned(listOf(old)){true})
        assertTrue(store.entries().single().restoreRequested)
    }
    @Test fun noSplitGroupsAndNoBypassForReplacementsOrBudgetedRetries(){
        val group=identities.take(2)
        val a=entry(0).copy(groupIdentities=group)
        val b=entry(1).copy(groupIdentities=group)
        val p=RestartBatch.plan(listOf(a,b))
        assertEquals(packages.take(2),p.names)
        assertEquals(p.names,p.groups[packages[0]])
        assertTrue(RestartBatch.plan(listOf(a)).names.isEmpty())
        for(changed in listOf(b.copy(enabled=false),b.copy(restoreRequested=true),b.copy(managementExcluded=true),
            b.copy(state=TargetState.FAILED_SAFE,retryHide=true),b.copy(state=TargetState.PENDING_RESTORE),
            b.copy(state=TargetState.FAILED_ROLLBACK),b.copy(identity=b.identity.copy(firstInstallTime=1)))) {
            assertTrue(RestartBatch.plan(listOf(a,changed)).names.isEmpty())
        }
        assertTrue(RestartBatch.plan(listOf(entry(0).copy(managementRevision=1)),mapOf(packages[0] to entry(0))).names.isEmpty())
        assertTrue(RestartBatch.plan(listOf(entry(1).copy(state=TargetState.FAILED_SAFE,retryHide=true))).names.isEmpty())
    }
    @Test fun simulate218EightOfTwelveThen206Untouched(){
        val rows=(0 until 218).map{entry(0).copy(identity=identities[0].copy(packageName="test.boot.n$it",uid=20000+it))}
        val plans=mutableListOf<RestartBatch.Plan>()
        val remaining=rows.toMutableList()
        assertFalse(RestartBatch.drain(RestartBatch.plan(rows),{remaining},{true}){p->
            plans+=p
            if(plans.size==1) {
                remaining[20]=remaining[20].copy(restoreRequested=true)
                remaining[30]=remaining[30].copy(managementExcluded=true)
                remaining[40]=remaining[40].copy(identity=remaining[40].identity.copy(firstInstallTime=7))
            }
            val results=p.names.mapIndexed{i,name->if(plans.size==1&&i>=8)BatchResult(name,error="fixture") else BatchResult(name,p.rows[name])}
            BatchOutcome(true,results,remaining,emptyList(),attemptedCount=if(plans.size==1)12 else p.names.size)
        })
        assertEquals(listOf(218,203),plans.map{it.names.size})
        assertEquals(rows.drop(12).filterIndexed{i,_->i+12 !in setOf(20,30,40)}.map{it.identity.packageName},plans[1].names)
    }
    @Test fun noImmediateContinuationOnInfrastructureFailureOrStopAndNoInfiniteLoop(){
        val rows=(0..4).map(::entry)
        for(case in listOf("cleanup","storage","timeout","stop","repeated")) {
            var calls=0
            assertTrue(RestartBatch.drain(RestartBatch.plan(rows),{rows},{case!="stop"||calls==0}){p->
                calls++
                if(case=="timeout")null else BatchOutcome(true,p.names.map{BatchResult(it,error="fixture")},rows,emptyList(),
                    cleanupWarning=if(case=="cleanup")"fixture" else "",attemptedCount=1,interruptedByException=case=="storage")
            })
            assertEquals(if(case=="repeated")3 else 1,calls)
        }
    }
    @Test fun changedUnattemptedRecordsCanOnlyRequestAFreshJobAndNeverBypassCurrentPolicy(){
        val e=entry(0)
        val first=RestartBatch.plan(listOf(e))
        val changed=e.copy(lastVerifiedTime=1234)
        assertTrue(RestartBatch.plan(listOf(changed),first.rows).rows.isEmpty())
        assertTrue(RestartBatch.outstanding(listOf(changed),first.rows.keys))
        for(row in listOf(changed.copy(restoreRequested=true),changed.copy(managementExcluded=true),applied(0),
            changed.copy(state=TargetState.FAILED_SAFE,retryHide=true),changed.copy(state=TargetState.FAILED_ROLLBACK)))
            assertFalse(RestartBatch.outstanding(listOf(row),first.rows.keys))
    }
    @Test fun independentWindowsWithProgressCanReachTheLastAppAfterMoreThanThreeStops(){
        val rows=(0..15).map(::entry)
        val visited=mutableListOf<String>()
        assertFalse(RestartBatch.drain(RestartBatch.plan(rows),{rows},{true}){p->
            visited+=p.names.take(2)
            val results=p.names.mapIndexed{i,name->if(i==0)BatchResult(name,p.rows[name]) else BatchResult(name,error="fixture")}
            BatchOutcome(true,results,rows,emptyList(),attemptedCount=2)
        })
        assertEquals(packages,visited)
    }
    @Test fun immutableLateRecordCannotWriteAfterANewPermissionChange(){
        val port=Port()
        assertTrue(store.commit(applied(0)))
        val scan=BootFollowUp.scan(store,port,"count:1"){true}
        port.current[0]=snapshot(0).copy(coarseFlags=0)
        val result=execute(port,RestartBatch.plan(store.entries(),scan.returned))
        assertFalse(result.results.single().success)
        assertTrue(port.writes.isEmpty())
        assertEquals(scan.returned.values.single(),store.entries().single())
    }
    @Test fun retriedWorkRotatesPastPersistentHeadFailuresWithoutSplittingGroups(){
        val group=identities.take(2)
        val plan=RestartBatch.plan((0..4).map{if(it<2)entry(it).copy(groupIdentities=group) else entry(it)})
        for(attempt in 0..2){
            val order=RestartBatch.rotate(plan,attempt).names
            assertEquals(plan.names.toSet(),order.toSet())
            assertEquals(order.indexOf(packages[0])+1,order.indexOf(packages[1]))
        }
        assertEquals(packages[3],RestartBatch.rotate(plan,2).names.first())
    }
    @Test fun ticketRequiresRealBootAndConsentAndExpiresOrCancels(){
        android.provider.Settings.Global.putInt(c.contentResolver,android.provider.Settings.Global.ADB_ENABLED,1)
        BackgroundWatch.set(c,true)
        app.bluedotoff.adb.WirelessControls(c).setConsent(true)
        org.robolectric.Shadows.shadowOf(c).grantPermissions(app.bluedotoff.adb.WirelessControls.PERMISSION)
        try {
            assertTrue(RestartRecoveryJob.eligible(c))
            BootFollowUp.arm(c,"count:1",listOf(applied(0)))
            assertNull(BootFollowUp.active(c))
            BootFollowUp.arm(c,"count:1",listOf(applied(0).copy(bootSession="count:0")))
            val t=checkNotNull(BootFollowUp.active(c))
            assertFalse(BootFollowUp.waitUntil(t,BootFollowUp.SETTLE){false})
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(51))
            assertTrue(BootFollowUp.waitUntil(t,BootFollowUp.VERIFY){true})
            BootFollowUp.cancel(c,t)
            BootFollowUp.arm(c,"count:1",listOf(applied(0).copy(bootSession="count:0")))
            assertNull(BootFollowUp.active(c))
            android.provider.Settings.Global.putInt(c.contentResolver,android.provider.Settings.Global.BOOT_COUNT,2)
            BootFollowUp.arm(c,"count:2",listOf(applied(0)))
            val scheduler=c.getSystemService(android.app.job.JobScheduler::class.java)
            scheduler.cancel(RestartRecoveryJob.ID)
            assertNotNull(BootFollowUp.active(c))
            BootFollowUp.resumeMissing(c){false}
            assertNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
            BootFollowUp.resumeMissing(c){true}
            assertEquals("count:2",scheduler.getPendingJob(RestartRecoveryJob.ID)!!.extras.getString("recoveryBoot"))
            scheduler.cancel(RestartRecoveryJob.ID)
            BootFollowUp.resumeMissing(c){true}
            assertNull(scheduler.getPendingJob(RestartRecoveryJob.ID))
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(46))
            assertNull(BootFollowUp.active(c))
            assertNotNull(BootFollowUp.active(c,fresh=false))
        }finally{BackgroundWatch.set(c,false)}
    }
}
