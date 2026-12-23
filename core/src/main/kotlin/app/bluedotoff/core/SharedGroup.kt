package app.bluedotoff.core

/** An explicit whole-UID transaction. The individual write gate remains closed. */
object SharedGroupPolicy {
    /** No member may use precise location: the group never shows the blue indicator, so it is skipped silently. */
    const val NO_LOCATION="이 묶음에는 ‘정확한 위치’를 허용한 앱이 없어요."
    const val MAX_MEMBERS=128
    const val STANDARD_MAX_MEMBERS=8
    fun validate(members:List<Snapshot>) {
        val scope=members.firstOrNull()?.applicationScope?:ApplicationScope.GROUPS
        if(scope==ApplicationScope.NORMAL)throw SafetyException("일반 적용에서는 공유 앱 묶음을 선택할 수 없어요.")
        require(members.size in 2..if(scope==ApplicationScope.ALL)MAX_MEMBERS else STANDARD_MAX_MEMBERS){"묶음에 든 앱을 모두 확인하지 못했어요."}
        val names=members.map{it.identity.packageName}.sorted()
        val first=members.first()
        if(names.distinct()!=names||first.sharedUserId.isNullOrBlank())throw OwnershipChangedException()
        for(s in members){
            if(!s.peersAuthoritative||s.peers.sorted()!=names||s.identity.uid!=first.identity.uid||s.sharedUserId!=first.sharedUserId)throw OwnershipChangedException()
            if(s.applicationScope!=scope||!ScopePolicy.includes(s,scope)||s.identity.signers.isEmpty()||s.identity.firstInstallTime<=0||s.identity.versionCode<=0)throw SafetyException("묶음에 핵심 시스템 앱이나 정보를 확인할 수 없는 앱이 있어서 바꿀 수 없어요.")
            if(s.fineFlags<0||s.coarseFlags<0||s.fineFlags!=first.fineFlags||s.coarseFlags!=first.coarseFlags)throw SafetyException("묶음 앱끼리 표시 설정이 서로 달라서 바꾸지 않았어요.")
            // A companion that never declares location is retained in the invariant
            // and identity checks; inventing a grant for it would be incorrect.
            if(s.fineMode !in 0..4||s.coarseMode !in 0..4)throw SafetyException("묶음 앱의 위치 사용 상태를 확인하지 못했어요.")
            // In high scope, a deliberately inactive core companion is pinned,
            // not granted or allowed. One genuinely usable member is mandatory.
            if(scope!=ApplicationScope.ALL&&s.fineDeclared&&(!s.fineGranted||!s.coarseDeclared||!s.coarseGranted||s.fineMode !in listOf(0,4)||s.coarseMode !in listOf(0,4)))throw SafetyException("묶음 앱의 위치 권한 상태를 확인하지 못했어요.")
        }
        if(members.none{it.fineDeclared&&it.fineGranted&&it.coarseDeclared&&it.coarseGranted&&it.fineMode in listOf(0,4)&&it.coarseMode in listOf(0,4)})throw SafetyException(NO_LOCATION)
    }
    fun representative(members:List<Snapshot>)=members.first{it.fineDeclared&&it.fineGranted&&it.coarseDeclared&&it.coarseGranted&&it.fineMode in listOf(0,4)&&it.coarseMode in listOf(0,4)}
    fun same(before:List<Snapshot>,after:List<Snapshot>,wanted:Int)=before.size==after.size&&before.zip(after).all{(a,b)->a.invariantEquals(b,wanted)}
    fun ownership(before:List<Snapshot>,after:List<Snapshot>)=before.size==after.size&&before.zip(after).all{(a,b)->a.identity==b.identity&&a.peers==b.peers&&a.sharedUserId==b.sharedUserId}
}

/** One fsynced group record per member, committed atomically before a single UID setter. */
class SharedGroupEngine(private val port:TargetPort,private val journal:Journal,private val now:()->Long,private val boot:()->String,
    private val wait:(Long)->Unit={Thread.sleep(it)},private val observe:(String,Snapshot,Boolean)->Unit={_,_,_->},
    private val automaticReapply:AutomaticReapply?=null,private val reviewed:List<ReviewedReapply.Request>?=null) {
    private fun durable(entries:List<Entry>){val saved=try{journal.commitGroup(entries)}catch(_:Exception){false};if(!saved)throw JournalPersistenceException()}
    private class Started(val names:List<String>,val before:List<Snapshot>,val pending:List<Entry>,val original:Int,val wanted:Int,val hide:Boolean){var attempted=false;var preflightComplete=false}
    private fun requireReview(names:List<String>) {
        reviewed?.let { requests ->
            require(automaticReapply==null && names.distinct().size==names.size &&
                requests.map{it.entry.identity.packageName}.sorted()==names.sorted())
        }
    }
    fun execute(packages:List<String>,hide:Boolean,canStart:()->Boolean):List<Entry> = synchronized(SafetyEngine.writeLock) {
        requireReview(packages)
        val op=start(packages,hide)
        try {
            write(op,canStart)
            for((phase,ms) in listOf("immediate" to 0L,"settled_500ms" to 500L,"settled_1500ms" to 1000L)){if(ms>0)wait(ms);check(op,phase)}
            finish(op)
        }catch(e:Exception){fail(op,e)}
    }
    /** 1.1.4: consecutive groups with their waits overlapped (one after another they took ~1.65 s each). Each group
     *  keeps its own durable PENDING record, preflight, single setter and 0/500/1500 ms checks; only the waits overlap.
     *  A group that does not finish cleanly stops new starts; groups already written still get every check.
     *  [onResult] gets each started group once: its entries, or the exception the sequential call would throw
     *  (after [onResult] itself throws, the remaining results are not delivered and nothing new starts). */
    fun executeWindow(groups:List<List<String>>,hide:Boolean,canStart:()->Boolean,elapsed:()->Long={System.nanoTime()/1_000_000},
        onResult:(List<String>,Result<List<Entry>>)->Unit):Boolean = synchronized(SafetyEngine.writeLock) {
        requireReview(groups.flatten())
        class Waiting(val op:Started,var phase:Int,var due:Long)
        val waiting=mutableListOf<Waiting>()
        var cursor=0;var stopped=false;var storageFailed=false;var callbackFailed=false
        fun publish(group:List<String>,result:Result<List<Entry>>){
            if(result.exceptionOrNull() is JournalPersistenceException)storageFailed=true
            if(result.getOrNull()?.all{it.state in BatchResult.DONE}!=true)stopped=true
            if(!callbackFailed)try{onResult(group,result)}catch(_:Exception){callbackFailed=true;stopped=true}
        }
        while(cursor<groups.size||waiting.isNotEmpty()){
            if(!stopped&&!canStart())stopped=true
            // Broken storage: no rollback or further write; the PENDING records are settled by recover() on app open.
            if(storageFailed){waiting.forEach{publish(it.op.names,Result.failure(JournalPersistenceException()))};waiting.clear();break}
            val due=waiting.minByOrNull{it.due}
            if(due!=null&&due.due<=elapsed()){
                try{
                    check(due.op,if(due.phase==1)"settled_500ms" else "settled_1500ms")
                    if(due.phase==1){due.phase=2;due.due=elapsed()+1000}
                    else{waiting.remove(due);publish(due.op.names,runCatching{finish(due.op)})}
                }catch(e:Exception){waiting.remove(due);publish(due.op.names,runCatching{fail(due.op,e)})}
                continue
            }
            if(!stopped&&cursor<groups.size&&waiting.size<HideWindowOutcome.MAX_IN_FLIGHT){
                val group=groups[cursor++]
                val op=try{start(group,hide,waiting.map{it.op.before.first().identity.uid}.toSet())}catch(e:Exception){publish(group,Result.failure(e));continue}
                try{write(op,canStart);check(op,"immediate");waiting+=Waiting(op,1,elapsed()+500)}
                catch(e:Exception){publish(group,runCatching{fail(op,e)})}
                continue
            }
            if(waiting.isEmpty())break
            try{wait((waiting.minOf{it.due}-elapsed()).coerceAtLeast(1))}
            catch(e:Exception){
                // Re-check per group: once a save failed, later groups get no rollback setter (same as SafetyEngine.userWindow).
                stopped=true;waiting.forEach{publish(it.op.names,if(storageFailed)Result.failure(JournalPersistenceException()) else runCatching{fail(it.op,e)})};waiting.clear()
            }
        }
        // False closes the whole batch, including any new helper lease.
        !storageFailed&&!callbackFailed
    }
    private fun start(packages:List<String>,hide:Boolean,inFlightUids:Set<Int> = emptySet()):Started {
        require(packages.distinct().size==packages.size)
        if(!hide)SafetyEngine.requestRestore(journal,packages.toSet())
        val fw=port.compatibleFirmware()
        if(!fw.osSupported||fw.abiProfile.isBlank())throw SafetyException("이 휴대폰에서 쓸 수 있는지 확인하지 못했어요.")
        val names=packages.sorted();val before=names.map(port::read);SharedGroupPolicy.validate(before)
        before.forEach{observe("before",it,false)}
        if(before.first().identity.uid in inFlightUids)throw OwnershipChangedException()
        val identities=before.map{it.identity}
        val all=journal.entries();val old=names.map{p->
            val registered=all.lastOrNull{it.identity.packageName==p&&it.identity.userId==0}
            if(registered?.managementExcluded==true)throw SafetyException("관리에서 제외한 앱이에요. 제외한 앱 목록에서 다시 관리하도록 바꿔 주세요.")
            automaticReapply?.requireRegistered(p,registered,before.first{it.identity.packageName==p},fw.key)
            // B-10: same rule as single apps (SafetyEngine.prepare): a restored, unregistered record or an old install's record
            // does not block registering the group again; the fresh read is the original.
            registered?.takeUnless{!it.enabled&&(it.state==TargetState.INACTIVE_INSTALL||hide&&it.completedRegistration)}}
        if(old.any{it!=null}&&old.any{it==null})throw SafetyException("묶음 앱 중 일부만 기록이 있어서 바꾸지 않았어요.")
        if(!hide&&old.any{it==null})throw SafetyException("되돌릴 묶음 기록이 없어요.")
        old.filterNotNull().forEachIndexed{i,e->
            if(e.groupIdentities.map{it.packageName}!=names||e.groupIdentities.size!=identities.size||e.groupIdentities.zip(identities).any{(a,b)->!a.sameInstall(b)}||!e.identity.sameInstall(identities[i])||e.sharedUserId!=before[i].sharedUserId)throw OwnershipChangedException()
            if(e.state in setOf(TargetState.FAILED_ROLLBACK,TargetState.NEEDS_REVIEW,TargetState.SHARED_UID_CHANGED,TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE,TargetState.PENDING_SHOW))throw SafetyException("먼저 묶음 앱의 상태를 확인해야 해요.")
        }
        reviewed?.let { requests ->
            val expected=requests.filter{it.entry.identity.packageName in names}.sortedBy{it.entry.identity.packageName}
            if(!hide||automaticReapply!=null||expected.map{it.entry}!=old||expected.map{it.entry.identity.packageName}!=names||
                expected.zip(before).any{(r,s)->fw.key!=r.firmware||ReviewedReapply.blocked(r.entry,s,fw.key)!=null||!r.snapshot.invariantEquals(s,r.snapshot.bit)})
                throw SafetyException("확인한 뒤 앱 상태나 기록이 바뀌었어요. 다시 확인해 주세요.")
        }
        val originals=old.filterNotNull().map{it.originalBit}.distinct()
        if(originals.size>1)throw SafetyException("묶음 앱끼리 원래 상태 기록이 달라서 바꾸지 않았어요.")
        val original=originals.firstOrNull()?:before.first().bit
        val wanted=if(hide)0 else original
        val pending=before.mapIndexed{i,s->Entry(s.identity,s.label,original,true,if(hide)TargetState.PENDING_HIDE else TargetState.PENDING_RESTORE,now(),fw.key,boot(),old[i]?.changedByUs?:false,invariantDigest=s.invariantDigest(),sharedUserId=s.sharedUserId,groupIdentities=identities,restoreRequested=!hide,managementRevision=all.lastOrNull{it.identity.packageName==s.identity.packageName&&it.identity.userId==0}?.managementRevision?:0)}
        durable(pending)
        return Started(names,before,pending,original,wanted,hide)
    }
    private fun write(op:Started,canStart:()->Boolean) {
        val preflight=op.names.map(port::read)
        preflight.forEach{observe("preflight",it,false)}
        if(!SharedGroupPolicy.ownership(op.before,preflight))throw OwnershipChangedException()
        if(!SharedGroupPolicy.same(op.before,preflight,op.before.first().bit))throw SafetyException("바꾸기 직전에 묶음 앱 상태가 바뀌어서 멈췄어요.")
        if(!canStart())throw SafetyException("화면을 떠나서 묶음 앱은 바꾸지 않았어요.")
        op.preflightComplete=true
        if(op.before.first().bit!=op.wanted){op.attempted=true;port.writeFineGroupChecked(preflight,op.wanted)}
    }
    private fun check(op:Started,phase:String) {
        val current=op.names.map(port::read)
        current.forEach{observe(phase,it,op.attempted)}
        if(!SharedGroupPolicy.ownership(op.before,current))throw OwnershipChangedException()
        if(!SharedGroupPolicy.same(op.before,current,op.wanted))throw SafetyException("묶음 앱의 표시 설정이 유지되는지 확인하지 못했어요.")
    }
    private fun finish(op:Started):List<Entry> {
        val finished=op.pending.map{it.copy(enabled=op.hide,state=if(op.hide)TargetState.APPLIED else TargetState.NOT_APPLIED,settlingVerified=true,changedByUs=op.hide&&(op.attempted||it.changedByUs),lastVerifiedTime=now())}
        durable(finished);return finished
    }
    private fun fail(op:Started,e:Exception):List<Entry> {
        if(e is JournalPersistenceException)throw e
        if(reviewed!=null&&!op.preflightComplete){
            val original=reviewed.filter{it.entry.identity.packageName in op.names}.map{it.entry}
            durable(if(e is OwnershipChangedException)original.map{it.copy(state=TargetState.NEEDS_REVIEW,error=e.message.orEmpty())} else original)
            throw e
        }
        val names=op.names;val before=op.before;val original=op.original
        var changed=e is OwnershipChangedException
        val restored=if(!op.attempted)true else try{
                val fresh=names.map(port::read)
            changed=changed||!SharedGroupPolicy.ownership(before,fresh)
            if(changed)false else {
                SharedGroupPolicy.validate(fresh)
                if(!SharedGroupPolicy.same(before,fresh,fresh.first().bit))false
                else {if(fresh.first().bit!=original)port.writeFineGroupChecked(fresh,original);SharedGroupPolicy.same(before,names.map(port::read),original)}
            }
        }catch(_:Exception){false}
        val state=if(changed)TargetState.NEEDS_REVIEW else if(restored)TargetState.FAILED_SAFE else TargetState.FAILED_ROLLBACK
        val failed=op.pending.map{it.copy(state=state,error=e.message?:"공유 앱 묶음을 확인해야 해요.")}
        durable(failed);return failed
    }
    /** B-1 (owner decision 2026-10-17): settle a group left PENDING by an interruption (app killed or the last journal
     *  save failed), only when the app is opened. Every member must still be the recorded install with the recorded
     *  ownership, firmware and other permission state, and the recorded originals must agree; otherwise it locks
     *  (NEEDS_REVIEW) without writing. The recorded original is written back with the usual checks. An interrupted hide
     *  stays registered as "reapply needed" (the reapply-on-open retries it); an interrupted restore finishes as restored. */
    fun recover(packages:List<String>):List<Entry> = synchronized(SafetyEngine.writeLock) {
        val names=packages.sorted()
        val records=names.map{p->journal.entries().lastOrNull{it.identity.packageName==p&&it.identity.userId==0}}
        val pendingStates=setOf(TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE)
        if(records.any{it==null||it.managementExcluded||it.state !in pendingStates})return records.filterNotNull()
        val pending=records.filterNotNull()
        val fw=port.compatibleFirmware()
        val current=names.map(port::read);current.forEach{observe("before",it,false)}
        val identities=pending.first().groupIdentities
        val originals=pending.map{it.originalBit}.distinct()
        val same=fw.osSupported&&pending.all{it.firmware.substringAfterLast('|')==fw.abiProfile}&&
            pending.all{it.groupIdentities==identities}&&identities.map{it.packageName}==names&&
            pending.zip(current).all{(e,s)->e.identity.sameInstall(s.identity)&&s.peers.sorted()==names&&s.sharedUserId==e.sharedUserId&&
                e.invariantDigest.isNotBlank()&&e.invariantDigest==s.invariantDigest()}&&
            originals.size==1&&current.map{it.fineFlags}.distinct().size==1
        if(!same){
            val locked=pending.map{it.copy(state=TargetState.NEEDS_REVIEW,error="끊긴 묶음 작업 뒤 상태가 기록과 달라서 바꾸지 않았어요.")}
            durable(locked);return locked
        }
        val original=originals.single();var wrote=false
        try{
            if(current.first().bit!=original){wrote=true;port.writeFineGroupChecked(current,original)}
            for(ms in listOf(0L,500L,1000L)){
                if(ms>0)wait(ms)
                val now=names.map(port::read);now.forEach{observe("recover",it,wrote)}
                if(!SharedGroupPolicy.ownership(current,now)||!SharedGroupPolicy.same(current,now,original))throw SafetyException("recover")
            }
        }catch(e:Exception){
            if(e is JournalPersistenceException)throw e
            val failed=pending.map{it.copy(state=if(wrote)TargetState.FAILED_ROLLBACK else TargetState.NEEDS_REVIEW,error="끊긴 묶음 작업을 원래대로 되돌렸는지 확인하지 못했어요. 안전을 위해 더 바꾸지 않아요.")}
            durable(failed);return failed
        }
        val hide=pending.first().state==TargetState.PENDING_HIDE
        // An app update before the app was opened changes version fields only (sameInstall above); the group record
        // must carry the same fresh identities or the journal refuses it (review round 2, 2026-10-17).
        val fresh=current.map{it.identity}
        val settled=pending.zip(current).map{(e,s)->e.copy(identity=s.identity,groupIdentities=fresh,enabled=hide,state=if(hide)TargetState.NEEDS_REAPPLY_POLICY else TargetState.NOT_APPLIED,
            settlingVerified=true,lastVerifiedTime=now(),error=if(hide)INTERRUPTED else "")}
        durable(settled);settled
    }
    companion object { const val INTERRUPTED="중간에 끊겨서 원래대로 돌려놨어요. 다시 적용해 주세요." }
}

object SharedGroupReconcile {
    fun read(e:Entry,all:Map<String,Snapshot?>,firmware:String,boot:String):Entry {
        // B-10: not registered (enabled=false; registered or interrupted records are enabled) and a member is gone or
        // reinstalled -> an old install's record, like a single app's INACTIVE_INSTALL. Registered groups keep every check.
        // If this record's own app is uninstalled it is MISSING_TARGET like a single app (not listed as "새 설치").
        if(!e.enabled&&(e.completedRegistration||e.state in setOf(TargetState.INACTIVE_INSTALL,TargetState.NEEDS_REVIEW,TargetState.UNSUPPORTED_STATE,TargetState.MISSING_TARGET))&&
            e.groupIdentities.any{id->all[id.packageName]?.identity?.let{!id.sameInstall(it)}?:true})
            return e.copy(state=if(all[e.identity.packageName]==null)TargetState.MISSING_TARGET else TargetState.INACTIVE_INSTALL)
        if(e.completedRegistration)return if(e.state==TargetState.NOT_APPLIED)e else e.copy(state=TargetState.NOT_APPLIED)
        // A registered group locked only by this read-time install check (no write involved) is read again: before
        // 1.3.2 a key rotation counted as a new install (Google Play services, 2026-11-12). A real change locks it again.
        // Any lock on that read keeps the original record, so a member missing from one read cannot swap in a reason that
        // never unlocks (Codex review 2026-11-12).
        if(e.enabled&&e.state==TargetState.NEEDS_REVIEW&&e.error in NEW_INSTALL+UNREAD)return read(e.copy(state=TargetState.NEEDS_REAPPLY_UPDATE,error=""),all,firmware,boot).takeUnless{it.state==TargetState.NEEDS_REVIEW}?:e
        if(e.state in setOf(TargetState.NEEDS_REVIEW,TargetState.FAILED_ROLLBACK,TargetState.SHARED_UID_CHANGED,TargetState.FAILED_SAFE))return e
        // An interrupted group stays PENDING for recover (which reads every member itself): this lock is read again later and
        // must not turn an unsettled write into a plain record.
        val members=e.groupIdentities.map{all[it.packageName]?:return if(e.state in setOf(TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE,TargetState.PENDING_SHOW))e else e.copy(state=TargetState.NEEDS_REVIEW,error=UNREAD.first())}
        if(e.groupIdentities.zip(members).any{(id,s)->!id.sameInstall(s.identity)})return e.copy(state=TargetState.NEEDS_REVIEW,error=NEW_INSTALL.first())
        if(members.any{it.peers.sorted()!=e.groupIdentities.map{p->p.packageName}||it.sharedUserId!=e.sharedUserId})return e.copy(state=TargetState.NEEDS_REVIEW,error=OwnershipChangedException().message!!)
        // B-1: an interrupted group stays PENDING (not changeable by the watch or a batch) until SharedGroupEngine.recover
        // settles it when the app is opened. Identity/ownership changes above still lock it. Before the firmware check, as
        // for single apps: NEEDS_RECHECK_FIRMWARE is re-applied automatically and could hide an interrupted restore (Codex R1).
        if(e.state in setOf(TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE,TargetState.PENDING_SHOW))return e
        if(e.firmware!=firmware)return e.copy(state=TargetState.NEEDS_RECHECK_FIRMWARE)
        if(!e.enabled)return e
        if(e.groupIdentities.zip(members).any{(id,s)->id!=s.identity})return e.copy(state=TargetState.NEEDS_REAPPLY_UPDATE)
        try{SharedGroupPolicy.validate(members)}catch(_:Exception){return e.copy(state=TargetState.UNSUPPORTED_STATE)}
        val own=members.single{it.identity.packageName==e.identity.packageName}
        if(e.invariantDigest!=own.invariantDigest())return e.copy(state=TargetState.UNSUPPORTED_STATE)
        if(!e.settlingVerified)return e.copy(state=TargetState.FAILED_SAFE)
        if(e.bootSession!=boot||e.state==TargetState.NEEDS_REAPPLY_BOOT)return e.copy(state=TargetState.NEEDS_REAPPLY_BOOT)
        return e.copy(state=if(own.bit==0)TargetState.APPLIED else TargetState.NEEDS_REAPPLY_POLICY)
    }
    /** The read-time install lock's message, current and before the 1.3.0 wording review. */
    /** A member was not found in one read: also a read-time lock, read again the same way (Codex review 2026-11-13). */
    val UNREAD=listOf("묶음 앱의 설치 정보를 모두 확인하지 못했어요.","공유 앱 묶음의 전체 설치 정보를 확인하지 못했습니다.")
    val NEW_INSTALL=listOf("묶음 앱 중 새로 설치된 앱이 있어요.","공유 앱 묶음의 설치 정보가 바뀌었습니다.")
}
