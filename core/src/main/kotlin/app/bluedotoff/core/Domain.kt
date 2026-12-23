package app.bluedotoff.core

import java.security.MessageDigest

const val SENSITIVITY_BIT = 0x100
// Stored by name in journals: append only. PENDING_SHOW is an unfinished "표시 켜기" (value before OFF, target ON).
enum class TargetState { NOT_APPLIED, PENDING_HIDE, PENDING_RESTORE, APPLIED, NEEDS_REAPPLY_BOOT, NEEDS_REAPPLY_UPDATE, NEEDS_RECHECK_FIRMWARE, UNSUPPORTED_STATE, MISSING_TARGET, SHARED_UID_BLOCKED, SHIZUKU_REQUIRED, FAILED_SAFE, FAILED_ROLLBACK, INACTIVE_INSTALL, SHARED_UID_CHANGED, NEEDS_REVIEW, NEEDS_REAPPLY_POLICY, PENDING_SHOW }
enum class Compatibility { SUPPORTED_VERIFIED, UNVERIFIED, UNSUPPORTED, NEEDS_RECHECK }
// signers: the signing key history (one entry without key rotation). Android updates an app in place only with a key
// whose history holds the recorded one, so a rotated key is the same install (Google Play services, 2026-11-12).
data class Identity(val packageName: String, val userId: Int, val uid: Int, val signers: List<String>, val firstInstallTime: Long, val versionCode: Long, val lastUpdateTime: Long) {
    fun sameUpdate(other: Identity) = versionCode == other.versionCode && lastUpdateTime == other.lastUpdateTime
    fun sameInstall(other: Identity) = packageName == other.packageName && userId == other.userId && uid == other.uid && signers.isNotEmpty() && other.signers.containsAll(signers) && firstInstallTime == other.firstInstallTime
}
data class Snapshot(val identity: Identity, val label: String, val peers: List<String>, val fineDeclared: Boolean, val fineGranted: Boolean, val coarseGranted: Boolean, val backgroundGranted: Boolean, val fineFlags: Int, val coarseFlags: Int, val backgroundFlags: Int, val fineMode: Int, val coarseMode: Int, val systemCritical: Boolean, val lastLocationAccess: Long? = null, val sharedUserId:String?=null, val persistent:Boolean=false, val criticalPackage:Boolean=false, val peersAuthoritative:Boolean=true, val singletonVerified:Boolean=false, val coarseDeclared:Boolean=true, val applicationScope:ApplicationScope=ApplicationScope.GROUPS) {
    val bit get() = fineFlags and SENSITIVITY_BIT
    val ownership get()=UidOwnership(identity.packageName,identity.uid,peers,sharedUserId,persistent,criticalPackage || (systemCritical && !persistent && UidPolicy.appId(identity.uid)>=10000),peersAuthoritative)
    val eligibility get()=EligibilityPolicy.evaluate(this)
    fun invariantDigest(): String = MessageDigest.getInstance("SHA-256").digest(listOf(peers.joinToString(","),fineDeclared,fineGranted,coarseGranted,backgroundGranted,fineFlags and SENSITIVITY_BIT.inv(),coarseFlags,backgroundFlags,fineMode,coarseMode,systemCritical).joinToString("|").let{base->if(sharedUserId==null&&coarseDeclared&&!persistent&&!criticalPackage)base else "$base|shared=$sharedUserId|persistent=$persistent|critical=$criticalPackage|coarseDeclared=$coarseDeclared"}.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    fun safe():Boolean=eligibility !is EligibilityResult.Blocked
    fun rejectionReason()=(eligibility as? EligibilityResult.Blocked)?.reason?.message?:""
    fun invariantEquals(after: Snapshot, wanted: Int): Boolean = identity == after.identity && peers == after.peers && fineDeclared == after.fineDeclared && fineGranted == after.fineGranted && coarseGranted == after.coarseGranted && backgroundGranted == after.backgroundGranted && fineMode == after.fineMode && coarseMode == after.coarseMode && coarseFlags == after.coarseFlags && backgroundFlags == after.backgroundFlags && systemCritical == after.systemCritical && sharedUserId==after.sharedUserId && persistent==after.persistent && criticalPackage==after.criticalPackage && peersAuthoritative==after.peersAuthoritative && singletonVerified==after.singletonVerified && coarseDeclared==after.coarseDeclared && after.fineFlags == ((fineFlags and SENSITIVITY_BIT.inv()) or wanted)
}
data class Entry(val identity: Identity, val label: String, val originalBit: Int, val enabled: Boolean, val state: TargetState, val lastVerifiedTime: Long, val firmware: String, val bootSession: String, val changedByUs: Boolean, val error: String = "", val invariantDigest: String = "", val settlingVerified: Boolean = false, val sharedUserId:String?=null,val groupIdentities:List<Identity> = emptyList(),
    /** A hide of an app bluedotOFF had hidden failed safely (back at its original): it is hidden again automatically
     *  (owner 2026-10-31). A failed restore never sets it, so an app the user wanted back is never hidden again. */
    val retryHide:Boolean=false,
    /** A restore request stops automatic hiding even if connection/preflight prevents the restore. Manual hide resets it. */
    val restoreRequested:Boolean=false,
    val locationRetired:Boolean=false,
    val holdUpdateKnown:Boolean=true,
    /** Latest observed failed attempt only, not the cause of an older lock. Never used as permission to write. */
    val lastFailure:FailureEvidence?=null,
    val managementExcluded:Boolean=false,
    /** Changes only with an explicit management choice; rejects older asynchronous record replacements. */
    val managementRevision:Long=0) {
    init { require(originalBit == 0 || originalBit == SENSITIVITY_BIT);require(managementRevision>=0) }
    // A completed restore is history. Older builds could reclassify it during a later scan.
    // Require a settled, unmodified record for those legacy states. Never infer completion from a lock.
    internal val completedRegistration get() = !enabled && !managementExcluded && (
        state == TargetState.NOT_APPLIED ||
        settlingVerified && !changedByUs && !retryHide && when(state) {
            TargetState.NEEDS_RECHECK_FIRMWARE, TargetState.MISSING_TARGET,
            TargetState.UNSUPPORTED_STATE, TargetState.SHARED_UID_BLOCKED -> true
            else -> false
        })
    val manualHold get() = state == TargetState.FAILED_SAFE && !retryHide && groupIdentities.isEmpty()
    // Keep the original owner, signing history and restore values. Only the observed update is consumed.
    internal fun recordHoldUpdate(observed: Identity) = copy(
        identity = identity.copy(versionCode = observed.versionCode, lastUpdateTime = observed.lastUpdateTime),
        holdUpdateKnown = true
    )
    val needsReapply get() = enabled && !managementExcluded && !restoreRequested && !locationRetired &&
        (state in listOf(TargetState.NEEDS_REAPPLY_POLICY, TargetState.NEEDS_REAPPLY_BOOT,
            TargetState.NEEDS_REAPPLY_UPDATE, TargetState.NEEDS_RECHECK_FIRMWARE) || WatchPolicy.retrying(this))
}

/** An automatic batch may finish a registered unit, including its already-applied shared peers. */
class AutomaticReapply(private val selected: Map<String, Identity>, private val pinned:Map<String,Entry> = emptyMap(),
                       private val backgroundRestart:Boolean=false, private val onOpen:Map<String,OpenRecheck> = emptyMap()) {
    init {
        if(onOpen.isNotEmpty()){
            require(!backgroundRestart)
            // A late foreground check can contain both kinds of proof. Never let an
            // exception for one package replace or waive another package's exact pin.
            if(pinned.isNotEmpty()){
                require(pinned.keys.none { it in onOpen } && selected.keys==pinned.keys+onOpen.keys)
                require(pinned.all { (pkg,e) -> e.identity==selected[pkg] && e.identity.packageName==pkg &&
                    e.state==TargetState.NEEDS_REAPPLY_POLICY && OpenRecheck.candidate(e) })
            }
        }
    }
    // Only a previously verified singleton with the exact pinned install and unchanged permissions.
    // The stored boot marker is already a durable retry point if this read-only verification stops.
    internal fun canVerifyInPlace(old:Entry,before:Snapshot,pending:Entry):Boolean {
        val pkg=before.identity.packageName
        return backgroundRestart && old.state==TargetState.NEEDS_REAPPLY_BOOT &&
            pinned[pkg]==old && selected[pkg]==old.identity && old.identity==before.identity &&
            old.identity.userId==0 && old.settlingVerified && !old.retryHide && old.holdUpdateKnown &&
            old.lastFailure==null && old.error.isEmpty() && old.groupIdentities.isEmpty() &&
            old.sharedUserId==null && before.sharedUserId==null && before.peers==listOf(pkg) &&
            before.peersAuthoritative && before.singletonVerified && before.bit==0 &&
            old.firmware==pending.firmware && old.invariantDigest==pending.invariantDigest &&
            old.bootSession!=pending.bootSession && old.bootSession.startsWith("count:") &&
            pending.bootSession.startsWith("count:")
    }

    internal fun maySettleAgain(old:Entry, before:Snapshot, pending:Entry):Boolean {
        val pkg=before.identity.packageName
        return !backgroundRestart && pinned.isEmpty() && !checksAtOpen(pkg) &&
            old.state==TargetState.NEEDS_REAPPLY_POLICY && old.settlingVerified && old.changedByUs &&
            old.originalBit==SENSITIVITY_BIT && !old.retryHide && old.groupIdentities.isEmpty() &&
            old.identity==before.identity && selected[pkg]==old.identity && old.identity.userId==0 &&
            old.firmware==pending.firmware && old.bootSession==pending.bootSession &&
            old.invariantDigest==pending.invariantDigest && before.peersAuthoritative && before.peers==listOf(pkg)
    }
    internal fun checksAtOpen(pkg:String) = pkg in onOpen
    fun requireRegistered(pkg: String, record: Entry?, before:Snapshot?=null, firmware:String?=null, boot:String?=null) {
        onOpen[pkg]?.let { proof ->
            if (record==null || !OpenRecheck.candidate(record) || proof.held.identity.packageName != pkg || selected[pkg] != proof.held.identity ||
                !proof.permits(record,before,firmware,boot)) throw SafetyException("확인한 뒤 앱 상태나 기록이 바뀌었어요. 다시 확인해 주세요.")
            return
        }
        pinned[pkg]?.let { expected->
            if(expected!=record || (before!=null && expected.state==TargetState.NEEDS_REAPPLY_POLICY &&
                (expected.identity!=before.identity||expected.firmware!=firmware||expected.invariantDigest!=before.invariantDigest())))
                throw SafetyException("작업을 멈춰서 이 앱은 바꾸지 않았어요.")
        }
        if (record == null || selected[pkg]?.sameInstall(record.identity) != true ||
            !record.enabled || record.managementExcluded || record.restoreRequested || record.locationRetired ||
            !(record.needsReapply || record.groupIdentities.isNotEmpty() && record.state == TargetState.APPLIED && record.settlingVerified))
            throw SafetyException("작업을 멈춰서 이 앱은 바꾸지 않았어요.")
    }
}
data class Firmware(val manufacturer: String, val sdk: Int, val oneUi: String, val fingerprint: String, val buildId: String, val model: String, val abiProfile: String) {
    val osSupported get() = FirmwareSupport.setup(manufacturer,sdk,oneUi)
    val key get() = listOf(fingerprint, buildId, oneUi, sdk.toString(), model, abiProfile).joinToString("|")
}
interface TargetPort {
    fun read(packageName:String):Snapshot
    fun writeFineBit(packageName:String,originalBit:Int)
    fun compatibleFirmware():Firmware
    fun writeFineGroupChecked(expected:List<Snapshot>,wanted:Int):Unit=throw SafetyException("지금 연결 방식으로는 묶음 앱을 바꿀 수 없어요.")
    fun writeFineBitChecked(expected:Snapshot,wanted:Int) {
        val fresh=read(expected.identity.packageName)
        if(expected.peers!=fresh.peers || expected.sharedUserId!=fresh.sharedUserId)throw OwnershipChangedException()
        if(ScopePolicy.ownershipBlock(expected.ownership,expected.singletonVerified,expected.applicationScope)!=null || expected.identity.signers.isEmpty() || !expected.invariantEquals(fresh,expected.bit))throw SafetyException("바꾸기 직전에 앱 상태가 바뀌어서 멈췄어요. 다시 시도해 주세요.")
        writeFineBit(expected.identity.packageName,wanted)
    }
}
interface Journal { fun entries(): List<Entry>; fun commit(entry: Entry): Boolean; fun commitGroup(entries:List<Entry>):Boolean=false
    /** A store that cannot atomically record several units must reject that request. */
    fun requestRestores(expected:List<Entry>):Boolean {
        val next=expected.map{it.copy(retryHide=false,restoreRequested=true)}
        if(next.size==1 && next.first().groupIdentities.isEmpty())return commit(next.single())
        val group=expected.firstOrNull()?.groupIdentities?:return false
        if(group.isEmpty() || expected.any{it.groupIdentities!=group} ||
            group.size!=expected.size || group.toSet()!=expected.map{it.identity}.toSet())return false
        return commitGroup(next)
    }
    fun changeManagement(expected:List<Entry>,exclude:Boolean):Boolean=false }
/** Replace only the exact boot marker under the journal lock, including on verification failure. */
interface BootVerificationJournal : Journal {
    fun finishUnchanged(expected:Entry, result:Entry):Boolean
}
open class SafetyException(message: String) : Exception(message)
internal class JournalPersistenceException : SafetyException("원래 상태 기록이 저장됐는지 확인하지 못해서 더 바꾸지 않았어요.")
internal class AlreadyOffAtRegistration(val snapshot: Snapshot) : Exception()
class OwnershipChangedException : SafetyException("이 앱과 묶인 앱이 바뀌어서 안전을 위해 멈췄어요.")

/** All target writes use this durable preflight/settling/rollback path (user actions or explicit opt-in WatchEngine). */
class SafetyEngine(private val port: TargetPort, private val journal: Journal, private val now: () -> Long, private val boot: () -> String, private val wait: (Long) -> Unit = { Thread.sleep(it) }, private val observe: (String, Snapshot, Boolean) -> Unit = { _, _, _ -> }, private val automaticReapply: AutomaticReapply? = null, private val skipNewAlreadyOff: Boolean = false, private val assumeOn: Map<String, Int> = emptyMap(),
    private val imported:Map<String,Snapshot> = emptyMap()) {
    companion object {
        internal val writeLock = Any()
        /** Finish any in-flight verification/rollback before recording the user's new intent. No system writes. */
        fun requestRestore(journal:Journal,packages:Set<String>) = synchronized(writeLock) {
            val entries=journal.entries()
            if(entries.any{it.managementExcluded&&(it.identity.packageName in packages||it.groupIdentities.any{id->id.packageName in packages})})
                throw SafetyException("관리에서 제외한 앱이에요. 제외한 앱 목록에서 다시 관리하도록 바꿔 주세요.")
            val units=entries.filter{it.enabled&&(it.identity.packageName in packages||it.groupIdentities.any{p->p.packageName in packages})}
                .map{e->if(e.groupIdentities.isEmpty())listOf(e) else entries.filter{it.groupIdentities==e.groupIdentities}}.distinct()
            val changed=units.filter{group->group.any{!it.restoreRequested||it.retryHide}}
            if(changed.isNotEmpty() && !journal.requestRestores(changed.flatten()))throw JournalPersistenceException()
        }
    }
    fun userHide(packageName: String): Entry = synchronized(writeLock) { execute(packageName, hide = true) }
    fun userRestore(packageName: String): Entry = synchronized(writeLock) { execute(packageName, hide = false) }
    fun userOne(packageName:String,hide:Boolean,canStart:()->Boolean):Entry = synchronized(writeLock){execute(packageName,hide,canStart)}
    fun retryLockedRestore(request:LockedRestore.Request,canStart:()->Boolean={true}):Entry = synchronized(writeLock) {
        if(automaticReapply!=null || !canStart())throw SafetyException("작업을 멈춰서 이 앱은 바꾸지 않았어요.")
        execute(request.entry.identity.packageName,false,canStart,locked=request)
    }
    fun userReviewedReapply(request:ReviewedReapply.Request,canStart:()->Boolean={true}):Entry = synchronized(writeLock) {
        if(automaticReapply!=null || !canStart())throw SafetyException("작업을 멈춰서 이 앱은 바꾸지 않았어요.")
        execute(request.entry.identity.packageName,true,canStart,reviewed=request)
    }
    /** "표시 켜기": an app that is OFF with no bluedotOFF record is turned ON. Not a restore: the record keeps OFF as the
     *  value before and ON as the target (PENDING_SHOW), a failure rolls back to OFF, and success leaves it unregistered. */
    fun userShow(packageName:String,canStart:()->Boolean={true}):Entry = synchronized(writeLock){execute(packageName,false,canStart,show=true)}
    private fun durable(entry: Entry): Entry {
        val saved=try{journal.commit(entry)}catch(_:Exception){false}
        if(!saved)throw JournalPersistenceException()
        return entry
    }
    private fun records():List<Entry> = try{journal.entries()}catch(_:Exception){throw JournalPersistenceException()}
    private fun prepare(pkg: String, hide: Boolean, canStart: () -> Boolean = { true }, inFlightUids: Set<Int> = emptySet(), show: Boolean = false, locked:LockedRestore.Request?=null,reviewed:ReviewedReapply.Request?=null,returned:ReturnedHide?=null): Started {
        if(!hide&&!show)requestRestore(journal,setOf(pkg))
        val firmware = port.compatibleFirmware()
        if (!firmware.osSupported || firmware.abiProfile.isBlank()) throw SafetyException("이 휴대폰에서는 안전하게 바꿀 수 있는지 확인할 수 없어요. 아무것도 바꾸지 않았어요.")
        val before = port.read(pkg)
        observe("before", before, false)
        if (before.identity.uid in inFlightUids) throw OwnershipChangedException()
        val registered = records().lastOrNull { it.identity.packageName == pkg && it.identity.userId == 0 }
        if(returned!=null && (registered!=returned.failed || firmware.key!=returned.failed.firmware ||
                boot()!=returned.failed.bootSession || !returned.same(before) || !canStart()))
            return Started.Finished(returned.failed)
        if(registered?.managementExcluded==true)throw SafetyException("관리에서 제외한 앱이에요. 제외한 앱 목록에서 다시 관리하도록 바꿔 주세요.")
        // Imported choices never authorize re-registration, inherited originals or new peers.
        // The confirmation is bound to the exact locally observed installation and flags.
        if(imported.isNotEmpty()){
            val expected=imported[pkg]
            if(!hide || show || registered!=null || expected==null || expected.bit==0 ||
                expected.sharedUserId!=null || expected.peers!=listOf(pkg) || !expected.safe() ||
                expected.applicationScope!=before.applicationScope || !expected.invariantEquals(before,expected.bit))
                throw SafetyException("선택한 앱이 바뀌었어요. 다시 확인해 주세요.")
        }
        val opening = automaticReapply?.checksAtOpen(pkg)==true
        automaticReapply?.requireRegistered(pkg, registered,before,firmware.key,if(opening)boot() else null)
        val old = registered?.takeUnless { !it.enabled && (it.state == TargetState.INACTIVE_INSTALL || ((hide || show) && it.completedRegistration)) }
        if(old?.groupIdentities?.isNotEmpty()==true)throw SafetyException("이 앱은 묶음 앱이라 묶음 전체를 함께 바꿔야 해요.")
        if(show&&old!=null)throw SafetyException("bluedotOFF 기록이 있는 앱이에요. 숨김 풀기 대신 원래대로 복원을 써주세요.")
        if(locked!=null) {
            // Saving this explicit restore intent may precede the session. No other journal change is accepted.
            if(hide||show||automaticReapply!=null||old!=locked.entry.copy(restoreRequested=true,retryHide=false)||
                LockedRestore.blocked(old,before,firmware.key)!=null||
                !locked.snapshot.invariantEquals(before,locked.snapshot.bit))
                throw SafetyException("확인한 뒤 앱 상태나 기록이 바뀌었어요. 상세 화면에서 다시 확인해 주세요.")
        }
        if(reviewed!=null && (!hide||show||locked!=null||automaticReapply!=null||old!=reviewed.entry||firmware.key!=reviewed.firmware||
            ReviewedReapply.blocked(reviewed.entry,before,firmware.key)!=null||!reviewed.snapshot.invariantEquals(before,reviewed.snapshot.bit)))
            throw SafetyException("확인한 뒤 앱 상태나 기록이 바뀌었어요. 다시 확인해 주세요.")
        if(reviewed!=null&&!canStart())throw SafetyException("작업을 멈췄어요.")
        val lockedHide=reviewed?.entry?.takeIf{it.state==TargetState.FAILED_ROLLBACK}
        if (locked==null && lockedHide==null && old?.state in listOf(TargetState.FAILED_ROLLBACK,TargetState.SHARED_UID_CHANGED,TargetState.NEEDS_REVIEW)) throw SafetyException("원래 상태를 확인할 수 없어서, 안전을 위해 이 앱은 바꾸지 않았어요.")
        if (old != null && !old.identity.sameInstall(before.identity)) {
            durable(old.copy(state = TargetState.INACTIVE_INSTALL, enabled = false, error = "앱이 새로 설치됐어요. 예전 기록은 쓰지 않아요."))
            throw SafetyException("앱이 새로 설치됐어요. 앱 상세 화면에서 새로 등록해 주세요.")
        }
        if(old?.sharedUserId!=null && (before.peers!=listOf(pkg)||before.sharedUserId!=old.sharedUserId)) {
            durable(old.copy(state=TargetState.SHARED_UID_CHANGED,retryHide=false,error=OwnershipChangedException().message!!))
            throw OwnershipChangedException()
        }
        if (old?.state in listOf(TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE,TargetState.PENDING_SHOW) && (old!!.invariantDigest.isBlank() || old.invariantDigest != before.invariantDigest())) {
            durable(old.copy(state=TargetState.FAILED_ROLLBACK,retryHide=false,error="작업이 중간에 끊긴 뒤 상태를 확인하지 못해서, 안전을 위해 이 앱은 더 바꾸지 않아요."))
            throw SafetyException("끊긴 작업이 있어서 먼저 이 앱의 상태를 확인해야 해요.")
        }
        // A record from older firmware is re-applied like after a restart (1.2.0, R-2): this session's helper has checked
        // the current firmware, and the original bit is Android's fixed flag value.
        if (!hide && old != null && old.completedRegistration && before.safe()) return Started.Finished(old)
        if ((hide || show) && !before.safe()) throw SafetyException(before.rejectionReason()+" 아무것도 바꾸지 않았어요.")
        // Restore also refuses unsafe identities, UID peers or revoked/unusual permission states.
        if (!hide && !before.safe()) throw SafetyException("지금 권한 상태로는 안전하게 되돌릴 수 있는지 확인할 수 없어서 바꾸지 않았어요.")
        if (!hide && !show && old == null) throw SafetyException("되돌릴 기록이 없어요.")
        if (show && before.bit != 0) throw SafetyException("이미 위치 표시가 켜져 있어요. 변경하지 않았어요.")
        if (hide && skipNewAlreadyOff && old == null && before.bit == 0 && before.ownership.uidClass == UidClass.NORMAL) {
            throw AlreadyOffAtRegistration(before)
        }
        val original = old?.originalBit ?: before.bit
        // A hide left by an earlier bluedotOFF install (no record at all, the same app the user picked): its original was
        // ON, so Restore turns it on again (owner decision, 1.3.6 build 85). Recorded only once verified (Codex review).
        val leftover = hide && !show && registered == null && before.bit == 0 && assumeOn[pkg] == before.identity.uid
        val wanted = if (hide) 0 else if (show) SENSITIVITY_BIT else original
        // Interrupted foreground exceptions must not grant a later background retry.
        val retry = !opening && lockedHide==null && hide && !show && old != null && old.enabled && (old.changedByUs || old.retryHide)
        // An unfinished locked retry must remain a lock after process loss, including for older readers.
        // Durable restore intent and the original evidence precede writes; only verified completion ends the lock.
        val pending = if(locked!=null||lockedHide!=null)old!!.copy(state=TargetState.FAILED_ROLLBACK,lastVerifiedTime=now(),bootSession=boot(),settlingVerified=false,retryHide=false,restoreRequested=locked!=null) else Entry(before.identity, before.label, original, true, if (hide) TargetState.PENDING_HIDE else if (show) TargetState.PENDING_SHOW else TargetState.PENDING_RESTORE, now(), firmware.key, boot(), !opening && old?.changedByUs == true, error = "", invariantDigest=before.invariantDigest(),sharedUserId=before.sharedUserId,restoreRequested=!hide&&!show,retryHide=retry,lastFailure=old?.lastFailure,managementRevision=registered?.managementRevision?:0)
        if(hide && !show && wanted==before.bit && old!=null && reviewed==null && locked==null &&
            journal is BootVerificationJournal && automaticReapply?.canVerifyInPlace(old,before,pending)==true) {
            // No setter, preflight write or rollback. All three settling reads remain mandatory.
            return Started.Checking(Verification(before,pending,wanted,hide,wrote=false,retry=retry,retained=old))
        }
        durable(pending) // Mandatory before the first possible system mutation.
        val operation = Verification(before, pending, wanted, hide, before.bit != wanted, show, retry, leftover,locked=locked?.entry?:lockedHide,prior=old)
        if (!operation.wrote && reviewed==null) return Started.Checking(operation)
        // Close the window opened by durable IO; never write against an outdated preflight.
        val immediate = try { port.read(pkg).also{observe("preflight",it,false)} }
        catch(error:Exception){if(reviewed!=null)durable(reviewed.entry);throw error}
        if(before.peers!=immediate.peers || before.sharedUserId!=immediate.sharedUserId){
            if(reviewed!=null){durable(reviewed.entry.copy(state=TargetState.NEEDS_REVIEW,retryHide=false,error=OwnershipChangedException().message!!));throw OwnershipChangedException()}
            return Started.Finished(durable(pending.copy(state=TargetState.SHARED_UID_CHANGED,retryHide=false,error=OwnershipChangedException().message!!)))
        }
        if(reviewed!=null&&(!before.invariantEquals(immediate,before.bit)||!canStart())) {
            durable(reviewed.entry)
            throw SafetyException("확인한 뒤 앱 상태가 바뀌었거나 작업을 멈췄어요. 다시 확인해 주세요.")
        }
        if (!before.invariantEquals(immediate, before.bit) || opening && before.applicationScope!=immediate.applicationScope) {
            if(locked!=null||lockedHide!=null)return Started.Finished(durable(old!!.copy(restoreRequested=locked!=null,retryHide=false)))
            val failed = pending.copy(state = TargetState.FAILED_SAFE, retryHide = operation.retry, error = "바꾸기 직전에 앱 상태가 바뀌어서 그대로 두었어요. 상태를 확인한 뒤 다시 시도해 주세요.")
            val held = if (failed.manualHold && before.identity.sameInstall(immediate.identity)) failed.recordHoldUpdate(immediate.identity) else failed
            return Started.Finished(durable(held))
        }
        if (!canStart()) {
            if(reviewed!=null){durable(reviewed.entry);throw SafetyException("작업을 멈췄어요.")}
            return Started.Finished(durable(if(locked!=null)old!!.copy(restoreRequested=true,retryHide=false) else pending.copy(state=TargetState.FAILED_SAFE,retryHide=operation.retry,error="화면을 떠나서 남은 앱은 바꾸지 않았어요. 이미 끝난 적용과 등록 기록은 그대로예요.")))
        }
        // An already-hidden reviewed selection still binds its final preflight and cancellation check.
        // Once accepted, settling verifies the newly confirmed hide intent without invoking a setter.
        if(!operation.wrote)return Started.Checking(operation)
        return try {
            operation.phase=FailureEvidence.Phase.CHECKED_SETTER
            operation.setter=FailureEvidence.Setter.INVOKED_RESULT_UNKNOWN
            port.writeFineBitChecked(immediate,wanted)
            operation.setter=FailureEvidence.Setter.RETURNED
            Started.Checking(operation)
        } catch (failure: Exception) { Started.Finished(failed(operation,failure)) }
    }
    private data class Verification(val before:Snapshot,val pending:Entry,val wanted:Int,val hide:Boolean,val wrote:Boolean,val show:Boolean=false,val retry:Boolean=false,val leftover:Boolean=false,val locked:Entry?=null,
        var phase:FailureEvidence.Phase=FailureEvidence.Phase.UNKNOWN,var setter:FailureEvidence.Setter=FailureEvidence.Setter.NOT_INVOKED,val retained:Entry?=null,val prior:Entry?=null) {
        val checkpoint get()=retained ?: pending
    }
    private fun complete(operation:Verification,result:Entry):Entry {
        val expected=operation.retained ?: return durable(result)
        val saved=try{(journal as BootVerificationJournal).finishUnchanged(expected,result)}catch(_:Exception){false}
        if(!saved)throw JournalPersistenceException()
        return result
    }
    private sealed interface Started {
        data class Finished(val entry:Entry):Started
        data class Checking(val operation:Verification):Started
    }
    private fun execute(pkg:String,hide:Boolean,canStart:()->Boolean={true},show:Boolean=false,locked:LockedRestore.Request?=null,reviewed:ReviewedReapply.Request?=null,
                        returned:ReturnedHide?=null):Entry = when(val started=prepare(pkg,hide,canStart,show=show,locked=locked,reviewed=reviewed,returned=returned)) {
        is Started.Finished -> started.entry
        is Started.Checking -> try {
            val operation=started.operation
            verifySettled(operation)
            finished(operation)
        } catch(failure:Exception) { failed(started.operation,failure) }
    }
    // A verified "표시 켜기" leaves the app unregistered; ON, its actual state now, is what a later hide restores to.
    private fun finished(operation:Verification):Entry = complete(operation,if(operation.show)operation.pending.copy(enabled=false,state=TargetState.NOT_APPLIED,
        originalBit=SENSITIVITY_BIT,changedByUs=false,lastVerifiedTime=now(),settlingVerified=true) else (if(operation.locked!=null&&operation.hide)operation.pending.recordHoldUpdate(operation.before.identity) else operation.pending).copy(
        originalBit=if(operation.leftover)SENSITIVITY_BIT else operation.pending.originalBit,enabled=operation.hide,state=if(operation.hide)TargetState.APPLIED else TargetState.NOT_APPLIED,
        // A retry can verify an earlier managed write that finished just before the process stopped.
        changedByUs=operation.hide && (operation.wrote || operation.pending.changedByUs || operation.retry),lastVerifiedTime=now(),settlingVerified=true,retryHide=false,error=""))
    private data class ReturnedHide(val before:Snapshot,val failed:Entry) {
        fun same(current:Snapshot)=before.copy(lastLocationAccess=current.lastLocationAccess)==current
    }
    private fun failed(operation:Verification,failure:Exception,onReturn:((ReturnedHide)->Unit)?=null):Entry {
        // A storage fault leaves durable PENDING records intact. No additional setter
        // or optimistic success is allowed when a final journal commit fails.
        if(failure is JournalPersistenceException)throw failure
        val before=operation.before;val pending=operation.pending;val original=pending.originalBit
        var evidence=FailureEvidence(operation=if(operation.show)FailureEvidence.Operation.SHOW else if(operation.hide)FailureEvidence.Operation.HIDE else FailureEvidence.Operation.RESTORE,
            phase=operation.phase,category=if(failure is SettlingMismatch)FailureEvidence.Category.STATE_CHANGED else FailureEvidence.category(failure),recordedAt=now(),setter=operation.setter)
        if(!operation.wrote) {
            val ownershipChanged=failure is OwnershipChangedException
            val failed=pending.copy(state=if(ownershipChanged)TargetState.NEEDS_REVIEW else if(operation.locked!=null)TargetState.FAILED_ROLLBACK else TargetState.FAILED_SAFE,
                retryHide=operation.retry&&!ownershipChanged,
                lastFailure=evidence.copy(rollbackResult=FailureEvidence.RollbackResult.NOT_NEEDED),
                error=if(ownershipChanged)failure.message!! else "표시 상태가 유지되는지 확인하지 못했어요. 다시 확인해 주세요.")
            val observed=(failure as? SettlingMismatch)?.observed?.identity
            return complete(operation,when {
                !failed.manualHold -> failed
                observed != null && failed.identity.sameInstall(observed) -> failed.recordHoldUpdate(observed)
                else -> failed.copy(holdUpdateKnown=false)
            })
        }
        // Never use an old install's bit on a replaced package. Rollback touches only 0x100.
        var ownershipChanged=failure is OwnershipChangedException
        var unchangedReturn=false
        var rollbackPhase=FailureEvidence.RollbackPhase.READ
        val restored = try {
            val current = port.read(before.identity.packageName)
            ownershipChanged=ownershipChanged || current.peers!=before.peers || current.sharedUserId!=before.sharedUserId
            if (ownershipChanged || current.identity != before.identity ||
                (operation.locked!=null && LockedRestore.blocked(operation.locked,current,pending.firmware)!=null)) false
            else {
                if (current.bit != original) {
                    rollbackPhase=FailureEvidence.RollbackPhase.CHECKED_SETTER
                    port.writeFineBitChecked(current,original)
                }
                rollbackPhase=FailureEvidence.RollbackPhase.VERIFY
                val verified=port.read(before.identity.packageName)
                // Positive evidence in THIS operation only. No rollback setter and no other drift.
                if(onReturn!=null && operation.retry && operation.prior!=null && failure is SettlingMismatch &&
                    (operation.phase==FailureEvidence.Phase.VERIFY_500MS || operation.phase==FailureEvidence.Phase.VERIFY_1500MS) &&
                    operation.setter==FailureEvidence.Setter.RETURNED && before.bit==original && current.bit==original &&
                    automaticReapply?.maySettleAgain(operation.prior,before,pending)==true){
                    unchangedReturn=listOf(failure.observed,current,verified).all {
                        it==before.copy(lastLocationAccess=it.lastLocationAccess)
                    }
                }
                before.invariantEquals(verified, original)
            }
        } catch (rollbackFailure: Exception) {
            if(rollbackFailure is OwnershipChangedException)ownershipChanged=true
            evidence=evidence.copy(rollbackCategory=FailureEvidence.category(rollbackFailure),rollbackResult=FailureEvidence.RollbackResult.READ_OR_WRITE_FAILED)
            false
        }
        evidence=evidence.copy(rollbackPhase=rollbackPhase,rollbackResult=if(restored)FailureEvidence.RollbackResult.VERIFIED_ORIGINAL else if(evidence.rollbackResult==FailureEvidence.RollbackResult.UNKNOWN)FailureEvidence.RollbackResult.CONDITIONS_DIFFER else evidence.rollbackResult)
        return durable(pending.copy(state=if(ownershipChanged)TargetState.NEEDS_REVIEW else if(operation.locked!=null&&operation.hide)TargetState.FAILED_ROLLBACK else if(restored)TargetState.FAILED_SAFE else TargetState.FAILED_ROLLBACK,
            lastFailure=evidence,
            error=if(ownershipChanged)"이 앱과 묶인 앱이 바뀌어서 안전을 위해 멈췄어요." else if(restored)"변경 후 상태를 확인하지 못해 원래 표시 상태로 되돌렸어요. 다시 확인해 주세요." else "원래대로 되돌렸는지 확인하지 못했어요. 안전을 위해 이 앱은 더 바꾸지 않아요.",changedByUs=!restored,
            retryHide=operation.retry&&restored&&!ownershipChanged)).also {
            if(unchangedReturn && WatchPolicy.retrying(it))onReturn?.invoke(ReturnedHide(before,it))
        }
    }
    private class SettlingMismatch(val observed:Snapshot):SafetyException("바꾼 뒤 표시 설정이 유지되는지 확인하지 못했어요.")
    private fun checkSettled(before:Snapshot,wanted:Int,wrote:Boolean,phase:String) {
        val current=port.read(before.identity.packageName)
        observe(phase,current,wrote)
        if(before.peers!=current.peers || before.sharedUserId!=current.sharedUserId)throw OwnershipChangedException()
        if(!before.invariantEquals(current,wanted) || (wrote && (before.fineFlags xor current.fineFlags)!=SENSITIVITY_BIT))throw SettlingMismatch(current)
    }
    private fun checkSettled(operation:Verification,phase:String) {
        operation.phase=when(phase) {
            "immediate"->FailureEvidence.Phase.VERIFY_IMMEDIATE
            "settled_500ms"->FailureEvidence.Phase.VERIFY_500MS
            else->FailureEvidence.Phase.VERIFY_1500MS
        }
        checkSettled(operation.before,operation.wanted,operation.wrote,phase)
    }
    /** One worker, one global owner, serialized fresh getters/setters. Only waits overlap.
     * A bounded window drains every started record before its helper can close. */
    fun userHideWindow(packages:List<String>,canStart:()->Boolean={true},elapsed:()->Long={System.nanoTime()/1_000_000},
        onResult:(BatchResult)->Unit={}):HideWindowOutcome = userWindow(packages,true,canStart,elapsed,onResult)
    fun userShowWindow(packages:List<String>,canStart:()->Boolean={true},elapsed:()->Long={System.nanoTime()/1_000_000},onResult:(BatchResult)->Unit={}):HideWindowOutcome = userWindow(packages,false,canStart,elapsed,onResult,show=true)
    fun userRestoreWindow(packages:List<String>,canStart:()->Boolean={true},elapsed:()->Long={System.nanoTime()/1_000_000},onResult:(BatchResult)->Unit={}):HideWindowOutcome = userWindow(packages,false,canStart,elapsed,onResult)
    /** The explicit requests still pass prepare's exact-record/snapshot/firmware checks for every admission.
     * Only their settling waits overlap; locked records retain their existing durable failure state. */
    fun userReviewedReapplyWindow(requests:List<ReviewedReapply.Request>,canStart:()->Boolean={true},
        elapsed:()->Long={System.nanoTime()/1_000_000},onResult:(BatchResult)->Unit={}):HideWindowOutcome {
        require(automaticReapply==null && requests.all{it.entry.groupIdentities.isEmpty()})
        val names=requests.map{it.entry.identity.packageName}
        require(names.distinct().size==names.size)
        return userWindow(names,true,canStart,elapsed,onResult,reviewed=requests.associateBy{it.entry.identity.packageName})
    }
    /** Only the last complete window of a foreground reconnect. Drain all in-flight
     * checks before considering one retry. No retry ticket survives this invocation. */
    fun reconnectHideWindow(packages:List<String>,canStart:()->Boolean,canRetry:()->Boolean,
                            elapsed:()->Long,onResult:(BatchResult)->Unit):HideWindowOutcome = synchronized(writeLock) {
        require(automaticReapply!=null)
        val returned=mutableMapOf<String,ReturnedHide>()
        val first=userWindow(packages,true,canStart,elapsed,{result->
            // Only defer rows with positive return evidence until the window drains.
            if(result.packageName !in returned)onResult(result)
        },onReturn={returned[it.failed.identity.packageName]=it})
        val failures=first.results.filterNot{it.success}
        val only=failures.singleOrNull()
        val proof=only?.let{returned[it.packageName]}
        if(only==null || proof==null || only.entry!=proof.failed || !first.stopped || first.started!=packages.size ||
            first.infrastructureFailure || first.reason!=only.error || !canStart() || !runCatching(canRetry).getOrDefault(false)){
            failures.filter { it.packageName in returned }.forEach(onResult)
            return@synchronized first
        }
        // The first failed result is already durable. Re-read it and every precondition
        // under the same lock and helper. The ordinary engine still owns all writes.
        val pkg=only.packageName
        val allowed={canStart() && runCatching(canRetry).getOrDefault(false)}
        val final=try {
            this@SafetyEngine.wait.invoke(750L)
            if(!allowed())only else BatchResult.of(pkg,execute(pkg,true,allowed,returned=proof))
        }catch(error:Exception){
            if(error is InterruptedException)Thread.currentThread().interrupt()
            val failure=BatchResult(pkg,error=error.message?.takeIf{error is SafetyException}?:only.error)
            onResult(failure)
            return@synchronized first.copy(results=first.results.map{if(it===only)failure else it},
                infrastructureFailure=true,reason=failure.error)
        }
        onResult(final)
        first.copy(results=first.results.map{if(it===only)final else it},stopped=!final.success,reason=final.error)
    }

    private fun userWindow(packages:List<String>,hide:Boolean,canStart:()->Boolean,elapsed:()->Long,onResult:(BatchResult)->Unit,show:Boolean=false,
        reviewed:Map<String,ReviewedReapply.Request> = emptyMap(),onReturn:((ReturnedHide)->Unit)?=null):HideWindowOutcome = synchronized(writeLock) {
        require(packages.isNotEmpty() && packages.size<=BatchWindow.MAX_TARGETS && packages.distinct()==packages)
        data class Scheduled(val operation:Verification,var phase:Int=1,var due:Long)
        val waiting=mutableListOf<Scheduled>()
        val results=linkedMapOf<String,BatchResult>()
        val start=elapsed();var cursor=0;var stopped=false;var reason="";var storageFailed=false;var callbackFailed=false
        fun publish(result:BatchResult) {
            results[result.packageName]=result
            if(!result.handled){stopped=true;if(reason.isBlank())reason=result.error}
            if(!callbackFailed)try{onResult(result)}catch(_:Exception){callbackFailed=true;stopped=true;reason="작업 결과를 확인하지 못했어요. 등록 기록은 그대로예요."}
        }
        fun failure(operation:Verification,error:Exception) {
            try { publish(BatchResult.of(operation.before.identity.packageName,failed(operation,error,onReturn))) }
            catch(storage:JournalPersistenceException){storageFailed=true;publish(BatchResult(operation.before.identity.packageName,operation.checkpoint,storage.message!!))}
        }
        while(cursor<packages.size || waiting.isNotEmpty()) {
            if(!stopped && cursor<packages.size && !canStart()){stopped=true;reason="화면을 떠나서 남은 앱은 바꾸지 않았어요. 이미 끝난 적용과 등록 기록은 그대로예요."}
            if(storageFailed){
                waiting.toList().forEach{publish(BatchResult(it.operation.before.identity.packageName,it.operation.checkpoint,JournalPersistenceException().message!!))}
                waiting.clear();break
            }
            val due=waiting.minByOrNull{it.due}
            if(due!=null && due.due<=elapsed()) {
                try {
                    val operation=due.operation
                    checkSettled(operation,if(due.phase==1)"settled_500ms" else "settled_1500ms")
                    if(due.phase==1){due.phase=2;due.due=elapsed()+1000}
                    else {waiting.remove(due);publish(BatchResult.of(operation.before.identity.packageName,finished(operation)))}
                }catch(error:Exception){waiting.remove(due);failure(due.operation,error)}
                continue
            }
            if(!stopped && cursor<packages.size && waiting.size<HideWindowOutcome.MAX_IN_FLIGHT && BatchWindow.next(cursor,elapsed()-start)) {
                val pkg=packages[cursor++]
                try {
                    when(val prepared=prepare(pkg,hide,canStart,waiting.map{it.operation.before.identity.uid}.toSet(),show,reviewed=reviewed[pkg])) {
                        is Started.Finished -> publish(BatchResult.of(pkg,prepared.entry))
                        is Started.Checking -> {
                            val operation=prepared.operation
                            try {
                                checkSettled(operation,"immediate")
                                waiting.add(Scheduled(operation,due=elapsed()+500))
                            }catch(error:Exception){failure(operation,error)}
                        }
                    }
                }catch(skip:AlreadyOffAtRegistration){publish(BatchResult(pkg,skippedAlreadyOff=skip.snapshot))}
                catch(error:Exception){if(error is JournalPersistenceException)storageFailed=true;publish(BatchResult(pkg,error=error.message?:"연결 또는 현재 상태 확인 필요"))}
                continue
            }
            if(waiting.isEmpty())break
            try{wait((waiting.minOf{it.due}-elapsed()).coerceAtLeast(1))}
            catch(error:Exception){
                stopped=true;reason="작업 결과를 확인하지 못했어요. 등록 기록은 그대로예요."
                waiting.toList().forEach{
                    if(storageFailed)publish(BatchResult(it.operation.before.identity.packageName,it.operation.checkpoint,JournalPersistenceException().message!!))
                    else {it.operation.phase=FailureEvidence.Phase.WAIT;failure(it.operation,error)}
                }
                waiting.clear()
            }
        }
        HideWindowOutcome(packages.take(cursor).map{results.getValue(it)},cursor,stopped,reason,storageFailed||callbackFailed)
    }
    private fun verifySettled(operation:Verification) {
        for ((phase, delayMs) in listOf("immediate" to 0L, "settled_500ms" to 500L, "settled_1500ms" to 1000L)) {
            if (delayMs != 0L) { operation.phase=FailureEvidence.Phase.WAIT;wait(delayMs) }
            checkSettled(operation,phase)
        }
    }
}

object Reconcile {
    private fun review(entry:Entry)=entry.state in listOf(TargetState.FAILED_ROLLBACK,TargetState.SHARED_UID_CHANGED,TargetState.NEEDS_REVIEW)
    private fun pending(entry: Entry) = entry.state in listOf(TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE,TargetState.PENDING_SHOW)
    // An uninstalled app stays MISSING_TARGET: as a re-apply target it would stop the restart job's batch (audit H-1).
    private fun marks(entry: Entry) = entry.enabled && !entry.managementExcluded && !review(entry) && !pending(entry) && entry.state != TargetState.MISSING_TARGET
    fun boot(entry: Entry) = if (marks(entry)) entry.copy(state = TargetState.NEEDS_REAPPLY_BOOT) else entry
    fun update(entry: Entry) = if (marks(entry)) entry.copy(state = TargetState.NEEDS_REAPPLY_UPDATE) else entry
    /** PACKAGE_REPLACED can arrive after the hold has already observed that very update. */
    fun observedUpdate(entry: Entry, current: Identity?): Entry {
        if (current == null || !entry.identity.sameInstall(current)) return entry
        if (entry.manualHold && !entry.holdUpdateKnown) return entry.recordHoldUpdate(current)
        return if (entry.identity.sameUpdate(current)) entry else update(entry)
    }
    /** A lock whose app is verifiably back at its original (same install, owner, firmware and other permission state):
     *  nothing is uncertain any more. It drops to "다시 확인 필요" without a write; from there the usual rules apply
     *  (an update since then makes it "재적용 필요", as after any failed check).
     *  Otherwise the lock had no way out in the app (QA, 2026-10-18: an update landed during the checks). */
    private fun original(entry:Entry,s:Snapshot?,firmware:String)=entry.state==TargetState.FAILED_ROLLBACK&&s!=null&&entry.firmware==firmware&&
        entry.identity.sameInstall(s.identity)&&LockedRestore.ownerVerified(entry,s)&&
        s.bit==entry.originalBit&&entry.invariantDigest.isNotBlank()&&entry.invariantDigest==s.invariantDigest()
    fun read(entry: Entry, snapshot: Snapshot?, firmware: String, bootSession: String,all:Map<String,Snapshot?> = emptyMap(),freshRead:(()->Snapshot?)?=null): Entry {
        if(entry.managementExcluded)return entry
        // Scan results can precede the hold or the journal row. Confirm the installed
        // version when establishing the baseline or when a cached result would replace it.
        val verifyHold = entry.groupIdentities.isEmpty() && snapshot != null && (
            original(entry,snapshot,firmware) ||
            (entry.state==TargetState.PENDING_HIDE && !entry.changedByUs && !entry.retryHide) ||
            (entry.manualHold && (!entry.holdUpdateKnown || !entry.identity.sameUpdate(snapshot.identity))))
        val current = if (verifyHold && freshRead != null) {
            freshRead() ?: return entry
        } else snapshot
        return reconcileObserved(entry,current,firmware,bootSession,all,freshRead)
    }
    private fun reconcileObserved(entry: Entry, snapshot: Snapshot?, firmware: String, bootSession: String,all:Map<String,Snapshot?>,confirmLocationRemoval:(()->Snapshot?)?): Entry {
        if(entry.groupIdentities.isNotEmpty())return SharedGroupReconcile.read(entry,all,firmware,bootSession)
        // After an explicit re-enable, a verified different installation is not the old locked target.
        // Retain the old original/evidence as an inactive record; only a later manual add records the new app.
        if(entry.managementRevision>0&&!pending(entry)&&snapshot!=null&&!entry.identity.sameInstall(snapshot.identity))
            return entry.copy(state=TargetState.INACTIVE_INSTALL,enabled=false)
        if (review(entry)) {
            if (snapshot == null || !original(entry,snapshot,firmware)) return entry
            return entry.recordHoldUpdate(snapshot.identity).copy(state=TargetState.FAILED_SAFE,bootSession=bootSession,changedByUs=false,retryHide=false,error="현재 원래 표시 상태인 것을 확인했어요. 다시 확인해 주세요.")
        }
        if(entry.completedRegistration) {
            if(snapshot!=null && !entry.identity.sameInstall(snapshot.identity))
                return entry.copy(state=TargetState.INACTIVE_INSTALL)
            return if(entry.state==TargetState.NOT_APPLIED)entry else entry.copy(state=TargetState.NOT_APPLIED)
        }
        // Absence holds on any firmware; checked first so an uninstalled app is not re-applied after an update (audit H-1).
        // One missing scan result must not erase a hold. A real package removal is recorded by the receiver.
        if (snapshot == null) return if (entry.manualHold) entry else entry.copy(state = TargetState.MISSING_TARGET)
        // Once the old installation has been retired, a firmware refresh must not replace the explicit new-registration
        // state. Keep its evidence until the user registers the verified different installation with its current original.
        if (!entry.enabled && entry.state == TargetState.INACTIVE_INSTALL && !entry.identity.sameInstall(snapshot.identity)) return entry
        if (entry.firmware != firmware) return if(pending(entry)) entry.copy(error="휴대폰 업데이트 전에 끊긴 작업이 있어요. 이 앱의 상태를 다시 확인해야 해요.") else entry.copy(state = TargetState.NEEDS_RECHECK_FIRMWARE)
        if (!entry.identity.sameInstall(snapshot.identity)) return entry.copy(state = TargetState.INACTIVE_INSTALL, enabled = false)
        if(entry.sharedUserId!=null && (snapshot.peers!=listOf(snapshot.identity.packageName)||entry.sharedUserId!=snapshot.sharedUserId))return entry.copy(state=TargetState.SHARED_UID_CHANGED,retryHide=false,error="이 앱과 묶인 앱이 바뀌어서 안전을 위해 멈췄어요.")
        if (pending(entry) && (entry.invariantDigest.isBlank() || entry.invariantDigest != snapshot.invariantDigest())) return entry.copy(state=TargetState.FAILED_ROLLBACK,retryHide=false,error="작업이 중간에 끊긴 뒤 상태를 확인하지 못해서, 안전을 위해 이 앱은 더 바꾸지 않아요.")
        if (snapshot.peers != listOf(snapshot.identity.packageName)) return entry.copy(state = TargetState.SHARED_UID_BLOCKED,retryHide=false)
        if (entry.manualHold && !entry.holdUpdateKnown) return entry.recordHoldUpdate(snapshot.identity)
        // A transient grant or app-op change on the same revision is not a later update.
        // Keep the hold so an old PACKAGE_REPLACED cannot reinterpret it as automatic work.
        if (entry.manualHold && entry.identity.sameUpdate(snapshot.identity)) return entry
        // Missing declarations after a verified same-install update need no setter. Never retire a denied grant,
        // uncertain/pending rollback, or a shared permission owner; retain the original restore evidence.
        if(entry.enabled&&!pending(entry)&&entry.invariantDigest.isNotBlank()&&entry.sharedUserId==null&&snapshot.sharedUserId==null&&snapshot.peersAuthoritative&&
            !snapshot.fineDeclared&&!snapshot.coarseDeclared&&!snapshot.fineGranted&&!snapshot.coarseGranted&&!snapshot.backgroundGranted&&
            (entry.identity.versionCode!=snapshot.identity.versionCode||entry.identity.lastUpdateTime!=snapshot.identity.lastUpdateTime)) {
            // A cached scan alone cannot permanently retire management. Re-read this candidate before saving.
            val confirmed=confirmLocationRemoval?.invoke()
            if(confirmed!=null&&snapshot.invariantEquals(confirmed,snapshot.bit))
                return entry.copy(enabled=false,state=TargetState.NOT_APPLIED,retryHide=false,locationRetired=true,error="")
            if(confirmLocationRemoval!=null)return read(entry,confirmed,firmware,bootSession,all)
        }
        if (!snapshot.safe()) return entry.copy(state = TargetState.UNSUPPORTED_STATE)
        if (!entry.enabled) return entry
        if (!pending(entry) && (entry.identity.versionCode != snapshot.identity.versionCode || entry.identity.lastUpdateTime != snapshot.identity.lastUpdateTime || entry.state == TargetState.NEEDS_REAPPLY_UPDATE)) return entry.copy(state = TargetState.NEEDS_REAPPLY_UPDATE)
        if (entry.invariantDigest.isBlank() || entry.invariantDigest != snapshot.invariantDigest()) return entry.copy(state=TargetState.UNSUPPORTED_STATE,error="앱의 권한이나 상태가 등록할 때 기록과 맞지 않아요. 직접 확인해 주세요.")
        // An interrupted "표시 켜기" (app closed mid-way): the invariants still match, so whether the app is ON (target
        // reached) or still OFF, that is its real state. It is unregistered with that state as its value from now on.
        if (entry.state == TargetState.PENDING_SHOW) return entry.copy(state = TargetState.NOT_APPLIED, enabled = false, changedByUs = false, originalBit = snapshot.bit)
        if (entry.state == TargetState.PENDING_RESTORE && snapshot.bit == entry.originalBit) return entry.copy(state = TargetState.NOT_APPLIED, enabled = false, changedByUs = false)
        if (entry.state == TargetState.PENDING_HIDE) {
            val retry = !entry.restoreRequested && (entry.changedByUs || entry.retryHide)
            val held = if (retry) entry else entry.recordHoldUpdate(snapshot.identity)
            return held.copy(state = TargetState.FAILED_SAFE, retryHide = retry,
                bootSession = if (retry) entry.bootSession else bootSession, error = "숨김이 유지되는지 다시 확인해야 해요.")
        }
        if (entry.state == TargetState.FAILED_SAFE) return entry
        if (!entry.settlingVerified) return entry.copy(state=TargetState.FAILED_SAFE,
            bootSession=if (entry.retryHide) entry.bootSession else bootSession,error="숨김이 유지되는지 다시 확인해야 해요.")
        // An event marker stays conservative even if early boot/update temporarily still reads OFF.
        if (entry.bootSession != bootSession || entry.state == TargetState.NEEDS_REAPPLY_BOOT) return entry.copy(state = TargetState.NEEDS_REAPPLY_BOOT)
        if (entry.identity.versionCode != snapshot.identity.versionCode || entry.identity.lastUpdateTime != snapshot.identity.lastUpdateTime || entry.state == TargetState.NEEDS_REAPPLY_UPDATE) return entry.copy(state = TargetState.NEEDS_REAPPLY_UPDATE)
        return entry.copy(state = if (snapshot.bit == 0) TargetState.APPLIED else TargetState.NEEDS_REAPPLY_POLICY)
    }
}
