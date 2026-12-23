package app.bluedotoff

import app.bluedotoff.core.*
import org.junit.Assert.*
import org.junit.Test

class Release149HistoryTest {
    private val old=Identity("test.retired",0,11035,listOf("cert"),5,4,4)
    private val app=Snapshot(old.copy(firstInstallTime=15),"A",listOf(old.packageName),
        true,true,true,false,0x300,0x300,0,4,4,false,singletonVerified=true)
    private val restored=Entry(old,"A",256,false,TargetState.NOT_APPLIED,42,"fw","boot",false,
        settlingVerified=true)
    private val inactive=Reconcile.read(restored,app,"fw","boot")
    @Test fun retiredInstallNoLongerFreezesTimeAfterReinstall(){
        assertEquals(TargetState.INACTIVE_INSTALL,inactive.state)
        assertFalse(inactive.enabled)
        assertEquals(old,inactive.identity)
        assertTrue(fullReadCovered(listOf(inactive),listOf(app),true))
    }
    @Test fun stillRequiresFreshSameUserEvidenceAndNeverApprovesAnActiveOrGroupedMismatch(){
        fun covered(e:Entry=inactive,s:Snapshot=app)=fullReadCovered(listOf(e),listOf(s),true)
        assertFalse(covered(inactive.copy(enabled=true)))
        assertFalse(covered(inactive.copy(state=TargetState.FAILED_ROLLBACK)))
        assertFalse(covered(inactive.copy(groupIdentities=listOf(old))))
        assertFalse(covered(s=app.copy(identity=app.identity.copy(userId=10))))
        assertFalse(covered(s=app.copy(identity=app.identity.copy(signers=emptyList()))))
        assertFalse(fullReadCovered(listOf(inactive),listOf(app),false))
        assertFalse(fullReadCovered(listOf(inactive),emptyList(),true))
        assertFalse(fullReadCovered(listOf(inactive),listOf(app),true,setOf(old)))
    }
    @Test fun sameReadRequiresCommittedRetirementOfTheOriginalRow(){
        val prior=restored.copy(enabled=true,state=TargetState.APPLIED,changedByUs=true)
        val current=Reconcile.read(prior,app,"fw","boot")
        assertFalse(fullReadCovered(listOf(prior),listOf(app),true))
        assertTrue(fullReadCovered(listOf(prior),listOf(app),true,reconciled=listOf(current)))
        assertFalse(fullReadCovered(listOf(prior),listOf(app),true,reconciled=emptyList()))
        assertFalse(fullReadCovered(listOf(prior),listOf(app),true,reconciled=listOf(current.copy(identity=app.identity))))
    }
}
