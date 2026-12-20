package app.bluedotoff

import app.bluedotoff.core.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class WifiReturnCheckTest {
    @Test fun missingCallbackMustObserveOfflineThenOnline()=runBlocking {
        for(scenario in listOf("always online","always offline","reconnect","stale then reconnect")){
            var reads=0
            var elapsed=0L
            val recovered=WifiReturnCheck.confirmRecovery({elapsed+=it}) {
                reads++
                when(scenario){
                    "always online"->true
                    "always offline"->false
                    "reconnect"->reads>1
                    else->reads==1 || reads>3
                }
            }
            assertEquals(scenario.contains("reconnect"),recovered)
            if(!recovered){assertEquals(6,reads);assertEquals(18_000L,elapsed)}
            else assertEquals(if(scenario=="reconnect")2 else 4,reads)
        }
    }

    @Test fun leavingAfterOfflineCancelsThePendingOnlineCheck()=runBlocking {
        val offline=CompletableDeferred<Unit>()
        val nextSample=CompletableDeferred<Unit>()
        var reads=0
        var issued=false
        val job=launch {
            issued=WifiReturnCheck.confirmRecovery({ if(reads>0)nextSample.await() }) {
                reads++
                if(reads==1)offline.complete(Unit)
                reads>1
            }
        }
        withTimeout(5_000){offline.await()}
        job.cancel()
        nextSample.complete(Unit)
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1,reads)
        assertFalse(issued)
    }

    private val entry=Entry(Identity("sample",0,10540,listOf("test"),1,1,1),"Sample",
        256,true,TargetState.APPLIED,1,"firmware","boot",true,settlingVerified=true)

    @Test fun aSecondConnectionClearsOnlyTheStaleWifiGuideWithoutStartingAnything(){
        val stale=UiModel(compatibility="Wi-Fi에 연결해주세요.",wifiConnected=false,paired=true,autoReapply=false)
        val ready=WifiReturnCheck.connectedUi(stale,true)
        assertTrue(ready.wifiConnected && ready.automaticReady)
        assertEquals("필요할 때 자동으로 연결해요.",ready.compatibility)
        assertFalse(ready.autoReapply)
        assertEquals("연결 준비",WifiReturnCheck.connectedUi(stale,false).compatibility)
        assertEquals("이 기기를 한 번 페어링해주세요.",WifiReturnCheck.connectedUi(stale.copy(paired=false),false).compatibility)
        val blocked=stale.copy(compatibility="guide")
        assertEquals("guide",WifiReturnCheck.connectedUi(blocked,true).compatibility)
    }

    @Test fun aLongStopForgetsTheOldNetworkHint(){
        assertTrue(WifiReturnCheck.sameVisit(null,60_000L))
        assertTrue(WifiReturnCheck.sameVisit(100L,2_099L))
        assertFalse(WifiReturnCheck.sameVisit(100L,2_100L))
        assertFalse(WifiReturnCheck.sameVisit(100L,3_600_100L))
        assertFalse(WifiReturnCheck.sameVisit(100L,99L))
    }

    @Test fun requiresReadyStaleRegisteredScreenAndOptIn(){
        val first=UiModel(gate=Gate.READY,entries=listOf(entry),autoReapply=true,lastCheckedAt=500L)
        assertTrue(WifiReturnCheck.ready(first))
        for (v in listOf(first.copy(gate=Gate.WELCOME),first.copy(entries=emptyList()),first.copy(autoReapply=false),
            first.copy(journalProblem=true),first.copy(pairingExpired=true),first.copy(scopePending=true),
            first.copy(entries=listOf(entry.copy(managementExcluded=true,managementRevision=1L))),
            first.copy(readRetrying=true),first.copy(readRetryInterrupted=true),first.copy(busy=true),
            first.copy(scopePreview=true)))assertFalse(WifiReturnCheck.ready(v))
    }

    @Test fun staleGetterAndInFlightReadAreCoalesced()=runBlocking {
        val owner=WifiReturnCheck()
        val busy=CompletableDeferred<Unit>()
        val waiting=CompletableDeferred<Unit>()
        val issued=mutableListOf<Long>()
        var checks=0
        repeat(3){owner.request(this,{++checks>1},{waiting.complete(Unit);busy.await()},{true},{issued.add(it)})}
        withTimeout(5000){waiting.await()}
        assertTrue(issued.isEmpty())
        busy.complete(Unit)
        coroutineContext.job.children.toList().joinAll()
        assertEquals(1,issued.size)
        assertTrue(owner.current(issued.single()))
        owner.invalidate()
        assertFalse(owner.current(issued.single()))
    }

    @Test fun leavingOrLosingConsentOrNetworkWhileQueuedCancels()=runBlocking {
        for (case in 0..2){
            val owner=WifiReturnCheck()
            var allowed=true
            var connected=true
            owner.request(this,{connected},{
                when(case){0->owner.invalidate();1->allowed=false;else->connected=false}
            },{allowed},{fail("obsolete request started")})
            coroutineContext.job.children.toList().joinAll()
            assertFalse(owner.waiting)
        }
    }

    @Test fun lossRetiresOldReadAndGrantsOneNewCheckAfterAUsedVisit(){
        for(tried in listOf(true,false))for(checked in listOf(true,false)){
            val edge=WifiReturnCheck()
            assertEquals(!tried&&!checked,edge.mayCheck(tried,checked))
            repeat(3){
                val before=edge.link
                val token=edge.token()
                edge.linkLost(true)
                assertFalse(edge.current(token))
                assertNotEquals(before,edge.link)
                edge.invalidate() // pause from the notification shade
                assertTrue(edge.mayCheck(tried,checked))
                assertTrue(edge.claimRecovery())
                assertFalse(edge.claimRecovery())
                assertFalse(edge.mayCheck(false,true))
                assertFalse(edge.mayCheck(true,false))
            }
            edge.linkLost(false)
            assertFalse(edge.mayCheck(true,true))
            edge.linkLost(true)
            edge.forget()
            assertFalse(edge.claimRecovery())
        }
    }

    @Test fun twoLinkChangesWhileWaitingNeverCompleteTheOldRead()=runBlocking{
        val edge=WifiReturnCheck()
        var starts=0
        val lock=CompletableDeferred<Unit>()
        val entered=CompletableDeferred<Unit>()
        fun request()=edge.request(this,{true},{entered.complete(Unit);lock.await()},
            {edge.mayCheck(true,true)},{token->assertTrue(edge.current(token));assertTrue(edge.claimRecovery());starts++})
        edge.linkLost(true)
        request()
        entered.await()
        edge.linkLost(true)
        request()
        lock.complete(Unit)
        coroutineContext.job.children.toList().joinAll()
        request()
        coroutineContext.job.children.toList().joinAll()
        assertEquals(1,starts)
    }

    @Test fun retryAndPortBudgetsBelongToTheActualLossNotToTheCallbackCount(){
        val edge=WifiReturnCheck()
        assertFalse(edge.reserveRetry(edge.token()))
        repeat(3){
            edge.linkLost(true)
            val original=edge.token()
            assertTrue(edge.reserveRetry(original))
            assertFalse(edge.reserveRetry(original))
            assertTrue(edge.replacePort(original))
            assertFalse(edge.current(original))
            assertFalse(edge.replacePort(original))
            assertTrue(edge.recoveryPending)
            edge.invalidate() // transient pause
            assertFalse(edge.reserveRetry(edge.token()))
            assertFalse(edge.replacePort(edge.token()))
            assertFalse(edge.recoveryPending)
            assertFalse(edge.mayCheck(false,true))
        }
    }

    @Test fun postIdleGetterLossPreservesTheOpportunityAndSignalsASingleDeferral()=runBlocking {
        val edge=WifiReturnCheck()
        edge.linkLost(true)
        var online=true
        var missed=0
        edge.request(this,{online},{online=false},{true},{fail("stale link")},
            missed={ token,late->
                assertFalse(late)
                assertTrue(edge.reserveRetry(token))
                missed++
            })
        coroutineContext.job.children.toList().joinAll()
        assertEquals(1,missed)
        assertTrue(edge.recoveryPending)
        val old=edge.token()
        edge.forget()
        assertFalse(edge.current(old))
        assertFalse(edge.reserveRetry(old))
        assertFalse(edge.recoveryPending)
    }


    @Test fun uncertainCandidateCannotSpendASecondPortReplacement(){
        val edge=WifiReturnCheck()
        edge.linkLost(true)
        val token=edge.token()
        assertTrue(edge.replacePort(token,ambiguous=true))
        assertFalse(edge.current(token))
        assertTrue(edge.awaitingEndpoint)
        edge.invalidate()
        assertTrue(edge.awaitingEndpoint)
        edge.endpointResolved()
        assertFalse(edge.awaitingEndpoint)
        assertTrue(edge.recoveryPending)
        assertFalse(edge.replacePort(edge.token(),ambiguous=true))
        assertFalse(edge.awaitingEndpoint || edge.recoveryPending)
        edge.linkLost(true)
        assertTrue(edge.replacePort(edge.token(),ambiguous=true))
        edge.forget()
        assertFalse(edge.awaitingEndpoint || edge.recoveryPending)
    }

    @Test fun stoppedSessionDoesNotConsumeTheNextVisitsBudgets(){
        val edge=WifiReturnCheck()
        edge.linkLost(true)
        assertTrue(edge.reserveRetry(edge.token()))
        assertTrue(edge.replacePort(edge.token()))
        edge.forget()
        assertFalse(edge.recoveryPending || edge.replayedPort || edge.awaitingEndpoint)
        assertTrue(edge.replacePort(edge.token()))
        assertTrue(edge.reserveRetry(edge.token()))
        assertFalse(edge.reserveRetry(edge.token()))
    }

    @Test fun quickStopRetiresTokensAndKeepsOnlyUnspentLimits(){
        val edge=WifiReturnCheck()
        edge.linkLost(true)
        assertTrue(edge.reserveRetry(edge.token()))
        assertTrue(edge.replacePort(edge.token(),ambiguous=true))
        val old=edge.token()
        edge.stopped(true)
        assertFalse(edge.current(old) || edge.waiting || edge.recoveryPending)
        assertTrue(edge.trackingEndpoint && edge.awaitingEndpoint)
        edge.endpointResolved()
        edge.resumed(true)
        assertTrue(edge.recoveryPending)
        assertFalse(edge.awaitingEndpoint || edge.reserveRetry(edge.token()) || edge.replacePort(edge.token()))
    }
    @Test fun interruptedRecoveryCannotSurviveLongStopOptOutOrDifferentLink(){
        for(which in 0..4){
            val edge=WifiReturnCheck()
            edge.linkLost(which!=4)
            edge.stopped(which!=3)
            if(which==1)edge.forget()
            if(which==2)edge.linkLost(false)
            edge.resumed(which!=0)
            assertFalse(edge.trackingEndpoint || edge.recoveryPending || edge.waiting)
        }
    }
}
