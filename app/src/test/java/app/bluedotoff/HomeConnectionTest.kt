package app.bluedotoff

import app.bluedotoff.core.Entry
import app.bluedotoff.core.Identity
import app.bluedotoff.core.SetupFlow
import app.bluedotoff.core.TargetState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=android.app.Application::class)
class HomeConnectionTest {
    private val row=Entry(Identity("fixture.home",0,10001,listOf("fixture"),1,1,1),
        "Fixture",256,true,TargetState.APPLIED,1,"os","boot",true,settlingVerified=true)
    private val offline=UiModel(gate=Gate.READY,entries=listOf(row),paired=true,scopeResolved=true,
        connected=false,usbDebugging=true,wifiConnected=false,autoPermission=true,autoManagement=true)
    @Test fun onlyOfferWifiWhenItCanHelp() {
        assertEquals(HomeConnection.WIFI,offline.homeConnection())
        assertEquals(HomeConnection.WIFI,offline.copy(autoReapply=false).homeConnection())
        assertEquals(HomeConnection.WIFI,offline.copy(autoManagement=false,wirelessDebugging=true).homeConnection())
        listOf(offline.copy(paired=false),offline.copy(autoPermission=false),
            offline.copy(autoManagement=false),offline.copy(entries=emptyList()),offline.copy(scopePending=true),
            offline.copy(scopeResolved=false),offline.copy(scopePreview=true),offline.copy(entries=listOf(row.copy(enabled=false))),
            offline.copy(compatibility="개발자 옵션을 켜주세요.")).forEach {
            assertNotEquals(HomeConnection.WIFI,it.homeConnection())
        }
    }
    @Test fun liveHelperAndCurrentConnectionWinEvenWithoutWifi() {
        listOf(offline.copy(connected=true),offline.copy(watchRunning=true),
            offline.copy(backgroundWatch=true,watchRunning=true),
            offline.copy(pcOnly=true,connected=true),offline.copy(shizuku=true,connected=true)).forEach {
            assertEquals(HomeConnection.NONE,it.homeConnection())
        }
    }
    @Test fun keepTheChosenMethod() {
        assertEquals(HomeConnection.PC,offline.copy(pcOnly=true).homeConnection())
        assertEquals(HomeConnection.SHIZUKU,offline.copy(pcOnly=true,shizuku=true,shizukuInstalled=true).homeConnection())
        assertEquals(HomeConnection.SETUP,offline.copy(shizuku=true).homeConnection())
        assertEquals(HomeConnection.DEBUGGING,offline.copy(autoManagement=false,wifiConnected=true,
            compatibility="무선 디버깅을 켜주세요.").homeConnection())
        assertEquals(HomeConnection.RETRY,offline.copy(wifiConnected=true,automaticReady=true,lastCheckFailed=true).homeConnection())
    }
    @Test fun preserveExistingSecurityAndProgressControls() {
        listOf(offline.copy(pairingExpired=true),offline.copy(journalProblem=true),
            offline.copy(compatibility=SetupFlow.OS_CHANGED),offline.copy(rechecking=true),
            offline.copy(readRetrying=true),offline.copy(checkingRegistered=true),
            offline.copy(busy=true),offline.copy(watchStarting=true),
            offline.copy(backgroundWatch=true,usbDebugging=false),
            offline.copy(backgroundWatch=true,pcOnly=true),offline.copy(backgroundWatch=true,shizuku=true)).forEach {
            assertEquals(HomeConnection.NONE,it.homeConnection())
        }
    }
    @Test fun neverClaimAnIncompleteOrInterruptedReadIsCurrent() {
        assertTrue(HomeOverview(offline).previous)
        assertTrue(HomeOverview(offline.copy(connected=true)).previous)
        listOf(offline.copy(journalProblem=true),offline.copy(readRetryInterrupted=true),
            offline.copy(lastCheckFailed=true),offline.copy(rechecking=true),offline.copy(busy=true),
            offline.copy(entries=listOf(row.copy(settlingVerified=false))),
            offline.copy(entries=listOf(row.copy(restoreRequested=true))),
            offline.copy(entries=listOf(row.copy(state=TargetState.NEEDS_REAPPLY_UPDATE))),
            offline.copy(pendingReadPackages=setOf(row.identity.packageName))).forEach{
            val overview=HomeOverview(it)
            assertFalse(overview.current);assertFalse(overview.previous)
        }
    }
}
