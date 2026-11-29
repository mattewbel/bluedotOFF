package app.bluedotoff

import app.bluedotoff.core.*
import org.junit.Assert.*
import org.junit.Test

/** Which apps "숨김이 남은 앱" lists: location indicator OFF with no bluedotOFF record that could restore it. */
class UiModelShowTest {
    private val off=DiscoveredApp("demo.old","기존 위치 앱",10001,launcher=true,indicator=IndicatorAssessment(IndicatorEligibility.EXEMPT_SYSTEM_USAGE,true,0x100),hasLocationDeclaration=true)
    private val id=Identity("demo.old",0,10001,listOf("demo"),1,1,1)
    private val snapshot=Snapshot(id,"기존 위치 앱",listOf("demo.old"),true,true,true,false,0x80301,0x301,0,4,4,false)
    @Test fun anOffAppWithoutARecordIsLeftOffAndCanBeShownOrPicked(){
        val m=UiModel(discovered=listOf(off))
        assertEquals(listOf("demo.old"),m.leftOffApps.map{it.packageName});assertTrue(m.canShow(off))
        assertTrue(m.canSelect(off));assertTrue(m.canSelectAll(off));assertTrue(m.assumesOn(off))
    }
    /** Preinstalled: may be OFF from the factory, so it is picked one by one and keeps OFF as its original. */
    @Test fun aPreinstalledLeftoverIsPickedOneByOneAndNotAssumedOn(){
        val system=off.copy(preinstalled=true)
        val m=UiModel(discovered=listOf(system))
        assertTrue(m.canSelect(system));assertFalse(m.canSelectAll(system));assertFalse(m.assumesOn(system))
    }
    /** Without the real app list the rows are placeholders (launcher, not preinstalled): nothing is assumed ON and
     *  "전체 선택" takes no leftover app (Codex review). */
    @Test fun placeholderRowsAreNeverAssumedOn(){
        val m=UiModel(candidates=listOf(snapshot.copy(fineFlags=0x80201)))
        assertFalse(m.displayApps.any{m.assumesOn(it)})
        assertTrue(m.displayApps.all{m.leftOff(it)&&!m.canSelectAll(it)})
    }
    /** A "needs check" mark after another app changed (or a stopped batch) must not drop the guess (Gemini/Codex review). */
    @Test fun aNeedsCheckMarkKeepsTheGuess(){
        val marked=off.copy(check=CandidateCheck.NEEDS_CHECK)
        assertTrue(UiModel(discovered=listOf(marked)).assumesOn(marked))
    }
    @Test fun aRegisteredAppIsRestoredNotShown(){
        val m=UiModel(discovered=listOf(off),entries=listOf(Entry(id,"기존 위치 앱",0,true,TargetState.APPLIED,1,"demo","demo",false,settlingVerified=true)))
        assertTrue(m.leftOffApps.isEmpty())
    }
    @Test fun aFresherReadShowingOnRemovesItAtOnce(){
        assertTrue(UiModel(discovered=listOf(off),candidates=listOf(snapshot)).leftOffApps.isEmpty())
        assertEquals(1,UiModel(discovered=listOf(off),candidates=listOf(snapshot.copy(fineFlags=0x80201))).leftOffApps.size)
    }
    @Test fun sharedAppsAreListedButNotShownHere(){
        val shared=off.copy(uidPeers=listOf("demo.old","demo.other"))
        val m=UiModel(discovered=listOf(shared))
        assertEquals(1,m.leftOffApps.size);assertFalse(m.canShow(shared))
    }
    /** KakaoMap's kind: its own UID only, a shared user ID, verified as a singleton. Hiding allows it, so must unhiding. */
    @Test fun aVerifiedSingleAppWithASharedUserIdCanBeTurnedBackOn(){
        val kakao=off.copy(sharedUserId="daum.uid.shared",uidClass=UidClass.SINGLETON_SHARED_USER,uidPeers=listOf("demo.old"))
        val read=snapshot.copy(fineFlags=0x80201,sharedUserId="daum.uid.shared",singletonVerified=true)
        val m=UiModel(discovered=listOf(kakao),candidates=listOf(read))
        assertTrue(m.leftOff(kakao));assertTrue(m.canShow(kakao));assertFalse(m.sharesUid(kakao))
    }
    /** Restored to a recorded original OFF while the inventory still says ON: the latest read decides (GPT review). */
    @Test fun theLatestOffReadWinsOverAnOlderOnInventory(){
        val listedOn=off.copy(indicator=IndicatorAssessment(IndicatorEligibility.STRONG_CANDIDATE,false,0x100))
        val restored=Entry(id,"기존 위치 앱",0,false,TargetState.NOT_APPLIED,1,"demo","demo",false,settlingVerified=true)
        val m=UiModel(discovered=listOf(listedOn),entries=listOf(restored),candidates=listOf(snapshot.copy(fineFlags=0x80201)))
        assertTrue(m.leftOff(listedOn));assertTrue(m.canShow(listedOn));assertTrue(m.canSelect(listedOn))
        // Its record says the original was OFF: registering it again must not assume ON (Gemini/Codex review).
        assertFalse(m.assumesOn(listedOn))
        // And the other way round: an inventory that says OFF does not hide a latest ON read.
        assertFalse(UiModel(discovered=listOf(off),candidates=listOf(snapshot)).leftOff(off))
    }
    @Test fun appsNeedingReviewAreNotOffered(){
        val m=UiModel(discovered=listOf(off),entries=listOf(Entry(id,"기존 위치 앱",0,false,TargetState.NEEDS_REVIEW,1,"demo","demo",false)))
        assertTrue(m.leftOffApps.isEmpty())
    }
}
