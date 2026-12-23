package app.bluedotoff.core

import org.junit.Assert.*
import org.junit.Test

class SetupFlowTest {
    @Test fun watchNotificationsAreOptionalWithoutWirelessSetup(){
        for(shizuku in listOf(false,true)){
            val f=SetupFacts(pcStart=true,shizuku=shizuku,notificationResolved=false,wifiConnected=false,wireless=false)
            val p=SetupFlow.presentation(f)
            assertEquals(SetupStage.NOTIFICATION_PERMISSION,p.stage)
            assertEquals(SetupAction.NOTIFICATIONS,p.action)
            assertEquals("감시가 멈추면 알려드릴까요?",p.title)
            assertEquals("알림을 허용하지 않아도 연결할 수 있어요.",p.body)
            assertEquals(2,p.progress)
            assertTrue(SetupProgress.steps(f)[1].current)
            val done=f.copy(notificationResolved=true)
            assertEquals(SetupStage.DEVELOPER_OPTIONS_OFF,SetupFlow.stage(done.copy(developer=false)))
            assertEquals(if(shizuku)SetupStage.SHIZUKU_START else SetupStage.PC_START,SetupFlow.stage(done))
            assertEquals(SetupStage.VERIFYING,SetupFlow.stage(done.copy(pcHelper=true)))
            assertEquals(SetupStage.APPLICATION_SCOPE,SetupFlow.stage(done.copy(pcHelper=true,verified=true,applicationScopeResolved=false)))
            assertTrue(SetupProgress.steps(done)[1].complete)
        }
        val wifi=SetupFlow.presentation(SetupFacts(notificationResolved=false))
        assertTrue(wifi.body.contains("페어링 코드")&&wifi.body.contains("분할 화면"))
    }
    @Test fun optionalBatteryChoiceOnlyExtendsUsbSetupAfterManagement(){
        val f=SetupFacts(paired=true,verified=true,managementChoiceResolved=false,batteryChoiceRequired=true,batteryChoiceResolved=false,applicationScopeResolved=false,finalCheckResolved=false)
        assertEquals(SetupStage.AUTOMATIC_MANAGEMENT,stage(f))
        val usb=f.copy(managementChoiceResolved=true)
        val battery=SetupFlow.presentation(usb)
        assertEquals(SetupStage.BATTERY_OPTIMIZATION,battery.stage);assertEquals(10,battery.progress);assertEquals(12,battery.total)
        assertEquals(SetupAction.BATTERY_OPTIMIZATION,battery.action)
        val scope=usb.copy(batteryChoiceResolved=true)
        assertEquals(11,SetupFlow.presentation(scope).progress)
        assertEquals(12,SetupFlow.presentation(scope.copy(applicationScopeResolved=true)).progress)
        assertEquals(SetupStage.READY,stage(scope.copy(applicationScopeResolved=true,finalCheckResolved=true)))
        val wireless=usb.copy(batteryChoiceRequired=false)
        assertEquals(SetupStage.APPLICATION_SCOPE,stage(wireless));assertEquals(10,SetupFlow.presentation(wireless).progress);assertEquals(11,SetupFlow.presentation(wireless).total)
    }
    @Test fun usbProgressIncludesOptionalChoiceAndNeverMarksFutureStepsCurrent(){
        val f=SetupFacts(paired=true,verified=true,batteryChoiceRequired=true,batteryChoiceResolved=false,applicationScopeResolved=false,finalCheckResolved=false)
        val steps=SetupProgress.steps(f)
        assertEquals(12,steps.size);assertEquals(listOf(10),steps.filter{it.current}.map{it.number})
        assertFalse(steps[9].complete);assertFalse(steps[10].complete)
        assertTrue(SetupProgress.steps(f.copy(batteryChoiceResolved=true))[9].complete)
        assertEquals(11,SetupProgress.steps(f.copy(batteryChoiceRequired=false)).size)
        assertFalse(SetupFlow.presentation(f.copy(managementChoiceResolved=false)).body.contains("권장"))
    }
    @Test fun recommendationRequiresVerificationAndAnUnresolvedFirstRunChoice(){
        val f=SetupFacts(paired=true,managementChoiceResolved=false)
        assertEquals(SetupStage.CONNECTING,SetupFlow.stage(f))
        assertEquals(SetupStage.AUTOMATIC_MANAGEMENT,SetupFlow.stage(f.copy(verified=true)))
        assertEquals(SetupStage.ENABLING_MANAGEMENT,SetupFlow.stage(f.copy(verified=true,managing=true)))
        assertEquals(SetupStage.READY,SetupFlow.stage(f.copy(verified=true,managementChoiceResolved=true)))
        assertEquals(SetupStage.AUTOMATIC_MANAGEMENT,SetupFlow.stage(f.copy(verified=true,wireless=false,completedOffline=true)))
    }
    private fun stage(f:SetupFacts)=SetupFlow.stage(f)
    /** 1.2.1 PC start: no Wi-Fi, wireless debugging, pairing or management steps; its own 7 numbered steps. */
    @Test fun pcStartSkipsTheWirelessStepsAndCountsItsOwn(){
        val f=SetupFacts(wifiConnected=false,wireless=false,nearbyResolved=false,managementChoiceResolved=false,applicationScopeResolved=false,pcStart=true)
        assertEquals(SetupStage.PC_START,stage(f));SetupFlow.presentation(f).let{assertEquals(4,it.progress);assertEquals(7,it.total);assertEquals(SetupAction.NONE,it.action)}
        assertEquals(SetupStage.DEVELOPER_OPTIONS_OFF,stage(f.copy(developer=false,pcHelper=true)))
        assertEquals(SetupStage.VERIFYING,stage(f.copy(pcHelper=true)))
        assertEquals(SetupStage.CONNECTION_RECOVERY,stage(f.copy(pcHelper=true,error=SetupStage.CONNECTION_RECOVERY)))
        // Codex R5: the PC user is not told to re-pair; the way out is the PC command after a restart.
        SetupFlow.presentation(f.copy(pcHelper=true,error=SetupStage.CONNECTION_RECOVERY)).body.let{assertFalse(it.contains("페어링"));assertTrue(it.contains("PC에서 시작 명령을 다시 실행"))}
        val verified=f.copy(pcHelper=true,verified=true)
        assertEquals(SetupStage.APPLICATION_SCOPE,stage(verified));assertEquals(6,SetupFlow.presentation(verified).progress)
        assertEquals(SetupStage.READY,stage(verified.copy(applicationScopeResolved=true)))
        val steps=SetupProgress.steps(verified)
        assertEquals(SetupProgress.pcLabels,steps.map{it.label});assertEquals(listOf(6),steps.filter{it.current}.map{it.number})
        assertTrue(steps.take(5).all{it.complete})
        val battery=verified.copy(batteryChoiceRequired=true,batteryChoiceResolved=false)
        assertEquals(SetupStage.BATTERY_OPTIMIZATION,stage(battery));SetupFlow.presentation(battery).let{assertEquals(6,it.progress);assertEquals(8,it.total)}
        assertEquals("배터리 사용 제한 해제",SetupProgress.steps(battery)[5].label)
    }
    /** 1.3.6 (issue #10): an installed Shizuku is offered once after the developer step; choosing it is PC start with
     *  Shizuku as the starter (same 7 steps, own step 4), declining keeps the Wi-Fi steps. */
    @Test fun shizukuIsOfferedThenRunsThePcStartSteps(){
        val offer=SetupFacts(wifiConnected=false,wireless=false,shizukuOffer=true)
        assertEquals(SetupStage.SHIZUKU_OFFER,stage(offer));SetupFlow.presentation(offer).let{assertEquals(SetupAction.SHIZUKU,it.action);assertEquals(4,it.progress);assertEquals(11,it.total)}
        assertEquals(SetupStage.DEVELOPER_OPTIONS_OFF,stage(offer.copy(developer=false)))
        assertEquals(SetupStage.WIFI_NOT_CONNECTED,stage(offer.copy(shizukuOffer=false)))
        val chosen=SetupFacts(wifiConnected=false,wireless=false,applicationScopeResolved=false,pcStart=true,shizuku=true)
        assertEquals(SetupStage.SHIZUKU_START,stage(chosen));SetupFlow.presentation(chosen).let{assertEquals(4,it.progress);assertEquals(7,it.total)}
        assertEquals(SetupStage.SHIZUKU_START,stage(chosen.copy(shizukuOffer=true)))
        assertEquals(SetupStage.VERIFYING,stage(chosen.copy(pcHelper=true)))
        SetupFlow.presentation(chosen.copy(pcHelper=true,error=SetupStage.CONNECTION_RECOVERY)).body.let{assertFalse(it.contains("PC"));assertTrue(it.contains("Shizuku"))}
        val verified=chosen.copy(pcHelper=true,verified=true)
        assertEquals(SetupStage.APPLICATION_SCOPE,stage(verified))
        assertEquals("Shizuku로 시작",SetupProgress.steps(verified)[3].label);assertEquals(7,SetupProgress.steps(verified).size)
        assertEquals("Shizuku로 시작",SetupProgress.steps(verified.copy(batteryChoiceRequired=true,batteryChoiceResolved=false))[3].label)
    }
    @Test fun autoBlockerExplainsTheGreyedOutWirelessSwitch(){
        val blocked=SetupFlow.presentation(SetupFacts(paired=true,wireless=false,autoBlocked=true))
        assertEquals(SetupStage.WIRELESS_DEBUGGING_OFF,blocked.stage);assertEquals(SetupAction.SECURITY_SETTINGS,blocked.action);assertTrue(blocked.title.contains("자동 차단"))
        // Without a refused write the app cannot know; the normal step still names Auto Blocker for a greyed-out switch.
        val normal=SetupFlow.presentation(SetupFacts(paired=true,wireless=false))
        assertEquals(SetupAction.WIRELESS_SETTINGS,normal.action);assertTrue(normal.body.contains("자동 차단"))
    }
    @Test fun firstUseHasOneNextAction(){val p=SetupFlow.presentation(SetupFacts(welcomed=false,notificationResolved=false,developer=false,wireless=false));assertEquals(SetupStage.WELCOME,p.stage);assertEquals(SetupAction.START,p.action)}
    @Test fun notificationIsExplainedBeforeSettings(){assertEquals(SetupStage.NOTIFICATION_PERMISSION,stage(SetupFacts(notificationResolved=false,developer=false)))}
    @Test fun grantedOrDeclinedNotificationsBothProceed(){assertEquals(SetupStage.DEVELOPER_OPTIONS_OFF,stage(SetupFacts(notificationResolved=true,developer=false)))}
    @Test fun developerResumeSkipsCompletedStep(){assertEquals(SetupStage.WIRELESS_DEBUGGING_OFF,stage(SetupFacts(wireless=false)))}
    @Test fun pairedWirelessOffNeverRequestsNewCode(){val p=SetupFlow.presentation(SetupFacts(paired=true,wireless=false));assertEquals(SetupAction.WIRELESS_SETTINGS,p.action);assertTrue(p.body.contains("다시 입력할 필요가 없어요"))}
    @Test fun pairedUserSkipsUnansweredNotificationOffer(){assertEquals(SetupStage.CONNECTING,stage(SetupFacts(paired=true,notificationResolved=false)))}
    @Test fun nearbyIsOnlyRequestedForNewPairing(){assertEquals(SetupStage.NEARBY_PERMISSION,stage(SetupFacts(nearbyResolved=false)));assertEquals(SetupStage.CONNECTING,stage(SetupFacts(paired=true,nearbyResolved=false)))}
    @Test fun noAdvertisementCannotOfferCodeReply(){val f=SetupFacts(sessionStarted=true);assertEquals(SetupStage.WAIT_FOR_PAIRING_ADVERTISEMENT,stage(f));assertEquals(PairNotice.CODE,PairNoticePolicy.desired(stage(f),true))}
    @Test fun advertisementReplacesGuideWithCode(){val f=SetupFacts(sessionStarted=true,pairAdvertisement=true);assertEquals(SetupStage.PAIRING_NOTIFICATION_READY,stage(f));assertEquals(PairNotice.CODE,PairNoticePolicy.desired(stage(f),true))}
    @Test fun disappearanceKeepsTheCodePrompt(){assertEquals(PairNotice.CODE,PairNoticePolicy.desired(stage(SetupFacts(sessionStarted=true,pairAdvertisement=false)),true))}
    @Test fun deniedNotificationNeverBlocksFacts(){val f=SetupFacts(sessionStarted=true,pairAdvertisement=true);assertEquals(SetupStage.PAIRING_NOTIFICATION_READY,stage(f));assertEquals(PairNotice.NONE,PairNoticePolicy.desired(stage(f),false))}
    @Test fun inFlightPairingDoesNotDependOnAdvertisement(){assertEquals(SetupStage.PAIRING,stage(SetupFacts(pairing=true,pairAdvertisement=false)))}
    @Test fun pairingAndSuccessLeaveNoNotification(){for(s in listOf(SetupStage.PAIRING,SetupStage.CONNECTING,SetupStage.VERIFYING,SetupStage.READY,SetupStage.SESSION_EXPIRED))assertEquals(PairNotice.NONE,PairNoticePolicy.desired(s,true))}
    @Test fun connectionMustBeFreshlyVerified(){assertEquals(SetupStage.CONNECTING,stage(SetupFacts(paired=true)));assertEquals(SetupStage.READY,stage(SetupFacts(paired=true,verified=true)))}
    @Test fun expiredSessionNeedsExplicitResume(){val p=SetupFlow.presentation(SetupFacts(paired=true,error=SetupStage.SESSION_EXPIRED));assertEquals(SetupAction.RESUME,p.action)}
    @Test fun lossOfWirelessOverridesCachedReady(){assertEquals(SetupStage.WIRELESS_DEBUGGING_OFF,stage(SetupFacts(paired=true,verified=true,wireless=false)))}
    @Test fun authorizationUncertaintyUsesConservativeWords(){val p=SetupFlow.presentation(SetupFacts(paired=true,error=SetupStage.CONNECTION_RECOVERY));assertEquals(SetupAction.RETRY_CONNECTION,p.action);assertTrue(p.body.contains("수 있어요"));assertFalse(p.body.contains("해제되었습니다"))}
    @Test fun wrongCodeHasPlainRetryAction(){val p=SetupFlow.presentation(SetupFacts(error=SetupStage.PAIRING_RETRY));assertEquals(SetupAction.RETRY_PAIRING,p.action);assertTrue(p.body.contains("새 코드"))}
    @Test fun explicitRepairDoesNotRequireDeletingExistingKey(){assertEquals(SetupStage.WAIT_FOR_PAIRING_ADVERTISEMENT,stage(SetupFacts(paired=true,forcePairing=true,sessionStarted=true)))}
    @Test fun readyCannotBeRestoredFromAUiStepNumber(){assertEquals(SetupStage.DEVELOPER_OPTIONS_OFF,stage(SetupFacts(paired=true,verified=true,developer=false)))}
    @Test fun allRecoverableErrorsProvideNextAction(){for(s in listOf(SetupStage.PAIRING_RETRY,SetupStage.CONNECTION_RECOVERY,SetupStage.DISCOVERY_RECOVERY,SetupStage.SESSION_EXPIRED))assertNotEquals(SetupAction.NONE,SetupFlow.presentation(SetupFacts(error=s)).action)}
    @Test fun noviceCopyContainsNoTransportDetails(){for(s in SetupStage.entries){val p=SetupFlow.presentation(SetupFacts(error=s));for(word in listOf("TLS","mDNS","Binder","SELinux","ABI","AppOps","host key"))assertFalse(p.title.contains(word)||p.body.contains(word))}}
    @Test fun nearbyPermissionPrecedesWirelessEvenWhenWirelessIsAlreadyOn(){
        for(wireless in listOf(false,true))assertEquals(SetupStage.NEARBY_PERMISSION,stage(SetupFacts(wireless=wireless,nearbyResolved=false)))
        assertEquals(SetupStage.WIRELESS_DEBUGGING_OFF,stage(SetupFacts(wireless=false,nearbyResolved=true)))
    }
    @Test fun finalCheckFollowsBothExplicitChoicesAndCannotBeSkippedByPairing(){
        val f=SetupFacts(paired=true,verified=true,managementChoiceResolved=false,applicationScopeResolved=false,finalCheckResolved=false)
        assertEquals(SetupStage.AUTOMATIC_MANAGEMENT,stage(f))
        assertEquals(SetupStage.APPLICATION_SCOPE,stage(f.copy(managementChoiceResolved=true)))
        assertEquals(SetupStage.FINAL_CHECK,stage(f.copy(managementChoiceResolved=true,applicationScopeResolved=true)))
        assertEquals(SetupStage.READY,stage(f.copy(managementChoiceResolved=true,applicationScopeResolved=true,finalCheckResolved=true)))
    }
    @Test fun skippedWifiHasActualCompletionButUnresolvedPermissionDoesNot(){
        val steps=SetupProgress.steps(SetupFacts(wireless=false,nearbyResolved=false))
        assertTrue(steps.single{it.number==4}.complete)
        assertTrue(steps.single{it.number==5}.current)
        assertFalse(steps.single{it.number==5}.complete)
        assertFalse(steps.single{it.number==6}.complete)
        assertEquals(11,steps.size)
    }
    @Test fun pairingIsNotEvidenceOfAnOsChangeOrExistingRecords(){
        for(pc in listOf(false,true))for(paired in listOf(false,true)){
            val f=SetupFacts(supported=true,paired=paired,pcStart=pc,pcHelper=pc,error=SetupStage.UNSUPPORTED)
            val p=SetupFlow.presentation(f)
            assertEquals(SetupStage.UNSUPPORTED,p.stage)
            assertTrue("삭제" in p.body && "데이터" in p.body)
            assertFalse("업데이트" in p.title+p.body)
        }
        assertTrue("One UI" in SetupFlow.presentation(SetupFacts(supported=false)).body)
    }
    @Test fun timeoutDoesNotAssumeACodeWasShown(){
        val p=SetupFlow.presentation(SetupFacts(wireless=false,error=SetupStage.SESSION_EXPIRED))
        assertEquals(SetupAction.RESUME,p.action)
        assertTrue(p.button in p.body && "코드" !in p.body)
    }
}
