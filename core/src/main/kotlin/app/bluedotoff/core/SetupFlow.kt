package app.bluedotoff.core

/** Actual settings and a bounded live session determine the step. No persisted step number. */
enum class SetupStage {
    WELCOME, NOTIFICATION_PERMISSION, DEVELOPER_OPTIONS_OFF, WIFI_NOT_CONNECTED, WIRELESS_DEBUGGING_OFF,
    NEARBY_PERMISSION, GUIDE_PAIRING_CODE_PAGE, WAIT_FOR_PAIRING_ADVERTISEMENT,
    PAIRING_NOTIFICATION_READY, PAIRING, CONNECTING, VERIFYING, AUTOMATIC_MANAGEMENT, ENABLING_MANAGEMENT, APPLICATION_SCOPE, FINAL_CHECK, READY,
    PAIRING_RETRY, CONNECTION_RECOVERY, DISCOVERY_RECOVERY, SESSION_EXPIRED, UNSUPPORTED, BATTERY_OPTIMIZATION, PC_START, SHIZUKU_OFFER, SHIZUKU_START
}
enum class SetupAction { START, NOTIFICATIONS, DEVICE_INFO, WIFI_SETTINGS, WIRELESS_SETTINGS, NEARBY, AUTOMATIC_MANAGEMENT, APPLICATION_SCOPE, RETRY_PAIRING, RETRY_CONNECTION, CHOOSE_CONNECTION, RESUME, NONE, SECURITY_SETTINGS, BATTERY_OPTIMIZATION, SHIZUKU }
data class SetupFacts(
    val welcomed:Boolean=true, val notificationResolved:Boolean=true,
    val developer:Boolean=true, val wireless:Boolean=true, val supported:Boolean=true,
    val paired:Boolean=false, val nearbyResolved:Boolean=true, val sessionStarted:Boolean=false,
    val pairAdvertisement:Boolean=false, val pairing:Boolean=false, val connecting:Boolean=false,
    val verifying:Boolean=false, val verified:Boolean=false, val forcePairing:Boolean=false,
    val error:SetupStage?=null, val wifiConnected:Boolean=true, val completedOffline:Boolean=false,
    val managementChoiceResolved:Boolean=true, val managing:Boolean=false, val applicationScopeResolved:Boolean=true, val finalCheckResolved:Boolean=true,
    val autoBlocked:Boolean=false, val batteryChoiceRequired:Boolean=false, val batteryChoiceResolved:Boolean=true,
    /** 1.2.1: the user chose "PC로 시작" (no Wi-Fi), and a verified watch helper started from the PC is attached. */
    val pcStart:Boolean=false, val pcHelper:Boolean=false,
    /** 1.3.6 (issue #10): Shizuku is installed and the user has not answered the offer yet; [shizuku]: the helper is
     *  started through Shizuku instead of a PC ([pcStart] is set too, so every other PC-start rule applies). */
    val shizukuOffer:Boolean=false, val shizuku:Boolean=false
)
data class SetupPresentation(val stage:SetupStage,val progress:Int,val title:String,val body:String,val action:SetupAction,val button:String="",val total:Int=11)
object SetupFlow {
    const val AUTO_BLOCKER_TITLE="보안 위험 자동 차단을 확인해 주세요"
    const val AUTO_BLOCKER_HINT="무선 디버깅을 켤 수 없어요. 보안 위험 자동 차단이 켜져 있다면 잠시 끈 뒤 bluedotOFF로 돌아와 주세요. 이미 꺼져 있다면 연결 설정을 확인해 주세요."
    private fun completed(f:SetupFacts)=when {
        f.managing->SetupStage.ENABLING_MANAGEMENT
        !f.managementChoiceResolved->SetupStage.AUTOMATIC_MANAGEMENT
        f.batteryChoiceRequired&&!f.batteryChoiceResolved->SetupStage.BATTERY_OPTIMIZATION
        !f.applicationScopeResolved->SetupStage.APPLICATION_SCOPE
        !f.finalCheckResolved->SetupStage.FINAL_CHECK
        else->SetupStage.READY
    }
    const val OS_CHANGED="이 휴대폰에서 확인한 구조와 달라져서, 안전을 위해 아무것도 바꾸지 않고 멈췄어요. 다시 페어링해도 해결되지 않아요. 숨긴 앱의 복원 기록은 그대로이니 앱 데이터를 지우거나 삭제하지 말고, bluedotOFF 업데이트를 기다려주세요."
    fun stage(f:SetupFacts):SetupStage=when {
        !f.supported->SetupStage.UNSUPPORTED
        !f.welcomed&&!f.paired->SetupStage.WELCOME
        !f.notificationResolved&&!f.paired->SetupStage.NOTIFICATION_PERMISSION
        !f.developer->SetupStage.DEVELOPER_OPTIONS_OFF
        // PC start: the helper comes from the PC, so Wi-Fi, wireless debugging, pairing and automatic management are skipped.
        f.pcStart->when {
            !f.pcHelper->if(f.shizuku)SetupStage.SHIZUKU_START else SetupStage.PC_START
            f.verifying||f.connecting->SetupStage.VERIFYING
            f.error!=null->f.error
            f.verified->completed(f.copy(managementChoiceResolved=true,managing=false))
            else->SetupStage.VERIFYING
        }
        f.shizukuOffer->SetupStage.SHIZUKU_OFFER
        !f.wifiConnected->SetupStage.WIFI_NOT_CONNECTED
        f.verified&&f.completedOffline&&f.paired->completed(f)
        !f.nearbyResolved&&(!f.paired||f.forcePairing)->SetupStage.NEARBY_PERMISSION
        f.error==SetupStage.SESSION_EXPIRED->SetupStage.SESSION_EXPIRED
        f.completedOffline&&f.paired&&f.error==SetupStage.CONNECTION_RECOVERY->SetupStage.CONNECTION_RECOVERY
        !f.wireless->SetupStage.WIRELESS_DEBUGGING_OFF
        f.pairing->SetupStage.PAIRING
        f.connecting->SetupStage.CONNECTING
        f.verifying->SetupStage.VERIFYING
        f.error!=null->f.error
        f.verified&&f.paired&&!f.forcePairing->completed(f)
        f.paired&&!f.forcePairing->SetupStage.CONNECTING
        !f.sessionStarted->SetupStage.GUIDE_PAIRING_CODE_PAGE
        f.pairAdvertisement->SetupStage.PAIRING_NOTIFICATION_READY
        else->SetupStage.WAIT_FOR_PAIRING_ADVERTISEMENT
    }
    fun presentation(f:SetupFacts):SetupPresentation {
        val s=stage(f)
        val extra=if(f.batteryChoiceRequired)1 else 0
        val p=when(s){
            SetupStage.WELCOME->SetupPresentation(s,1,"연결 준비","몇 가지 설정을 켜면 이 앱에서 바로 연결할 수 있어요.",SetupAction.START,"시작하기")
            SetupStage.NOTIFICATION_PERMISSION->if(f.pcStart)
                SetupPresentation(s,2,"감시가 멈추면 알려드릴까요?","알림을 허용하지 않아도 연결할 수 있어요.",SetupAction.NOTIFICATIONS,"알림 허용")
            else SetupPresentation(s,2,"알림을 켜면 연결이 쉬워요","알림에서 페어링 코드를 입력하고, 재부팅·업데이트 후 확인 안내를 받을 수 있어요. 알림 없이 연결하려면 분할 화면이 필요해요.",SetupAction.NOTIFICATIONS,"알림 허용")
            SetupStage.DEVELOPER_OPTIONS_OFF->SetupPresentation(s,3,"개발자 옵션을 켜주세요","휴대전화 정보에서 ‘소프트웨어 정보’를 열고 ‘빌드번호’를 7번 연속 누르세요. 돌아오면 다음 단계로 넘어가요.",SetupAction.DEVICE_INFO,"휴대전화 정보 열기")
            SetupStage.WIFI_NOT_CONNECTED->SetupPresentation(s,4,"Wi-Fi에 연결해주세요","Wi-Fi를 켜고 네트워크에 연결하세요. 연결되면 자동으로 다음 단계로 넘어가요.",SetupAction.WIFI_SETTINGS,"Wi-Fi 열기")
            SetupStage.WIRELESS_DEBUGGING_OFF->if(f.autoBlocked)SetupPresentation(s,6,AUTO_BLOCKER_TITLE,AUTO_BLOCKER_HINT,SetupAction.SECURITY_SETTINGS,"보안 설정 열기") else SetupPresentation(s,6,"무선 디버깅을 켜주세요",if(f.paired)"이미 페어링된 기기예요. 무선 디버깅만 켜면 코드를 다시 입력할 필요가 없어요. 버튼이 회색으로 잠겨 있으면 보안 위험 자동 차단을 꺼주세요." else "개발자 옵션에서 ‘무선 디버깅’을 켜주세요. 이어서 바로 페어링 코드 화면을 열어도 돼요. 버튼이 회색으로 잠겨 있으면 보안 위험 자동 차단을 꺼주세요.",SetupAction.WIRELESS_SETTINGS,"무선 디버깅 열기")
            SetupStage.NEARBY_PERMISSION->SetupPresentation(s,5,"근처 기기 권한을 허용해주세요","아래 버튼을 누르면 ‘근처에 있는 기기를 찾아 연결하고 기기 간 상대적 위치를 파악’하는 권한 창이 떠요. 그 창에서 ‘허용’을 눌러주세요. 이 휴대폰의 무선 연결을 찾는 데 사용해요.",SetupAction.NEARBY,"근처 기기 허용")
            SetupStage.GUIDE_PAIRING_CODE_PAGE,SetupStage.WAIT_FOR_PAIRING_ADVERTISEMENT->SetupPresentation(s,7,"‘페어링 코드로 기기 페어링’을 누르세요","코드 화면을 열어두세요. 준비되면 알림의 ‘코드 입력’에서 6자리 숫자를 입력하고 전송하세요.",SetupAction.WIRELESS_SETTINGS,"무선 디버깅 화면 열기")
            SetupStage.PAIRING_NOTIFICATION_READY->SetupPresentation(s,7,"페어링 코드를 입력하세요","설정의 코드 화면을 유지한 채 알림의 ‘코드 입력’을 누르세요. 입력 후 전송하면 자동으로 연결돼요.",SetupAction.NONE)
            SetupStage.PAIRING->SetupPresentation(s,7,"코드를 확인하고 있어요","잠시만 기다려주세요.",SetupAction.NONE)
            SetupStage.CONNECTING->SetupPresentation(s,8,"이 기기에 연결하고 있어요","저장된 연결 정보를 확인하고 있어요. 새 코드를 입력할 필요는 없어요.",SetupAction.NONE)
            SetupStage.VERIFYING->SetupPresentation(s,8,"기기와 앱을 확인하고 있어요","이 휴대폰에서 쓸 수 있는지와 앱의 원래 상태 기록을 먼저 확인해요. 적용 범위를 고른 뒤 전체 앱을 확인해요. 설정은 변경하지 않아요.",SetupAction.NONE)
            SetupStage.AUTOMATIC_MANAGEMENT->SetupPresentation(s,9,"연결 유지 방법을 골라주세요","숨김이 풀린 앱을 다시 숨기는 방법이에요. 나중에 설정에서 바꿀 수 있어요.",SetupAction.AUTOMATIC_MANAGEMENT,"① 앱을 켤 때만 적용")
            SetupStage.ENABLING_MANAGEMENT->SetupPresentation(s,9,"자동 관리를 준비하고 있어요","연결 종료까지 확인한 뒤 적용 범위를 선택해요. 잠시만 기다려주세요.",SetupAction.NONE)
            SetupStage.BATTERY_OPTIMIZATION->SetupPresentation(s,10,"배터리 사용 제한을 해제할까요?","화면이 꺼진 동안에도 감시가 덜 늦어지도록, 배터리 설정을 ‘제한 없음’으로 바꿀 수 있어요. 배터리 사용량이 늘 수 있어요. 필수 설정은 아니며, 나중에 설정에서도 바꿀 수 있어요.",SetupAction.BATTERY_OPTIMIZATION,"배터리 사용 제한 해제")
            SetupStage.APPLICATION_SCOPE->SetupPresentation(s,10+extra,"적용 범위를 선택해주세요","믿는 앱의 파란 위치 표시를 숨겨요. 나중에 설정에서 범위를 바꿀 수 있어요.",SetupAction.APPLICATION_SCOPE,"적용 범위 선택")
            SetupStage.FINAL_CHECK->SetupPresentation(s,11+extra,"마지막으로 기기와 앱을 확인해요","선택한 적용 범위로 앱의 위치 표시 상태를 확인해요. 설정은 변경하지 않아요.",SetupAction.NONE)
            SetupStage.READY->SetupPresentation(s,11+extra,"준비 완료","연결을 확인했어요.",SetupAction.NONE)
            SetupStage.PAIRING_RETRY->SetupPresentation(s,7,"새 페어링 코드를 열어주세요","코드가 맞지 않거나 시간이 만료됐어요. 새 코드 화면을 열고 다시 입력해주세요.",SetupAction.RETRY_PAIRING,"새 코드로 다시 연결")
            // PC start: re-pairing is not the way out (Codex R5); a second helper is refused while the first lives, hence the restart.
            SetupStage.CONNECTION_RECOVERY->SetupPresentation(s,8,"기기 연결을 다시 확인해주세요",if(f.shizuku)"Shizuku로 시작한 백그라운드 감시를 확인하지 못했어요. ‘연결 다시 확인’을 눌러주세요. 계속 안 되면 휴대폰을 다시 시작하고 Shizuku를 켠 뒤 이 화면을 다시 열어주세요." else if(f.pcStart)"PC에서 시작한 백그라운드 감시를 확인하지 못했어요. ‘연결 다시 확인’을 눌러주세요. 계속 안 되면 휴대폰을 다시 시작한 뒤 PC에서 시작 명령을 다시 실행해주세요." else "연결 승인이 해제됐거나 연결이 끊겼을 수 있어요. 다시 확인해도 연결되지 않으면 한 번만 다시 페어링해주세요.",SetupAction.RETRY_CONNECTION,"연결 다시 확인")
            SetupStage.DISCOVERY_RECOVERY->SetupPresentation(s,8,"이 기기의 연결을 선택해주세요","무선 디버깅이 켜져 있는지 확인한 뒤, 목록에서 이 휴대폰을 선택해주세요.",SetupAction.CHOOSE_CONNECTION,"연결할 기기 선택")
            SetupStage.SESSION_EXPIRED->SetupPresentation(s,7,"연결 준비가 잠시 중단됐어요","‘이어서 연결’을 누르면 다음 단계를 안내해요.",SetupAction.RESUME,"이어서 연결")
            // A phone that worked before (paired) and now fails the structure check was most likely updated: re-pairing
            // will not help, and the restore record must be kept.
            SetupStage.PC_START->SetupPresentation(s,4,"PC에서 bluedotOFF를 시작해주세요","Wi-Fi 없이 쓰려면 PC에서 명령을 한 번 실행해야 해요. 실행하면 이 화면이 자동으로 다음 단계로 넘어가요.",SetupAction.NONE)
            SetupStage.SHIZUKU_OFFER->SetupPresentation(s,4,"Shizuku로 연결할까요?","이 휴대폰에 Shizuku가 있어요. Shizuku로 백그라운드 감시를 시작할 수 있어요. 감시 중에는 USB 디버깅이나 무선 디버깅 중 하나를 켜 두세요. Shizuku가 켜져 있으면 bluedotOFF 업데이트 뒤에도 감시를 다시 시작해요.",SetupAction.SHIZUKU,"Shizuku로 연결")
            SetupStage.SHIZUKU_START->SetupPresentation(s,4,"Shizuku로 시작해요","Shizuku에서 bluedotOFF를 허용하면 백그라운드 감시를 시작해요. 시작하면 이 화면이 자동으로 다음 단계로 넘어가요.",SetupAction.NONE)
            SetupStage.UNSUPPORTED->SetupPresentation(s,3,"이 기기의 지원 여부를 확인할 수 없어요",
                if(f.supported)"지금은 연결할 수 없어요. 복원할 앱이 있다면 bluedotOFF를 삭제하거나 앱 데이터를 지우지 마세요."
                else "Samsung One UI 9 이상에서 지원 여부를 확인할 수 있어요. 대상 앱의 설정은 변경하지 않았어요.",SetupAction.NONE)
        }
        if(f.pcStart)return p.copy(progress=pcProgress(s,extra),total=7+extra)
        return p.copy(total=11+extra)
    }
    /** PC start's own step numbers (no Wi-Fi, wireless debugging, pairing or connection-method steps); [SetupProgress.pcLabels]. */
    private fun pcProgress(s:SetupStage,extra:Int)=when(s){
        SetupStage.WELCOME->1;SetupStage.NOTIFICATION_PERMISSION->2;SetupStage.DEVELOPER_OPTIONS_OFF->3;SetupStage.PC_START,SetupStage.SHIZUKU_START->4
        SetupStage.BATTERY_OPTIMIZATION->6;SetupStage.APPLICATION_SCOPE->6+extra;SetupStage.FINAL_CHECK,SetupStage.READY->7+extra
        else->5
    }
}

/** Notification replacement and removal are independent of whether permission was granted. */
enum class PairNotice { NONE, CODE }
object PairNoticePolicy {
    fun desired(stage:SetupStage,notifications:Boolean)=if(!notifications)PairNotice.NONE else when(stage){
        SetupStage.WAIT_FOR_PAIRING_ADVERTISEMENT,SetupStage.PAIRING_NOTIFICATION_READY->PairNotice.CODE
        else->PairNotice.NONE
    }
}

/** Completion comes from actual facts, never from the displayed step number. */
data class SetupStepStatus(val number:Int,val label:String,val complete:Boolean,val current:Boolean)
object SetupProgress {
    val labels=listOf("시작하기","알림 선택","개발자 옵션","Wi-Fi 연결","근처 기기 권한","무선 디버깅","페어링 코드 입력","기기와 앱 확인","연결 유지 방법","적용 범위","최종 기기 확인")
    val pcLabels=listOf("시작하기","알림 선택","개발자 옵션","PC로 시작","기기와 앱 확인","적용 범위","최종 기기 확인")
    fun labels(f:SetupFacts)=if(f.pcStart){(if(f.shizuku)pcLabels.take(3)+"Shizuku로 시작"+pcLabels.drop(4) else pcLabels).let{if(f.batteryChoiceRequired)it.take(5)+"배터리 사용 제한 해제"+it.drop(5) else it}}
        else if(f.batteryChoiceRequired)labels.take(9)+"배터리 사용 제한 해제"+labels.drop(9) else labels
    fun steps(f:SetupFacts):List<SetupStepStatus> {
        val current=SetupFlow.presentation(f).progress
        if(f.pcStart){
            val done=listOf(f.welcomed||f.paired,f.notificationResolved||f.paired,f.developer,f.pcHelper,f.verified,f.applicationScopeResolved,f.finalCheckResolved&&f.verified)
            val complete=if(f.batteryChoiceRequired)done.take(5)+f.batteryChoiceResolved+done.drop(5) else done
            return labels(f).mapIndexed{i,label->SetupStepStatus(i+1,label,complete[i],i+1==current&&SetupFlow.stage(f)!=SetupStage.READY)}
        }
        val done=listOf(f.welcomed||f.paired,f.notificationResolved||f.paired,f.developer,f.wifiConnected,
            f.nearbyResolved,f.wireless||(f.verified&&f.completedOffline),f.paired&&!f.forcePairing,
            f.verified,f.managementChoiceResolved,f.applicationScopeResolved,f.finalCheckResolved&&f.verified)
        val complete=if(f.batteryChoiceRequired)done.take(9)+f.batteryChoiceResolved+done.drop(9) else done
        return labels(f).mapIndexed{i,label->SetupStepStatus(i+1,label,complete[i],i+1==current&&SetupFlow.stage(f)!=SetupStage.READY)}
    }
}
