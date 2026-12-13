package app.bluedotoff

import app.bluedotoff.core.*

internal fun detailLockedRestore(model:UiModel,pkg:String,firmware:String?):LockedRestore.Request? {
    if(model.selected!=pkg||model.page!=Page.DETAIL||model.gate!=Gate.READY||model.loadingDetail||model.busy||!model.canOperate||pkg !in model.freshPackages)return null
    val entry=model.entries.lastOrNull{it.identity.packageName==pkg}?:return null
    val current=model.candidates.firstOrNull{it.identity.packageName==pkg}?:return null
    return if(LockedRestore.blocked(entry,current,firmware)==null)LockedRestore.Request(entry,current) else null
}

internal fun lockedRestoreExplanation(entry:Entry,current:Snapshot?,firmware:String?):String=when(LockedRestore.blocked(entry,current,firmware)) {
    null->"저장된 기록과 현재 상태를 비교했어요. 원래 표시 상태로 복원을 다시 시도할 수 있어요."
    LockedRestore.Block.READ_UNKNOWN->"기기를 연결하면 현재 상태를 확인할 수 있어요."
    LockedRestore.Block.FIRMWARE_UNKNOWN->"휴대폰의 현재 검증 정보를 확인하지 못했어요. 다시 연결해 주세요."
    LockedRestore.Block.FIRMWARE_CHANGED->"휴대폰 검증 정보가 저장된 기록과 달라 복원을 멈췄어요."
    LockedRestore.Block.INSTALL_CHANGED->"앱이 새로 설치됐어요. 예전 기록은 쓰지 않아요."
    LockedRestore.Block.OWNER_UNKNOWN->"이 앱이 표시 설정을 혼자 쓰는지 확인하지 못해 복원을 멈췄어요."
    LockedRestore.Block.OWNER_CHANGED->"이 앱과 묶인 앱이 바뀌어서 안전을 위해 멈췄어요."
    LockedRestore.Block.COMPARISON_MISSING->"현재 상태와 비교할 예전 기록이 부족해 복원을 멈췄어요. 원래 표시 값은 보존돼 있어요."
    LockedRestore.Block.CONDITIONS_CHANGED->"위치 권한이나 다른 설정이 저장된 기록과 달라 복원을 멈췄어요."
    LockedRestore.Block.UNSAFE->"지금 권한 상태로는 안전하게 되돌릴 수 있는지 확인할 수 없어서 바꾸지 않았어요."
    else->"안전한지 다시 확인해야 해서 더 이상 바꾸지 않았어요. 도움말의 복구 안내를 확인해 주세요."
}
