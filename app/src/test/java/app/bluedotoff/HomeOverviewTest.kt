package app.bluedotoff

import android.content.Context
import android.content.pm.PackageInfo
import app.bluedotoff.core.Entry
import app.bluedotoff.core.Identity
import app.bluedotoff.core.TargetState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=android.app.Application::class)
class HomeOverviewTest {
    private fun entry(name:String,state:TargetState=TargetState.APPLIED) =
        Entry(Identity(name,0,10001,listOf("demo"),1,1,1),name,256,true,state,1,"demo","demo",true,settlingVerified=state==TargetState.APPLIED)
    private val all=(1..216).map{entry("demo.$it")}
    private val base=UiModel(gate=Gate.READY,entries=all,connected=true,freshPackages=all.map{it.identity.packageName}.toSet())

    @Test fun aContradictoryDetailReadIsStillAWarningAfterDisconnectionOnlyForThatEvidence(){
        val e=all.first()
        val seen=app.bluedotoff.core.Snapshot(e.identity,"demo",listOf("demo.1"),
            true,true,true,false,0x100,0,0,4,4,false,singletonVerified=true)
        val model=base.withDetailRead(seen)
        val offline=model.copy(connected=false,freshPackages=emptySet())
        for(m in listOf(model,offline)) {
            val h=HomeOverview(m)
            assertEquals(215,h.confirmed)
            assertTrue(h.keepWhenFolded(e))
            assertFalse(h.previous)
            assertEquals("확인 필요",h.status(e))
            assertTrue(m.reapplyEntries.isEmpty())
            assertEquals(base.entries,m.entries)
        }
        assertEquals(216,HomeOverview(offline.withDetailRead(seen.copy(fineFlags=0))).confirmed)
        val replacement=e.copy(identity=e.identity.copy(versionCode=2))
        assertEquals(216,HomeOverview(offline.copy(entries=listOf(replacement)+all.drop(1))).confirmed)
    }

    @Test fun cachedUpdateDoesNotClaimTheAppIsStillVisible(){
        val update=entry("demo.1",TargetState.NEEDS_REAPPLY_UPDATE)
        val present=base.copy(entries=listOf(update)+all.drop(1))
        val offline=HomeOverview(present.copy(connected=false))
        assertEquals("다시 확인할 앱이 있어요",offline.headline)
        assertEquals("다시 확인할 앱 1개",offline.manualLabel)
        assertEquals("지난 확인 때 재적용 필요",offline.status(update))
        assertEquals(215,offline.confirmed)
        assertEquals("지난 확인 때 재적용 필요",HomeOverview(present.copy(lastCheckFailed=true)).status(update))
        assertEquals("지난 확인 때 재적용 필요",HomeOverview(present.copy(freshPackages=setOf("demo.2"))).status(update))
        assertEquals("다시 확인할 앱 1개",HomeOverview(present.copy(freshPackages=setOf("demo.2"))).manualLabel)
        assertEquals("다시 적용할 앱 1개",HomeOverview(present.copy(freshPackages=setOf("demo.1"))).manualLabel)
        assertEquals("업데이트 · 재적용 필요",HomeOverview(present.copy(freshPackages=setOf("demo.1"))).status(update))
        assertEquals("다시 적용할 앱 1개",HomeOverview(present).manualLabel)
    }
    @Test fun aReviewCanOnlyConfirmItsOwnUnchangedRowOnTheSameConnection(){
        val e=all.first().copy(state=TargetState.NEEDS_REAPPLY_UPDATE)
        val now=app.bluedotoff.core.Snapshot(e.identity.copy(versionCode=2),"demo",listOf("demo.1"),
            true,true,true,false,0x200,0x300,0,4,4,false,singletonVerified=true)
        val m=base.copy(entries=listOf(e)+all.drop(1),hiddenAtReview=mapOf(e to now),freshPackages=emptySet())
        val h=HomeOverview(m)
        assertEquals(0,h.manual);assertEquals(216,h.confirmed)
        assertFalse(h.current);assertEquals("숨김 확인",h.status(e))
        val remainder=m.copy(freshPackages=base.freshPackages-"demo.1")
        assertEquals("모두 숨겨졌어요",HomeOverview(remainder).headline)
        assertTrue(HomeOverview(remainder).current)
        assertFalse(HomeOverview(remainder).previous)
        assertFalse(HomeOverview(remainder.copy(readRetryInterrupted=true)).current)
        assertFalse(HomeOverview(remainder.copy(lastCheckFailed=true)).current)
        assertFalse(HomeOverview(remainder.copy(connected=false)).current)
        assertFalse(HomeOverview(remainder.copy(hiddenAtReview=mapOf(e to now.copy(fineFlags=0x300)))).current)
        val replaced=now.copy(identity=now.identity.copy(firstInstallTime=77))
        assertFalse(HomeOverview(remainder.copy(hiddenAtReview=mapOf(e to replaced))).current)
        assertFalse(HomeOverview(remainder.copy(candidates=listOf(now.copy(fineFlags=0x300)),
            freshPackages=base.freshPackages)).confirmed==216)
        assertEquals(1,HomeOverview(m.copy(connected=false)).manual)
        assertEquals(1,HomeOverview(m.copy(entries=listOf(e.copy(managementRevision=1)))).manual)
        assertEquals(1,HomeOverview(m.copy(entries=listOf(e.copy(restoreRequested=true)))).direct.size)
        assertEquals(1,m.reapplyCount)
        val checked=m.copy(freshPackages=setOf("demo.1"))
        assertEquals(m.hiddenAtReview,checked.retainedReviewEvidence(emptySet(),listOf(now)))
        assertTrue(checked.retainedReviewEvidence(emptySet(),listOf(now.copy(fineFlags=0x300))).isEmpty())
        assertTrue(checked.retainedReviewEvidence(emptySet(),listOf(now.copy(identity=e.identity))).isEmpty())
        assertTrue(m.retainedReviewEvidence(emptySet(),listOf(now)).isEmpty())
    }
    @Test fun pendingReadsAreNeitherHiddenNorManual(){
        val m=base.copy(pendingReadPackages=setOf("demo.1","demo.2","demo.3","gone"))
        val h=HomeOverview(m)
        assertEquals(213,h.confirmed);assertEquals(3,h.waiting);assertEquals(0,h.manual)
        assertEquals("등록한 216개 중 213개 숨김 확인",h.summary)
        assertEquals("자동 확인 중",h.status(all.first()))
        assertEquals("앱 3개를 확인하고 있어요",h.headline)
        assertEquals("모두 숨겨졌어요",HomeOverview(base).headline)
    }
    @Test fun protectionWinsOverStaleTicketsAndKeepsUnrelatedAction(){
        val locked=entry("lock",TargetState.FAILED_ROLLBACK)
        val m=base.copy(entries=listOf(locked,entry("manual",TargetState.NEEDS_REAPPLY_BOOT),
            entry("wait",TargetState.NEEDS_REAPPLY_UPDATE),entry("ok"),
            entry("excluded").copy(managementExcluded=true),entry("gone",TargetState.MISSING_TARGET)),
            pendingReadPackages=setOf("wait","lock","gone","excluded"))
        val h=HomeOverview(m)
        assertEquals(4,h.total);assertEquals(1,h.confirmed);assertEquals(1,h.waiting)
        assertEquals(listOf(locked),h.direct);assertEquals("변경 잠금",h.status(locked))
        assertEquals(1,h.manual);assertEquals(listOf("manual"),m.reapplyTargetPackages)
        assertEquals("앱 1개를 확인해 주세요",h.headline)
        assertEquals(2,HomeOverview(m.copy(pendingReadPackages=emptySet())).manual)
    }
    @Test fun foregroundRetryDoesNotAnnounceAnActionOrAssumePerAppCounts(){
        val m=base.copy(entries=listOf(entry("boot",TargetState.NEEDS_REAPPLY_BOOT)),readRetrying=true)
        assertEquals(0,HomeOverview(m).manual);assertEquals(0,HomeOverview(m).waiting)
        val unknown=entry("unknown",TargetState.SHIZUKU_REQUIRED)
        val locked=entry("lock",TargetState.FAILED_ROLLBACK)
        val mixed=m.copy(entries=m.entries+unknown+locked)
        assertEquals(listOf(locked),HomeOverview(mixed).direct)
        assertEquals(listOf(unknown,locked),HomeOverview(mixed.copy(readRetrying=false)).direct)
        assertEquals(1,HomeOverview(m.copy(readRetrying=false)).manual)
        assertEquals(0,HomeOverview(m.copy(readRetrying=false,autoReapplying=true)).manual)
    }
    @Test fun noCurrentSuccessFromSavedOrInterruptedOrBrokenState(){
        for(m in listOf(base.copy(connected=false),base.copy(freshPackages=emptySet()),base.copy(readRetryInterrupted=true),
                base.copy(lastCheckFailed=true),base.copy(readRetrying=true),base.copy(rechecking=true),base.copy(checkingRegistered=true))){
            val h=HomeOverview(m);assertFalse(h.current);assertNotEquals("모두 숨겨졌어요",h.headline)
        }
        val bad=HomeOverview(base.copy(journalProblem=true))
        assertNull(bad.summary);assertEquals(0,bad.confirmed);assertEquals("복원 기록을 확인하지 못했어요",bad.headline)
    }
    @Test fun noLiveCountWhenOnlyNonAppliedTargetsWereNotRead() {
        val returned=all.first().copy(state=TargetState.NEEDS_REAPPLY_POLICY)
        val empty=HomeOverview(base.copy(entries=listOf(returned),freshPackages=emptySet()))
        assertFalse(empty.current)
        assertEquals("마지막 확인 때 0개 숨김",empty.summary)
        val partial=HomeOverview(base.copy(entries=listOf(returned,all.last()),freshPackages=setOf("demo.216")))
        assertFalse(partial.current)
        assertEquals("마지막 확인 때 1개 숨김",partial.summary)
    }
    @Test fun lastAllRequiresCompleteSavedResultsAndNoFailure(){
        val offline=base.copy(connected=false,freshPackages=emptySet())
        assertEquals("지난번엔 모두 숨겨졌어요",HomeOverview(offline).headline)
        assertEquals("등록 앱 216개",HomeOverview(offline).summary)
        val checking=HomeOverview(base.copy(rechecking=true))
        assertEquals("확인 중",checking.headline)
        assertEquals("마지막 확인 때 216개 숨김",checking.summary)
        assertEquals("지난번엔 모두 숨겨졌어요",HomeOverview(base.copy(freshPackages=setOf("demo.1"))).headline)
        for(m in listOf(offline.copy(busy=true),offline.copy(lastCheckFailed=true),
            offline.copy(readRetryInterrupted=true),
            offline.copy(entries=all.dropLast(1)+all.last().copy(settlingVerified=false)))){
            assertNotEquals("지난번엔 모두 숨겨졌어요",HomeOverview(m).headline)
        }
        assertEquals("모두 숨겨졌어요",HomeOverview(base).headline)
    }
    @Test fun oneNoticePerActualUpgradeSurvivesRecreationAndKeepsWatchOff(){
        val app=RuntimeEnvironment.getApplication()
        val p=app.getSharedPreferences("ui-state",Context.MODE_PRIVATE)
        p.edit().clear().putBoolean("welcomed",true).putBoolean("backgroundWatch",false)
            .putInt("lastAppBuildSeen",BuildConfig.VERSION_CODE-1).commit()
        assertTrue(UpgradeNotice.onOpen(app,p))
        assertTrue(UpgradeNotice.onOpen(app,p))
        UpgradeNotice.dismiss(p)
        assertFalse(UpgradeNotice.onOpen(app,p));assertFalse(p.getBoolean("backgroundWatch",true))
        assertFalse(p.contains("autoReapply"))
    }
    @Test fun legacyUpgradeRequiresBothPriorSetupAndAnUpdatedPackage(){
        val app=RuntimeEnvironment.getApplication()
        val p=app.getSharedPreferences("ui-state",0)
        fun open(setup:Boolean,updated:Long):Boolean{
            val info=PackageInfo().apply{packageName=app.packageName;firstInstallTime=100;lastUpdateTime=updated}
            shadowOf(app.packageManager).installPackage(info)
            p.edit().clear().putBoolean("welcomed",setup).commit()
            return UpgradeNotice.onOpen(app,p)
        }
        assertFalse(open(false,200));assertFalse(open(true,100))
        assertTrue(open(true,200))
    }
}
