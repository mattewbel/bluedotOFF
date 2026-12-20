package app.bluedotoff

import app.bluedotoff.HomeWifiObserver.Change.*
import org.junit.Assert.*
import org.junit.Test

class HomeWifiObserverTest {
    private fun changes(vararg initial:Int,run:HomeWifiObserver.State<Int>.()->Unit):List<HomeWifiObserver.Change>{
        val events=mutableListOf<HomeWifiObserver.Change>()
        HomeWifiObserver.State(initial.toSet()){events.add(it)}.run()
        return events
    }
    private fun HomeWifiObserver.State<Int>.ready(n:Int){
        available(n);capabilities(n,true);link(n,true)
    }
    @Test fun warmStartDoesNotTriggerAnotherCheck(){
        assertTrue(changes(1){ready(1);reconcile{error("callback wins")}}.isEmpty())
    }
    @Test fun duplicateFramesDoNotStartMoreReads(){
        assertEquals(listOf(READY,LOST),changes{repeat(1000){ready(1)};repeat(5){lost(1)}})
    }
    @Test fun lostLinkCannotReturnThroughStaleProperties(){
        assertEquals(listOf(LOST,READY),changes(1){
            lost(1);link(1,true);capabilities(1,true);ready(2);lost(1)
        })
    }
    @Test fun anIncompleteNetworkDoesNotCountAsReady(){
        assertTrue(changes{available(1);capabilities(1,true);link(1,false);lost(1)}.isEmpty())
        assertTrue(changes{available(1);link(1,true);capabilities(1,false)}.isEmpty())
    }
    @Test fun linkAndCapabilitiesCanArriveInEitherOrder(){
        assertEquals(listOf(READY,LOST,READY),changes{
            available(2);link(2,true);capabilities(2,true);lost(2);ready(2)
        })
    }
    @Test fun suspensionAndInterfaceLossEachHaveOneReturn(){
        assertEquals(listOf(LOST,READY,LOST,READY),changes(1){
            ready(1);capabilities(1,false);capabilities(1,false);capabilities(1,true)
            link(1,false);link(1,false);link(1,true)
        })
    }
    @Test fun transientSecondLinkDoesNotReplaceFirst(){
        assertTrue(changes(1){ready(1);ready(2);lost(2);ready(3);lost(3)}.isEmpty())
    }
    @Test fun overlappingHandoffNeverSignalsOffline(){
        assertEquals(listOf(REPLACED,REPLACED),changes(1){
            ready(1);ready(2);lost(1);repeat(20){ready(2)};ready(3);lost(2)
        })
    }
    @Test fun initialCohortOnlyChangesWhenItsLastNetworkIsGone(){
        assertEquals(listOf(REPLACED,LOST),changes(1,2){
            ready(3);lost(1);lost(2);lost(3)
        })
    }
    @Test fun lossBeforeRegistrationIsReconciledOnce(){
        assertEquals(listOf(LOST,READY),changes(1){
            reconcile{ emptySet() };reconcile{error("no polling")};ready(2)
        })
    }
    @Test fun replacementDuringRegistrationIsRecognized(){
        assertEquals(listOf(REPLACED),changes(1){
            ready(2);reconcile{setOf(2)};ready(2)
        })
    }
    @Test fun reconciliationCannotInventConnectivityOrUndoCallbacks(){
        assertEquals(listOf(LOST),changes(1,2){
            lost(1);ready(2);reconcile{setOf(1,3)};lost(2)
        })
        assertTrue(changes{reconcile{error("no seeds")}}.isEmpty())
    }
    @Test fun failedSnapshotDoesNotMakeAnOutage(){
        assertTrue(changes(1){reconcile{null};ready(1)}.isEmpty())
    }
}
