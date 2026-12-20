package app.bluedotoff

import app.bluedotoff.core.TargetState

/** Uses observed events, never infers which app put a dot on the physical display. */
internal object HistoryInsights {
    fun status(m:UiModel,pkg:String):String {
        if(m.journalProblem)return "기록을 읽을 수 없어요. 잠시 후 다시 확인해 주세요."
        val matches=m.entries.filter{it.identity.userId==0 && it.identity.packageName==pkg}
        if(matches.size>1)return "현재 상태를 다시 확인해 주세요."
        val e=matches.singleOrNull()
            ?:return "아직 등록하지 않은 앱이에요."
        return when {
            e.managementExcluded -> "이 앱은 관리에서 제외했어요."
            !e.enabled -> "아직 등록하지 않은 앱이에요."
            e.locationRetired || e.state==TargetState.MISSING_TARGET -> "이 앱은 직접 확인이 필요해요."
            e.restoreRequested -> "이 앱은 복원을 요청해서 자동으로 다시 숨기지 않아요."
            pkg in m.pendingReadPackages || m.lastCheckFailed -> "현재 상태를 다시 확인해 주세요."
            e.needsReapply -> "다시 적용할 수 있는지 확인해 주세요."
            e.state==TargetState.APPLIED && e.settlingVerified -> "마지막 확인 때는 숨겨져 있었어요."
            else -> "이 앱은 직접 확인이 필요해요."
        }
    }
    fun showWatch(m:UiModel,pkg:String):Boolean {
        if(m.journalProblem || m.lastCheckFailed || pkg in m.pendingReadPackages)return false
        val e=m.entries.singleOrNull{it.identity.userId==0 && it.identity.packageName==pkg}?:return false
        return e.enabled && !e.managementExcluded && !e.restoreRequested && !e.locationRetired &&
            (e.needsReapply || e.state==TargetState.APPLIED && e.settlingVerified)
    }
    fun watch(m:UiModel):String=when {
        !m.backgroundWatch -> "감시가 꺼져 있어요."
        m.watchRunning -> "감시가 연결되어 있어요."
        m.watchStarting -> "감시 연결을 확인하고 있어요."
        !m.watchDebuggingReady -> "아직 감시 연결을 확인하지 못했어요."
        m.shizuku -> m.shizukuIssue.ifBlank{"아직 감시 연결을 확인하지 못했어요."}
        m.pcOnly -> "PC에서 감시를 다시 시작해 주세요."
        !m.wifiConnected && m.autoManagement && m.autoPermission -> "감시를 다시 시작하려면 Wi-Fi에 연결해 주세요."
        else -> "아직 감시 연결을 확인하지 못했어요."
    }
    fun last(rows:List<ReapplyHistoryItem>,pkg:String,now:Long):ReapplyHistoryItem? {
        val events=rows.filter{it.packageName==pkg && it.at in 1..now}
        val action=events.filter{it.rewrote || !it.success}.maxByOrNull{it.at}
        // A successful verification can supersede a failure. It never counts as a new hide.
        return if(action?.success==true)action else events.maxByOrNull{it.at}
    }
    fun message(row:ReapplyHistoryItem?):String=when {
        row==null -> "확인된 기록이 없어요."
        !row.success -> "최근 다시 숨기지 못한 기록이 있어요."
        !row.rewrote -> "마지막 확인을 마쳤어요."
        row.source==ReapplySource.APP_OPEN -> "앱을 열면서 다시 숨겼어요."
        row.source==ReapplySource.MANUAL -> "직접 다시 숨겼어요."
        else -> "최근 자동으로 다시 숨겼어요."
    }
}
