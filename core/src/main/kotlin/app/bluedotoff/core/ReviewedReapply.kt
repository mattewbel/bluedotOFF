package app.bluedotoff.core

/** Explicit manual selection only. A request never authorizes an automatic writer or a different record. */
object ReviewedReapply {
    data class Request(val entry:Entry,val snapshot:Snapshot,val firmware:String)
    /** Recheck and execute one indivisible selection under the existing writer lock. */
    fun execute(requests:List<Request>,port:TargetPort,journal:Journal,now:()->Long,boot:()->String,
        canStart:()->Boolean,observe:(String,Snapshot,Boolean)->Unit):List<Entry> = synchronized(SafetyEngine.writeLock) {
        require(requests.isNotEmpty())
        if(!canStart())throw SafetyException("작업을 멈췄어요.")
        val names=requests.map{it.entry.identity.packageName}
        require(names.distinct().size==names.size)
        val current=journal.entries().filter{it.identity.userId==0}.associateBy{it.identity.packageName}
        val firmware=port.compatibleFirmware()
        val fresh=names.map(port::read)
        if(!firmware.osSupported||firmware.abiProfile.isBlank()||requests.zip(fresh).any{(r,s)->
            current[r.entry.identity.packageName]!=r.entry||firmware.key!=r.firmware||blocked(r.entry,s,firmware.key)!=null||
                !r.snapshot.invariantEquals(s,r.snapshot.bit)})
            throw SafetyException("확인한 뒤 앱 상태나 기록이 바뀌었어요. 다시 확인해 주세요.")
        if(names.size==1)listOf(SafetyEngine(port,journal,now,boot,observe=observe).userReviewedReapply(requests.single(),canStart))
        else {
            if(requests.any{it.entry.groupIdentities.map{it.packageName}.sorted()!=names.sorted()})
                throw SafetyException("묶음에 든 앱을 모두 확인하지 못했어요.")
            SharedGroupPolicy.validate(fresh)
            SharedGroupEngine(port,journal,now,boot,observe=observe,reviewed=requests).execute(names,true,canStart)
        }
    }
    fun blocked(entry:Entry,snapshot:Snapshot?,firmware:String):String? = when {
        !entry.enabled || entry.managementExcluded || entry.identity.userId!=0 || entry.state==TargetState.MISSING_TARGET -> "현재 관리 중인 앱이 아니에요."
        entry.state in listOf(TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE,TargetState.PENDING_SHOW) -> "이 앱의 이전 작업을 먼저 확인해야 해요."
        entry.groupIdentities.size==1 -> "묶음에 든 앱을 모두 확인하지 못했어요."
        snapshot==null -> "현재 앱 상태를 확인하지 못했어요."
        !entry.identity.sameInstall(snapshot.identity) -> "앱이 새로 설치됐어요. 앱 상세 화면에서 새로 등록해 주세요."
        entry.state==TargetState.FAILED_ROLLBACK -> LockedRestore.blocked(entry,snapshot,firmware)?.let { when(it) {
            LockedRestore.Block.GROUP -> "묶음 앱의 이전 작업을 먼저 확인해야 해요."
            LockedRestore.Block.FIRMWARE_UNKNOWN,LockedRestore.Block.FIRMWARE_CHANGED -> "휴대폰 정보가 이전 기록과 일치하는지 확인해야 해요."
            LockedRestore.Block.OWNER_UNKNOWN,LockedRestore.Block.OWNER_CHANGED -> "함께 설정되는 앱을 확인해야 해요."
            LockedRestore.Block.COMPARISON_MISSING -> "이전 상태와 비교할 기록이 부족해요."
            else -> "현재 상태가 이전 기록과 일치하는지 확인해야 해요."
        } }
        entry.state in listOf(TargetState.INACTIVE_INSTALL,TargetState.SHARED_UID_BLOCKED,TargetState.SHARED_UID_CHANGED,TargetState.NEEDS_REVIEW) -> "이 앱의 이전 작업을 먼저 확인해야 해요."
        entry.groupIdentities.isEmpty() && entry.sharedUserId!=null && (snapshot.sharedUserId!=entry.sharedUserId||snapshot.peers!=listOf(entry.identity.packageName)) -> "함께 설정되는 앱을 확인해야 해요."
        entry.groupIdentities.isEmpty() && !snapshot.safe() -> snapshot.rejectionReason()
        else -> null
    }
}
