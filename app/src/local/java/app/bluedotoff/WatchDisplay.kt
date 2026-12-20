package app.bluedotoff

import app.bluedotoff.core.*

/** A single read after watch startup may certify a previous result. Only the regular
 * check or watch can reconcile changed records, retry, restore, or apply anything. */
internal fun UiModel.canConfirmWatch() = gate==Gate.READY && backgroundWatch && watchRunning &&
    !journalProblem && scopeResolved && !scopePending && !scopePreview && !pairingExpired &&
    !busy && !autoReapplying && !rechecking && !checkingRegistered && !readRetrying &&
    !readRetryInterrupted && pendingReadPackages.isEmpty() && reapplyReview==null &&
    !firmwareNotice && !blockerReminder && compatibility!=SetupFlow.OS_CHANGED &&
    visibleEntries.any { it.enabled && it.identity.packageName !in freshPackages } &&
    visibleEntries.none { it.restoreRequested || it.needsReapply }

internal data class WatchConfirmation(val snapshots:List<Snapshot>,val hidden:Set<Entry>){
    val names=snapshots.map{it.identity.packageName}.toSet()
}

internal fun confirmWatchRows(entries:List<Entry>,firmware:String,boot:String,
                             read:(String)->Snapshot):WatchConfirmation? {
    val active=entries.filter{it.enabled && !it.managementExcluded && it.state!=TargetState.MISSING_TARGET}
    if(active.isEmpty() || active.any{it.restoreRequested || !it.settlingVerified})return null
    val rows=registeredReads(active,emptySet()).associateWith { name->
        read(name).takeIf{it.identity.packageName==name}?:return null
    }
    val check=HomeCheck()
    for(e in active){
        val name=e.identity.packageName
        val snapshot=rows.getValue(name)
        if(snapshot.bit!=0 || !e.identity.sameInstall(snapshot.identity))return null
        val held=check.read(e,rows,firmware,boot){read(name)}
        if(held!=e || e.state!=TargetState.APPLIED && check.hidden[name]!=e)return null
    }
    return WatchConfirmation(rows.values.toList(),check.hidden.values.toSet())
}
