package app.bluedotoff

import androidx.core.content.edit
import android.content.Context
import android.content.SharedPreferences
import app.bluedotoff.core.Entry
import app.bluedotoff.core.TargetState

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
    private val visibleAgain = if(m.connected) m.candidates.asSequence()
        .filter { it.bit!=0 && it.identity.packageName in m.freshPackages }
        .map { it.identity.packageName }.toSet() else emptySet()
    private val checked = active.filter {
        !pending(it) && !it.restoreRequested && it.settlingVerified && it.identity.packageName !in visibleAgain &&
            (it.state == TargetState.APPLIED ||
                m.connected && it.identity.packageName in m.freshPackages && it in m.hiddenAtOpen)
    }
    private val checkedNames = checked.map { it.identity.packageName }.toSet()
    val confirmed = checked.size
    val refreshing = m.readRetrying || m.autoReapplying || m.checkingRegistered || m.rechecking
    val direct = active.filter {
        !pending(it) && it.identity.packageName !in checkedNames && !it.needsReapply && (!refreshing || protected(it))
    }
    val retrying = !m.journalProblem && (m.readRetrying || waiting > 0)
    // A foreground retry has no target list. Don't convert its saved results into a live count.
    val manual = if (m.journalProblem || refreshing) 0 else m.reapplyCount
    val current = m.connected && !m.lastCheckFailed && !m.readRetryInterrupted && !m.readRetrying &&
        !m.rechecking && !m.checkingRegistered && !m.busy && !m.autoReapplying && active.all { it.identity.packageName in m.freshPackages }
    private val lastAll = !current && !refreshing && total == confirmed &&
        !m.busy && !m.lastCheckFailed && !m.readRetryInterrupted
    val headline get() = when {
        m.journalProblem -> "복원 기록을 확인하지 못했어요"
        direct.isNotEmpty() -> "앱 ${direct.size}개를 확인해 주세요"
        m.autoReapplying -> "다시 숨기고 있어요"
        refreshing -> "확인 중"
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
        else -> "등록한 ${total}개 중 ${confirmed}개 숨김 확인"
    }
    fun status(e: Entry) = when {
        pending(e) -> "자동 확인 중"
        e.state == TargetState.FAILED_ROLLBACK -> "변경 잠금"
        e.state == TargetState.APPLIED && e.identity.packageName in visibleAgain -> "확인 필요"
        e.identity.packageName in checkedNames && current -> "숨김 확인"
        e.identity.packageName in checkedNames -> "지난번 숨김 확인"
        refreshing && !protected(e) && e.enabled -> "마지막 확인 기준"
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
