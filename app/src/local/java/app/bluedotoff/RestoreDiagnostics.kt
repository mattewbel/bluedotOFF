package app.bluedotoff

import app.bluedotoff.core.Entry
import app.bluedotoff.core.SharedGroupPolicy
import app.bluedotoff.core.Snapshot
import app.bluedotoff.core.TargetState
import android.os.Build
import java.time.Instant
import java.time.format.DateTimeFormatter

/** Anonymous counts from the existing screen snapshot, never a journal or device read. */
internal fun registrationDiagnosticLines(model: UiModel): List<String> = buildList {
    if (model.journalProblem) {
        add("Restore journal: problem; current saved counts unknown")
        add("Registered apps: unknown (applied unknown, reapply needed unknown)")
        add("Management-excluded apps: unknown (unresolved before uninstall unknown)")
        add("Unresolved before uninstall: unknown (current saved snapshot unavailable)")
        add("Missing targets: unknown (current saved snapshot unavailable)")
    } else {
        val unresolved = model.entries.filter { it.enabled && it.state != TargetState.MISSING_TARGET }
        add("Restore journal: readable saved screen snapshot; not a fresh journal or device check")
        add("Registered apps: ${model.visibleEntries.count { it.enabled }} (applied ${model.lastVerifiedAppliedCount}, reapply needed ${model.reapplyCount})")
        add("Management-excluded apps: ${model.excludedEntries.size} (unresolved before uninstall ${unresolved.count { it.managementExcluded }})")
        add("Unresolved before uninstall: ${unresolved.size} (current saved snapshot; enabled, not missing; includes excluded)")
        add("Missing targets: ${model.entries.count { it.state == TargetState.MISSING_TARGET }} (saved records)")
    }
    // This retained result can differ from the later snapshot, and null does not prove no run occurred.
    if (model.uninstallPrecheckBlocked) {
        add("Last restore-before-uninstall check: blocked before restore, no attempt started")
        return@buildList
    }
    add((model.uninstallCheck ?: model.lastUninstallLeft)?.let {
        "Last restore-before-uninstall result: $it unresolved (retained result; separate from current saved counts)"
    } ?: "Last restore-before-uninstall result: unavailable (no retained result)")
}

/** Format the existing screen model. Producing a support email never opens a session. */
internal fun restoreDiagnosticLines(
    model: UiModel,
    currentFirmwareKey: String? = null,
    reason: (String) -> String
): List<String> {
    if (model.journalProblem) return emptyList()
    val entries = model.entries.associateBy { it.identity.packageName }
    val lastReads = model.candidates.filter { it.identity.packageName in model.freshPackages }
        .associateBy { it.identity.packageName }
    val seenGroups = mutableSetOf<List<String>>()
    return buildList {
        for (entry in model.checkEntries) {
            if (entry.groupIdentities.isEmpty()) {
                val read = lastReads[entry.identity.packageName]
                add(buildString {
                    append("Needs check: single app | ")
                    append(recordedStatus(entry, reason))
                    append(" | saved error category: ").append(savedErrorCategory(entry.error))
                    append(" | ")
                    appendOperationTime(entry)
                    if (entry.restoreRequested) append(" | restore intent recorded; execution not confirmed")
                    append(" | ")
                    appendFirmwareComparison(entry, currentFirmwareKey)
                    append(" | last read: ")
                    if (read == null) append("not fresh; comparisons unknown")
                    else appendSingleLastRead(entry, read)
                    append(" | ").appendFailureEvidence(entry)
                })
                continue
            }
            val names = entry.groupIdentities.map { it.packageName }.sorted()
            if (!seenGroups.add(names)) continue
            val rows = names.map { entries[it] }
            val reads = names.mapNotNull { lastReads[it] }
            val blockers = rows.mapIndexedNotNull { index, row ->
                row?.savedBlocker()?.let { "#${index + 1} ($it)" }
            }
            val plan = when {
                blockers.isNotEmpty() -> "group restore skipped by saved state of ${blockers.joinToString()}"
                model.restorePlan(names).first.size != names.size -> "group restore skipped by linked record"
                rows.any { it == null } -> "incomplete group record"
                rows.filterNotNull().any { it.groupIdentities.map { id -> id.packageName } != names } -> "group membership differs between saved records"
                rows.filterNotNull().any { it.state in setOf(TargetState.PENDING_HIDE, TargetState.PENDING_RESTORE, TargetState.PENDING_SHOW) } -> "previous group operation needs checking before restore"
                rows.filterNotNull().map { it.originalBit }.distinct().size > 1 -> "saved original display states disagree"
                else -> "no saved-state skip; live restore checks still required"
            }
            add(buildString {
                append("Needs check: group of ${names.size} | $plan")
                rows.forEachIndexed { i, row ->
                    append(" | #${i + 1} ")
                    if (row == null) append("no saved record") else {
                        append(recordedStatus(row, reason))
                        val read = lastReads[names[i]]
                        if (read != null) appendLastRead(row, read)
                    }
                }
                append(" | last reads: ${reads.size}/${names.size}")
                if (reads.size == names.size) {
                    try {
                        SharedGroupPolicy.validate(reads)
                    } catch (e: Exception) {
                        append(", group check: " + reason(e.message.orEmpty()))
                    }
                }
            })
        }
    }
}

/** Passive on-screen diagnostics: no email intent, clipboard, new session or permission write. */
internal fun singleRestoreComparison(entry:Entry,read:Snapshot?,firmware:String?):String=buildString {
    appendFirmwareComparison(entry,firmware)
    append('\n')
    if(read==null)append("Current comparisons: unknown (no fresh read)") else appendSingleLastRead(entry,read)
    append('\n').appendFailureEvidence(entry)
}

private fun StringBuilder.appendFailureEvidence(entry:Entry) {
    val f=entry.lastFailure
    if(f==null) { append("Failure stage and time: not recorded; cause unknown");return }
    append("Latest failed attempt only (not proof of the original lock cause): ")
    append(f.operation.name).append("; observed at: ")
    if(f.recordedAt<=0)append("unknown") else append(DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(f.recordedAt)))
    append("; phase: ").append(f.phase.name).append("; category: ").append(f.category.name)
    append("; checked-setter call: ").append(f.setter.name).append(" (not proof a system setting changed)")
    append("; rollback: ").append(f.rollbackPhase.name).append('/').append(f.rollbackCategory.name).append('/').append(f.rollbackResult.name)
}

private fun savedErrorCategory(error: String): String = when (error) {
    "원래대로 되돌렸는지 확인하지 못했어요. 안전을 위해 이 앱은 더 바꾸지 않아요." -> "rollback verification unconfirmed"
    "작업이 중간에 끊긴 뒤 상태를 확인하지 못해서, 안전을 위해 이 앱은 더 바꾸지 않아요." -> "interrupted operation state unconfirmed"
    "원래 상태를 확인할 수 없어서, 안전을 위해 이 앱은 바꾸지 않았어요.",
    "이 앱과 묶인 앱이 바뀌어서 안전을 위해 멈췄어요.",
    "바꾸기 직전에 앱 상태가 바뀌어서 그대로 두었어요. 상태를 확인한 뒤 다시 시도해 주세요." -> "safety gate refusal"
    else -> "unknown"
}

private fun firmwareParts(key: String?): List<String>? {
    if (key.isNullOrBlank() || key.count { it == '|' } != 5) return null
    return key.split('|').takeIf { parts -> parts.size == 6 && parts.all { it.isNotBlank() } }
}

/** Device-level context from the caller's existing verified profile; independent of target snapshot freshness. */
private fun StringBuilder.appendFirmwareComparison(entry: Entry, currentFirmwareKey: String?) {
    val saved = firmwareParts(entry.firmware)
    val current = firmwareParts(currentFirmwareKey)
    val fingerprint = saved?.firstOrNull()?.let { savedFingerprint ->
        if (Build.FINGERPRINT.isBlank()) "unknown"
        else if (savedFingerprint == Build.FINGERPRINT) "matches (partial)" else "differs"
    } ?: "unknown"
    val full = when {
        saved == null || current == null -> "unknown"
        entry.firmware == currentFirmwareKey -> "matches"
        else -> "differs"
    }
    append("saved firmware fingerprint: ").append(fingerprint)
        .append("; full firmware profile: ").append(full)
}

private fun StringBuilder.appendOperationTime(entry: Entry) {
    append("saved operation timestamp: ")
    if (entry.lastVerifiedTime <= 0) append("unknown")
    else append(DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(entry.lastVerifiedTime)))
    if (entry.state in RESTORE_SKIP || entry.state in setOf(
            TargetState.PENDING_HIDE, TargetState.PENDING_RESTORE, TargetState.PENDING_SHOW
        )) append("; not an exact failure time; original operation kind unknown")
}

private fun StringBuilder.appendSingleLastRead(entry: Entry, read: Snapshot) {
    append("fresh")
    append(", install identity: ").append(if (entry.identity.sameInstall(read.identity)) "matches" else "differs")
    append(", saved version/update revision: ").append(if (entry.identity.sameUpdate(read.identity)) "matches" else "differs")
    append(", current vs saved original display state: ").append(if (entry.originalBit == read.bit) "matches" else "differs")
    append(", invariant conditions: ").append(when {
        entry.invariantDigest.isBlank() -> "unknown (no saved comparison)"
        entry.invariantDigest == read.invariantDigest() -> "matches"
        else -> "differs"
    })
    append(", sole owner: ").append(when {
        !read.peersAuthoritative -> "unknown (ownership not verified)"
        read.peers != listOf(entry.identity.packageName) || read.sharedUserId != entry.sharedUserId -> "differs"
        read.sharedUserId != null && !read.singletonVerified -> "unknown (shared owner not verified)"
        else -> "matches"
    })
}

private fun Entry.savedBlocker(): String? = when {
    state == TargetState.MISSING_TARGET -> "app recorded missing"
    !enabled -> "inactive record"
    state !in RESTORE_SKIP -> null
    state == TargetState.UNSUPPORTED_STATE -> "recorded conditions do not support restore"
    state == TargetState.NEEDS_REVIEW -> "safety review required"
    state == TargetState.FAILED_ROLLBACK -> "previous rollback unconfirmed"
    state == TargetState.INACTIVE_INSTALL -> "old installation record"
    state == TargetState.SHARED_UID_BLOCKED || state == TargetState.SHARED_UID_CHANGED -> "shared ownership blocked or changed"
    else -> "excluded by saved state"
}

private fun recordedStatus(entry: Entry, reason: (String) -> String) = buildString {
    append(entry.state.name)
    if (!entry.enabled) append(", inactive")
    if (entry.restoreRequested) append(", restore requested")
    if (entry.error.isNotBlank()) append(", saved reason: " + reason(entry.error))
}

private fun StringBuilder.appendLastRead(entry: Entry, read: Snapshot) {
    if (!entry.identity.sameInstall(read.identity)) {
        val saved = entry.identity
        val last = read.identity
        val fields = buildList {
            if (saved.userId != last.userId || saved.uid != last.uid) add("user or UID")
            if (saved.firstInstallTime != last.firstInstallTime) add("first-install time")
            if (saved.signers.isEmpty() || !last.signers.containsAll(saved.signers)) add("signing history")
        }
        append(", last read: install identity differs")
        if (fields.isNotEmpty()) append(" (" + fields.joinToString() + ")")
    }
    if (!read.peersAuthoritative) append(", last read: group membership unverified")
    else if (read.peers.toSet() != entry.groupIdentities.map { it.packageName }.toSet() || read.sharedUserId != entry.sharedUserId)
        append(", last read: group membership differs")
    if (entry.invariantDigest.isNotBlank() && entry.invariantDigest != read.invariantDigest())
        append(", last read: recorded permission or group conditions differ")
}
