package app.bluedotoff

import app.bluedotoff.core.*

internal class PickerBulk(private val covered:Set<String>, private val inspect:List<String>, private val picked:Set<String>) {
    val enabled=covered.isNotEmpty() || inspect.isNotEmpty()
    // Preserve undo even if the user has declined to approve another group.
    val clears=covered.isNotEmpty() && covered.all{it in picked}
    val state=when {
        covered.none{it in picked}->SelectionState.NONE
        clears && inspect.isEmpty()->SelectionState.ALL
        else->SelectionState.SOME
    }
    fun toggle()=PickerSelection.toggleWithGroups(covered,inspect,picked)
}

enum class Gate { CHECKING, WELCOME, UNSUPPORTED, NOT_RUNNING, READY }
/** Home's last "최근 위치 사용 앱" card, kept across restarts for display only (never for apply or re-apply decisions). */
data class SavedRecent(val packageName:String,val label:String,val time:Long)
enum class Page { HOME, HISTORY, PICK, RESTORE, DETAIL, REAPPLY, SETTINGS, HELP, SHOW, EXCLUDED }
/** A shared-UID group big enough (or system-owned) that picking it asks first. */
data class BigGroup(val label:String,val names:List<String>,val system:Boolean)
/** A shared group left out of a selection, with the reason shown to the user. */
data class RejectedGroup(val label:String,val size:Int,val reason:String)
data class SharedOffer(val members:List<Snapshot>,val hide:Boolean=true,val loading:Boolean=false,val error:String="",val direct:Boolean=false)
/** States SafetyEngine.prepare refuses to restore; skipped in multi-app restores (mirrors batchHide). */
val RESTORE_SKIP=listOf(TargetState.INACTIVE_INSTALL,TargetState.FAILED_ROLLBACK,TargetState.SHARED_UID_BLOCKED,TargetState.SHARED_UID_CHANGED,TargetState.NEEDS_REVIEW,TargetState.UNSUPPORTED_STATE)

data class UiModel(val gate: Gate = Gate.CHECKING, val page: Page = Page.HOME, val entries: List<Entry> = emptyList(), val candidates: List<Snapshot> = emptyList(), val selected: String? = null, val connected: Boolean = false, val busy: Boolean = false, val loadingApps: Boolean = false, val notice: String = "", val compatibility: String = "기기 확인 대기", val notifications: Boolean = false, val notificationOffer: Boolean = false, val successToken: Int = 0, val freshPackages:Set<String> = emptySet(), val picked:Set<String> = emptySet(), val query:String = "", val historyAvailable:Boolean = false,val historyReadFailed:Boolean=false, val discovered:List<DiscoveredApp> = emptyList(), val filter:AppFilter = AppFilter.ALL, val homePicked:Set<String> = emptySet(),val showPicked:Set<String> = emptySet(), val batchResults:List<BatchResult> = emptyList(), val metrics:ScanMetrics = ScanMetrics(), val loadingDetail:Boolean = false, val pickerRows:List<DiscoveredApp>? = null, val historyView:HistoryView = HistoryView.APPS, val pickerView:PickerView = PickerView.CANDIDATES,val automaticReady:Boolean=false,val autoManagement:Boolean=false,val autoPermission:Boolean=false,val progress:BatchProgress?=null,val completion:BatchOutcome?=null,val wirelessWarning:String="",val operationHide:Boolean=true,val detailBack:Page=Page.HOME,val operationShow:Boolean=false,val autoReapplying:Boolean=false,val autoReapply:Boolean=true,val backgroundWatch:Boolean=false,val usbDebugging:Boolean=false,val watchRunning:Boolean=false,val wifiConnected:Boolean=false,val watchAcknowledged:Boolean=false,val uninstallCheck:Int?=null,val lastUninstallLeft:Int?=null,val uninstallPrecheckBlocked:Boolean=false,val showUninstallReadError:Boolean=false,val sharedOffer:SharedOffer?=null,val approvedGroups:List<List<String>> = emptyList(),val applicationScope:ApplicationScope=ApplicationScope.GROUPS,val scopePending:Boolean=false,val scopeResolved:Boolean=false,val scopePreview:Boolean=false,val scanProgress:ScanProgress?=null,val checkingRegistered:Boolean=false,val firmwareNotice:Boolean=false,val rejectedGroups:Set<String> = emptySet(),val reapplyNotify:Boolean=true,val rechecking:Boolean=false,val savedRecent:SavedRecent?=null,val lastCheckedAt:Long=0L,val wirelessConnecting:Boolean=false,val lastCheckFailed:Boolean=false,val pairingExpired:Boolean=false,val bigGroups:List<BigGroup> = emptyList(),val rejectedGroupList:List<RejectedGroup> = emptyList(),val reapplyHistory:List<ReapplyHistoryItem> = emptyList(),val reapplyHistoryLoading:Boolean=false,val reapplyHistoryFailed:Boolean=false,val batteryUnrestricted:Boolean?=null,val journalProblem:Boolean=false,val pageBack:Page=Page.HOME,val restoreSkipped:Int=0,val watchStarting:Boolean=false,val updateCheck:Boolean=false,val updateOffer:Boolean=false,val updateCard:String?=null,val latestVersion:String?=null,val updateChecking:Boolean=false,val updateStatus:String="",val pcOnly:Boolean = false, val shizuku:Boolean = false, val shizukuInstalled:Boolean = false, val shizukuIssue:String = "", val paired:Boolean=false, val reapplySummary:ReapplySummary?=null,val blockerReminder:Boolean=false,val reapplyReview:ReapplyReviewState?=null,val readRetrying:Boolean=false,val watchReadPending:Int=0,val readRetryInterrupted:Boolean=false, val pendingReadPackages:Set<String> = emptySet(),val managementBusy:Boolean=false,val wirelessDebugging:Boolean=false,
    val afterUpdate:Boolean=false, val filteringPicker:Boolean=false,
    // Home presentation only. Not authority for any operation.
    val hiddenAtOpen:Set<Entry> = emptySet(),
    val previousBootReview:Set<Entry> = emptySet(),
    val hiddenAtReview:Map<Entry,Snapshot> = emptyMap(),
    val visibleAtDetail:Map<Entry,Snapshot> = emptyMap()) {
    // Drawing progress follows checked targets, never drives actual work or success.
    val blueRemaining get()=when {
        busy && !managementBusy && !scopePreview && !autoReapplying -> 1f-(progress?.percent?:0)/100f
        completion!=null || allLastVerifiedApplied -> 0f
        else -> 1f
    }
    val canOperate get()=connected||automaticReady
    val watchDebuggingReady get()=usbDebugging||(shizuku&&wirelessDebugging)
    val displayApps get() = if(discovered.isNotEmpty()) discovered else candidates.map{s->DiscoveredApp(s.identity.packageName,s.label,s.identity.uid,launcher=true,access=LocationAccess(fine=s.lastLocationAccess),block=s.copy(applicationScope=applicationScope).rejectionReason(),uidClass=s.ownership.uidClass,sharedUserId=s.sharedUserId,uidPeers=s.peers)}
    // Per-row lookups, built once per model. Every change makes a new UiModel (copy), so they are never stale.
    // 1.1.4: each picker row searched every record several times (~40 ms per key typed in the full add-apps list).
    private val entriesByPackage by lazy{entries.groupBy{it.identity.packageName}}
    private val candidateByPackage by lazy{HashMap<String,Snapshot>().also{m->candidates.forEach{m.putIfAbsent(it.identity.packageName,it)}}}
    private val discoveredByUid by lazy{discovered.groupBy{it.uid}}
    private fun entriesOf(pkg:String)=entriesByPackage[pkg].orEmpty()
    val excludedEntries get()=entries.filter{it.managementExcluded}
    val outstandingBeforeUninstall get()=entries.count{it.enabled&&it.state!=TargetState.MISSING_TARGET}
    val excludedBeforeUninstall get()=entries.count{it.enabled&&it.managementExcluded&&it.state!=TargetState.MISSING_TARGET}
    // The individual detail action retains its exact failure reason. Bulk confirmation
    // does not promise a locked record even if only a single app is left.
    val managedRestoreRequest get()=entries.filter{it.enabled&&!it.managementExcluded}.map{it.identity.packageName}
    val managedRestoreCount get()=restorePlan(managedRestoreRequest,bulk=true).first.distinct().size
    private fun managementExcluded(pkg:String)=entriesOf(pkg).any{it.managementExcluded}
    val managedPackages by lazy{entries.filter{it.enabled&&!it.managementExcluded}.map{it.identity.packageName}.toSet()}
    val appHistory get() = HistoryPolicy.list(displayApps,managedPackages,HistoryView.APPS)
    // Home always summarizes curated history, independently of the selected History tab.
    val recentHistoryApp get() = appHistory.firstOrNull()
    val historyApps get() = HistoryPolicy.list(displayApps,managedPackages,historyView)
    val pickerApps get() = pickerRows ?: ScopePolicy.list(displayApps,applicationScope,filter,query,historyAvailable)
    // Use the search result, not the rows left on screen after approved groups moved to chips.
    // A manual-only selection must still be removable. Bulk add never expands it to new names.
    // Use the complete inventory for peer checks, even when a search hides some members.
    private val manualOnly by lazy {
        displayApps.filter { (it.preinstalled || discovered.isEmpty()) && leftOff(it) }
            .mapTo(hashSetOf()){it.packageName}
    }
    internal fun bulkProtected(pkg:String)=managementExcluded(pkg) || pkg in manualOnly
    internal fun pickerBulk(rows:List<DiscoveredApp> = pickerApps):PickerBulk {
        val covered=linkedSetOf<String>()
        val inspect=mutableListOf<String>()
        for(app in rows) {
            val name=app.packageName
            val members=selectionGroup(name)
            if(name in picked)covered.addAll(members.filter{it in picked})
            if(bulkProtected(name) || members.any(::bulkProtected) || app.uidPeers.any(::bulkProtected))continue
            if(canPickGroup(app))inspect.add(name)
            else if(canSelectAll(app))covered.addAll(members)
        }
        return PickerBulk(covered,inspect,picked)
    }
    fun groupChosen(pkg:String)=!managementExcluded(pkg)&&(approvedGroups.any{pkg in it}||entriesOf(pkg).any{it.enabled&&!it.managementExcluded&&it.groupIdentities.isNotEmpty()})
    fun selectionGroup(pkg:String)=if(managementExcluded(pkg))entriesOf(pkg).firstOrNull{it.groupIdentities.isNotEmpty()}?.groupIdentities?.map{it.packageName}?:listOf(pkg) else approvedGroups.firstOrNull{pkg in it}?:entriesOf(pkg).firstOrNull{it.groupIdentities.isNotEmpty()}?.groupIdentities?.map{it.packageName}?:listOf(pkg)
    fun canAct(a:DiscoveredApp)=!managementExcluded(a.packageName)&&(a.canCheck||(applicationScope==ApplicationScope.ALL&&a.check==CandidateCheck.AVAILABLE&&a.block.isEmpty())||((applicationScope!=ApplicationScope.NORMAL&&a.uidPeers.size>1)&&groupChosen(a.packageName))) && entriesOf(a.packageName).none{it.state in listOf(TargetState.FAILED_ROLLBACK,TargetState.SHARED_UID_CHANGED,TargetState.NEEDS_REVIEW)} && (candidateByPackage[a.packageName]?.let{ScopePolicy.includes(it,applicationScope)&&(it.copy(applicationScope=applicationScope).safe()||groupChosen(a.packageName))}!=false)
    /** Already hidden and verified: selecting it again would only re-check, so the picker leaves it out. */
    fun isApplied(pkg:String)=entriesOf(pkg).any{it.enabled&&!it.managementExcluded&&it.state==TargetState.APPLIED&&it.settlingVerified}
    fun restorePending(pkg:String)=entriesOf(pkg).any{it.enabled&&it.restoreRequested}
    /** Selectable in the picker: actionable and not already hidden. Applied apps stay in the main list as "적용 중". */
    fun canSelect(a:DiscoveredApp)=canAct(a)&&!isApplied(a.packageName)
    /** "전체 선택" leaves out preinstalled leftover apps: they may have been OFF from the factory, so they are picked one by
     *  one. Without the real app list (placeholder rows say "not preinstalled") no leftover app is taken. */
    fun canSelectAll(a:DiscoveredApp)=canSelect(a)&&!(leftOff(a)&&(a.preinstalled||discovered.isEmpty()))
    /** An app the user installed, with no record at all: if it is OFF when registered (the engine checks that), an earlier
     *  bluedotOFF turned it off, so ON is recorded as the original. Only fixed facts of the real app list: a later
     *  "needs check" mark (another app installed, a stopped batch) must not change it (Gemini and Codex review). */
    fun assumesOn(a:DiscoveredApp)=discovered.isNotEmpty()&&a.launcher&&!a.internalService&&!a.preinstalled&&entriesOf(a.packageName).isEmpty()
    /** Location indicator OFF (latest read) and no bluedotOFF record that could restore it, e.g. after bluedotOFF was
     *  removed and installed again. "숨김이 남은 앱" can turn it on; "앱 추가" registers it so the watch keeps it hidden. */
    fun leftOff(a:DiscoveredApp):Boolean {
        if(managementExcluded(a.packageName)||a.packageName in managedPackages||entriesOf(a.packageName).any{it.state in listOf(TargetState.FAILED_ROLLBACK,TargetState.SHARED_UID_CHANGED,TargetState.NEEDS_REVIEW)})return false
        // The latest read wins over the inventory classification, which may predate a restore to an original OFF or
        // Android's own change (GPT review 2026-10-11). Without a read, the inventory classification is used.
        val s=candidateByPackage[a.packageName]?:return PickerPolicy.alreadyNotSensitive(a)
        return a.canCheck&&a.launcher&&!a.internalService&&s.fineDeclared&&s.fineGranted&&s.fineMode in listOf(0,4)&&s.bit==0
    }
    val leftOffApps get()=displayApps.filter(::leftOff).sortedWith(compareBy<DiscoveredApp>{it.preinstalled}.thenBy{it.label.lowercase()})
    /** "숨김 풀기" (Settings → 숨김이 남은 앱) handles one app at a time. Apps sharing a UID with other apps are only listed; a single app with a
     *  shared user ID (e.g. KakaoMap) follows the same verified-singleton rule as hiding, which the engine re-checks. */
    fun canShow(a:DiscoveredApp)=leftOff(a)&&canAct(a)&&!sharesUid(a)
    fun sharesUid(a:DiscoveredApp)=a.uidPeers.size>1||a.uidClass==UidClass.MULTI_PACKAGE_SHARED_UID
    /** A shared-UID app in the whole scope that is not chosen yet: picking it checks and selects its whole group. */
    fun canPickGroup(a:DiscoveredApp)=!managementExcluded(a.packageName)&&canInspectGroup(a)&&!groupChosen(a.packageName)&&a.check!=CandidateCheck.NEEDS_CHECK&&a.packageName !in rejectedGroups&&groupMayShowIndicator(a)
    /** A shared group is offered only if some member declares precise location: groups without it never show the blue
     *  indicator and would only be rejected after reading them (e.g. NFC, MTP). Unclassified members keep the group offered. */
    private fun groupMayShowIndicator(a:DiscoveredApp)=discoveredByUid[a.uid].orEmpty().ifEmpty{listOf(a)}.any{it.indicator.eligibility!=IndicatorEligibility.INELIGIBLE_OP}
    fun canInspectGroup(a:DiscoveredApp)=!managementExcluded(a.packageName)&&applicationScope!=ApplicationScope.NORMAL&&a.uidPeers.size>1
    fun canActFromHistory(a:DiscoveredApp)=canSelect(a)&&HistoryPolicy.relevant(a,managedPackages)
    fun historyStatus(a:DiscoveredApp):String {
        if(journalProblem)return "복원 기록을 확인하지 못했어요"
        if(managementExcluded(a.packageName))return "관리에서 제외됨 · 원래 기록 보관"
        val e=entriesOf(a.packageName).lastOrNull{it.enabled}
        if(e!=null) return status(e)
        entriesOf(a.packageName).lastOrNull{it.state==TargetState.FAILED_ROLLBACK||it.state==TargetState.NEEDS_REVIEW||it.state==TargetState.SHARED_UID_CHANGED}?.let{return status(it)}
        if(a.block.isNotEmpty())return a.block
        val s=candidateByPackage[a.packageName]
        if(s!=null&&!s.safe())return "지원 안 됨 · ${s.rejectionReason()}"
        if(!HistoryPolicy.relevant(a,emptySet()))return "위치 사용 기록 · 파란 점이 뜨는 앱인지 확인 못 함"
        return if(connected && a.access.fine!=null && s?.safe()==true && s.bit!=0 && a.packageName in freshPackages) "파란 위치 표시 대상" else "등록 안 함"
    }
    // Uninstalled apps take their permission state with them: nothing to show, restore or act on.
    // Their journal records stay intact for safety; they are only hidden from the screens.
    val visibleEntries get() = entries.filter { !it.managementExcluded && it.state!=TargetState.MISSING_TARGET && (it.enabled || it.state in listOf(TargetState.FAILED_ROLLBACK, TargetState.INACTIVE_INSTALL)) }
    private val activeEntries get()=visibleEntries.filter{it.enabled}
    val allLastVerifiedApplied get()=activeEntries.isNotEmpty()&&activeEntries.all{!it.restoreRequested&&it.state==TargetState.APPLIED&&it.settlingVerified}
    val lastVerifiedAppliedCount get()=visibleEntries.count{it.enabled&&!it.restoreRequested&&it.state==TargetState.APPLIED&&it.settlingVerified}
    fun needsReapply(e:Entry)=e.needsReapply
    val reapplyEntries get()=visibleEntries.filter{needsReapply(it)&&it.identity.packageName !in pendingReadPackages}
    // Presentation order only; keep journal order and all original records intact.
    val registeredDisplayEntries get()=visibleEntries.sortedBy{!needsReapply(it)}
    val reapplyCount get()=reapplyEntries.size
    // Mirror the existing batch's indivisible shared-UID units in the confirmation.
    val reapplyTargetPackages get()=reapplyEntries.flatMap{selectionGroup(it.identity.packageName)}.distinct()
    /** Registered apps that are neither verified-applied nor waiting for a reapply (Home's "직접 확인할 앱 N개" row). */
    val checkEntries get()=activeEntries.filter{it.identity.packageName !in pendingReadPackages&&(it.restoreRequested||!(it.state==TargetState.APPLIED&&it.settlingVerified))&&!needsReapply(it)}
    val otherCheckCount get()=checkEntries.size
    /** A batch stops at the first app it cannot change, leaving every later app untouched. Uninstalled apps have
     * nothing to restore and the RESTORE_SKIP states are refused by SafetyEngine.prepare, so a multi-app restore
     * skips them up front (batchHide already excludes the same states). A single restore keeps the exact reason.
     * Returns the packages to restore and how many requested apps were skipped because they need checking. */
    fun restorePlan(requested:List<String>,bulk:Boolean=false):Pair<List<String>,Int> {
        val multi=bulk||requested.distinct().size>1
        val blocked=entries.filter{it.managementExcluded||it.state==TargetState.MISSING_TARGET||(multi&&(!it.enabled||it.state in RESTORE_SKIP))}.map{it.identity.packageName}.toSet()
        // A shared group is written as one unit, so one blocked member skips the whole group.
        val skipped=blocked+entries.filter{e->e.groupIdentities.any{it.packageName in blocked}}.flatMap{e->e.groupIdentities.map{it.packageName}}
        val needsCheck=requested.distinct().count{p->p in skipped&&entries.any{it.identity.packageName==p&&it.state in RESTORE_SKIP}}
        return requested.filterNot{it in skipped} to needsCheck
    }
    fun status(e:Entry) = if(e.managementExcluded) "관리에서 제외됨" else if(e.enabled&&e.restoreRequested) "복원을 완료하지 못했어요. 이 앱의 자동 재적용은 중지했어요." else if(e.state==TargetState.APPLIED) when {
        !e.settlingVerified -> "적용 확인 필요"
        connected&&e.identity.packageName in freshPackages -> "적용 중"
        else -> "적용 중 · 마지막 확인 기준"
    } else e.state.label()
}

