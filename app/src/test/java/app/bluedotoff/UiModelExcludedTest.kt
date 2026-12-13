package app.bluedotoff

import app.bluedotoff.core.*
import org.junit.Assert.*
import org.junit.Test

class UiModelExcludedTest {
    private val id=Identity("demo.locked",0,10042,listOf("demo"),1,1,1)
    private val app=DiscoveredApp("demo.locked","잠긴 앱",10042,launcher=true)
    private fun entry(state:TargetState=TargetState.FAILED_ROLLBACK)=Entry(id,"잠긴 앱",256,true,state,10,"fw","boot",true,
        groupIdentities=listOf(id),managementExcluded=true,managementRevision=1)

    @Test fun excludedRecordIsHiddenFromHomePickerShowAndRestoreButKeptForUninstallAccounting(){
        val e=entry()
        val m=UiModel(discovered=listOf(app),entries=listOf(e),candidates=listOf(Snapshot(id,"잠긴 앱",listOf(id.packageName),true,true,true,false,0x80301,0x301,0,4,4,false)))
        assertEquals(listOf(e),m.excludedEntries)
        assertTrue(m.visibleEntries.isEmpty())
        assertTrue(m.reapplyEntries.isEmpty());assertTrue(m.checkEntries.isEmpty())
        assertTrue(m.managedPackages.isEmpty());assertFalse(m.groupChosen(id.packageName))
        assertFalse(m.canAct(app));assertFalse(m.canSelect(app));assertFalse(m.canShow(app));assertFalse(m.leftOff(app))
        assertEquals(emptyList<String>(),m.restorePlan(listOf(id.packageName)).first)
        assertEquals(1,m.entries.count{it.enabled&&it.state!=TargetState.MISSING_TARGET})
        assertEquals("관리에서 제외됨",m.status(e))
        assertEquals("관리에서 제외됨 · 원래 기록 보관",m.historyStatus(app))
    }

    @Test fun bulkDoesNotPromiseALoneLockedRecordButIndividualReasonStaysAvailable(){
        val locked=entry().copy(managementExcluded=false,groupIdentities=emptyList())
        val m=UiModel(entries=listOf(locked))
        assertEquals(0,m.managedRestoreCount)
        assertEquals(1,m.outstandingBeforeUninstall)
        assertEquals(listOf(id.packageName),m.restorePlan(listOf(id.packageName)).first)
        val missing=UiModel(entries=listOf(entry(TargetState.MISSING_TARGET)))
        assertEquals(0,missing.excludedBeforeUninstall)
        assertEquals(0,missing.outstandingBeforeUninstall)
    }
    @Test fun onlyEligibleLockedStatesCanBeExcluded(){
        for(state in listOf(TargetState.FAILED_ROLLBACK,TargetState.SHARED_UID_CHANGED,TargetState.NEEDS_REVIEW))
            assertTrue(ManagementExclusion.canExclude(entry(state).copy(managementExcluded=false,managementRevision=0)))
        assertFalse(ManagementExclusion.canExclude(entry(TargetState.APPLIED).copy(managementExcluded=false,managementRevision=0)))
    }

    @Test fun exclusionCanBeResumedFromItsDedicatedList(){
        val e=entry()
        val m=UiModel(entries=listOf(e),page=Page.EXCLUDED)
        assertEquals(Page.EXCLUDED,m.page)
        assertTrue(m.excludedEntries.single().managementExcluded)
    }

    @Test fun excludedSharedGroupUsesSavedMembershipAndCannotBeReofferedByStaleApproval(){
        val peer=Identity("demo.peer",0,10042,listOf("peer"),1,1,1)
        val peers=listOf(id,peer)
        val saved=entry().copy(groupIdentities=peers)
        val a=app.copy(uidPeers=peers.map{it.packageName})
        val m=UiModel(entries=listOf(saved),discovered=listOf(a),applicationScope=ApplicationScope.ALL,
            approvedGroups=listOf(listOf(id.packageName,"stale.member")))
        assertEquals(peers.map{it.packageName},m.selectionGroup(id.packageName))
        assertFalse(m.canInspectGroup(a));assertFalse(m.canPickGroup(a))
    }
}
