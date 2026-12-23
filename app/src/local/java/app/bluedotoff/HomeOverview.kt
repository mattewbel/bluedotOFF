package app.bluedotoff

import androidx.core.content.edit
import android.content.Context
import android.content.SharedPreferences
import app.bluedotoff.core.Entry
import app.bluedotoff.core.Snapshot
import app.bluedotoff.core.TargetState

/** Only an unchanged, already confirmed group can survive a newer read on this link. */
internal fun UiModel.retainedReviewEvidence(only:Set<String>,snapshots:List<Snapshot>):Map<Entry,Snapshot>{
    if(hiddenAtReview.isEmpty() || !connected || journalProblem || lastCheckFailed)return emptyMap()
    val read=snapshots.associateBy { it.identity.packageName }
    val reviewed=hiddenAtReview.entries.associateBy { it.key.identity.packageName }
    val current=entries.toSet()
    return hiddenAtReview.filterKeys{e->
        val unit=e.groupIdentities.ifEmpty{listOf(e.identity)}
        val touched=only.isEmpty() || unit.any{it.packageName in only || it.packageName in read}
        unit.all { id ->
            val prior=reviewed[id.packageName]?:return@all false
            prior.key in current && (!touched || id.packageName in freshPackages && read[id.packageName]?.let {
                prior.value.identity==it.identity && prior.value.invariantEquals(it,0)
            }==true)
        }
    }
}

// Earlier evidence alone never marks an app current. A later read must see the same
// entry and independently match the previously checked hidden settings.
internal fun UiModel.recheckedBoot(only:Set<String>,snapshots:List<Snapshot>):Pair<Set<Entry>,Map<Entry,Snapshot>> {
    if(previousBootReview.isEmpty() || autoReapply || journalProblem || lastCheckFailed || firmwareNotice)
        return emptySet<Entry>() to emptyMap()
    val read=snapshots.associateBy{it.identity.packageName}
    val fresh=mutableMapOf<Entry,Snapshot>()
    val previous=previousBootReview.filterTo(mutableSetOf()) { e->
        val pkg=e.identity.packageName
        if(e !in entries || pkg in pendingReadPackages)return@filterTo false
        if(only.isNotEmpty() && pkg !in only && pkg !in read)return@filterTo true
        val s=read[pkg]?:return@filterTo false
        if(pkg !in freshPackages || s.bit!=0 || e.identity!=s.identity || !s.peersAuthoritative ||
            s.sharedUserId!=null || s.peers!=listOf(pkg) || s.invariantDigest()!=e.invariantDigest)return@filterTo false
        if(connected)fresh[e]=s
        true
    }
    return previous to fresh
}

// Keep the contradiction only for the same row and the same detail reading.
// Losing a connection cannot turn a newer warning into an older success.
internal fun UiModel.withDetailRead(s: Snapshot): UiModel {
    val pkg=s.identity.packageName
    val prior=visibleAtDetail.filter { (entry,read) ->
        entry.identity.packageName!=pkg && entry in entries && candidates.any { it===read }
    }
    val row=entries.firstOrNull { it.identity.packageName==pkg && it.state==TargetState.APPLIED }
    return copy(candidates=candidates.filterNot { it.identity.packageName==pkg }+s,
        visibleAtDetail=if(row!=null && s.bit!=0)prior+(row to s) else prior)
}

/** Presentation only. A pending check is neither a verified result nor a reason to change a setting. */
internal class HomeOverview(private val m: UiModel) {
    private val active = if (m.journalProblem) emptyList() else m.visibleEntries.filter { it.enabled }
    val total = active.size
    private fun protected(e: Entry) = e.restoreRequested || e.state in listOf(
        TargetState.FAILED_ROLLBACK, TargetState.NEEDS_REVIEW, TargetState.SHARED_UID_CHANGED
    )
    fun pending(e: Entry) = e.enabled && !protected(e) && e.identity.packageName in m.pendingReadPackages
    val waiting = active.count(::pending)
    // A fresh detail read can contradict a saved hidden result.
    private val retainedWarnings = m.visibleAtDetail.filterKeys { it in active }.values.associateBy { it.identity.packageName }
    private val visibleAgain = m.candidates.asSequence()
        .filter { it.bit!=0 && (m.connected && it.identity.packageName in m.freshPackages ||
            retainedWarnings[it.identity.packageName]===it) }
        .map { it.identity.packageName }.toSet()
    private val reviewed = if(m.connected && !m.lastCheckFailed && !m.readRetryInterrupted)
        m.hiddenAtReview.entries.mapNotNullTo(mutableSetOf()) { (entry,proof) ->
            entry.takeIf { it in active && !protected(it) && !pending(it) && it.settlingVerified &&
                it.identity.packageName !in visibleAgain && proof.bit==0 && it.identity.sameInstall(proof.identity) }
        } else emptySet()
    // Display-only proof from two matching review reads in this activity. It is
    // never live evidence and is not consulted by selection, restore or automatic work.
    private val previousBoot = if(m.autoReapply || m.lastCheckFailed || m.readRetryInterrupted ||
        m.firmwareNotice || m.journalProblem || m.scopePreview || m.scopePending) emptySet() else
        m.previousBootReview.filterTo(mutableSetOf()) { e ->
            e in active && !pending(e) && e.state==TargetState.NEEDS_REAPPLY_BOOT && e.needsReapply &&
                e.identity.packageName !in m.freshPackages && e.identity.packageName !in visibleAgain
        }
    private val checked = active.filter {
        !pending(it) && !it.restoreRequested && it.settlingVerified && it.identity.packageName !in visibleAgain &&
            (it.state == TargetState.APPLIED || it in reviewed || it in previousBoot ||
                m.connected && it.identity.packageName in m.freshPackages && it in m.hiddenAtOpen)
    }
    private val checkedNames = checked.map { it.identity.packageName }.toSet()
    // A fresh detail read can invalidate an otherwise settled APPLIED row.
    fun keepWhenFolded(e: Entry) = !e.enabled || e.state != TargetState.APPLIED || e.identity.packageName !in checkedNames
    val confirmed = checked.size
    val refreshing = m.readRetrying || m.autoReapplying || m.checkingRegistered || m.rechecking
    val direct = active.filter {
        !pending(it) && it.identity.packageName !in checkedNames && !it.needsReapply && (!refreshing || protected(it))
    }
    val retrying = !m.journalProblem && (m.readRetrying || waiting > 0)
    // A foreground retry has no target list. Don't convert its saved results into a live count.
    private val remaining=m.reapplyEntries.filterNot { it in reviewed || it in previousBoot }
    val manual = if (m.journalProblem || refreshing) 0 else remaining.size
    private val live = m.connected && !m.lastCheckFailed && !m.readRetryInterrupted && !refreshing && !m.busy
    val needsCheck = manual > 0 && (!live || remaining.any { it.identity.packageName !in m.freshPackages })
    val manualLabel get() = if(needsCheck) "다시 확인할 앱 ${manual}개" else "다시 적용할 앱 ${manual}개"
    // Review evidence is scoped to this screen and invalidated on change or disconnect.
    // It can complete the display, never mark a full scan or authorize a write.
    val current = live && active.all { it.identity.packageName in m.freshPackages || it in reviewed }
    private val lastAll = !current && !refreshing && total == confirmed &&
        !m.busy && !m.lastCheckFailed && !m.readRetryInterrupted
    val previous = lastAll && total>0 && !m.journalProblem && !m.pairingExpired &&
        !m.firmwareNotice && !m.scopePending && !m.scopePreview &&
        m.compatibility!=app.bluedotoff.core.SetupFlow.OS_CHANGED &&
        !app.bluedotoff.adb.AutoBlocker.isGuide(m.compatibility)
    val headline get() = when {
        m.journalProblem -> "복원 기록을 확인하지 못했어요"
        direct.isNotEmpty() -> "앱 ${direct.size}개를 확인해 주세요"
        m.autoReapplying -> "다시 숨기고 있어요"
        refreshing -> "확인 중"
        needsCheck -> "다시 확인할 앱이 있어요"
        manual > 0 -> "다시 숨길 앱이 있어요"
        waiting > 0 -> "앱 ${waiting}개를 확인하고 있어요"
        m.readRetryInterrupted || m.lastCheckFailed -> "다시 확인해 주세요"
        total == 0 && m.welcomeHome(this) -> "파란 점을 숨길 앱을 골라 주세요"
        total == 0 -> "숨길 앱을 골라 주세요"
        current && total == confirmed -> "모두 숨겨졌어요"
        lastAll -> "지난번엔 모두 숨겨졌어요"
        else -> "다시 확인해 주세요"
    }
    val summary get() = when {
        total == 0 -> null
        lastAll -> "등록 앱 ${total}개"
        !current -> "마지막 확인 때 ${confirmed}개 숨김"
        current && total == confirmed -> "등록 앱 ${confirmed}개 확인 완료"
        else -> "등록한 ${total}개 중 ${confirmed}개 숨김 확인"
    }
    fun status(e: Entry) = when {
        pending(e) -> "자동 확인 중"
        e.state == TargetState.FAILED_ROLLBACK -> "변경 잠금"
        e in reviewed -> "숨김 확인"
        e.state == TargetState.APPLIED && e.identity.packageName in visibleAgain -> "확인 필요"
        e.identity.packageName in checkedNames && current -> "숨김 확인"
        e.identity.packageName in checkedNames -> "지난번 숨김 확인"
        refreshing && !protected(e) && e.enabled -> "마지막 확인 기준"
        e.needsReapply && (!live || e.identity.packageName !in m.freshPackages) &&
            e.state in listOf(TargetState.NEEDS_REAPPLY_BOOT,TargetState.NEEDS_REAPPLY_POLICY,
                TargetState.NEEDS_REAPPLY_UPDATE) -> "지난 확인 때 재적용 필요"
        else -> m.status(e)
    }
}

// An unreadable journal, a stale read or stopped watch is not a first visit.
internal fun UiModel.welcomeHome(o: HomeOverview) =
    gate == Gate.READY && !journalProblem && visibleEntries.isEmpty() && o.current &&
        !o.refreshing && !o.retrying && !pairingExpired && !scopePending && !firmwareNotice &&
        !watchStarting && (!backgroundWatch || watchRunning) && pendingReadPackages.isEmpty()

/** App updates only. Never compare firmware, write the journal or change the watch setting. */
internal object UpgradeNotice {
    private const val SEEN = "lastAppBuildSeen"
    private const val PENDING = "showUpdatedSettings"
    fun onOpen(c: Context, prefs: SharedPreferences): Boolean {
        val version = BuildConfig.VERSION_CODE
        val previous = prefs.getInt(SEEN, 0)
        if (previous == version) return prefs.getBoolean(PENDING, false)
        // Builds before 107 did not save a version. A fresh install has no previous welcome.
        val updated = prefs.getBoolean("welcomed", false) && if (previous > 0) previous < version else runCatching {
            val info = c.packageManager.getPackageInfo(c.packageName, 0)
            info.firstInstallTime > 0 && info.lastUpdateTime > info.firstInstallTime
        }.getOrDefault(false)
        prefs.edit { putInt(SEEN, version); putBoolean(PENDING, updated) }
        return updated
    }
    fun dismiss(prefs: SharedPreferences) = prefs.edit { remove(PENDING) }
}
