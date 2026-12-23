package app.bluedotoff

import app.bluedotoff.core.*

/** A switch-off retires the current run even if the same switch is immediately turned back on. */
internal class OpenAutoChoice {
    @Volatile private var choice=Any()
    fun cancel() { choice=Any() }
    fun permit(automatic:Boolean,enabled:()->Boolean):()->Boolean {
        val token=choice
        return { !automatic || (enabled() && choice===token) }
    }
}

/** Package events received after a read started are still owed on the next visit. */
internal class HomeChanges {
    private val stamps = mutableMapOf<String,Long>()
    private var next = 0L
    fun changed(pkg:String) { stamps[pkg] = ++next }
    fun mark() = next
    fun changedSince(mark:Long,packages:Set<String>)=packages.any { (stamps[it]?:0L)>mark }
    fun consumed(mark:Long, read:Set<String>?) {
        stamps.entries.removeAll { it.value <= mark && (read==null || it.key in read) }
    }
    fun remaining() = stamps.keys.toSet()
}

internal fun Set<String>.withoutChanges(entries:List<Entry>, changed:Set<String>):Set<String> {
    if(changed.isEmpty())return this
    return (this - changed) - entries.filter { e ->
        e.groupIdentities.any { it.packageName in changed }
    }.map { it.identity.packageName }.toSet()
}

/** A group member need not have its own top-level entry. Read the whole unit in either mode. */
internal fun registeredReads(entries:List<Entry>,only:Set<String>):List<String> = entries.flatMap { e ->
    val unit=listOf(e.identity.packageName)+e.groupIdentities.map { it.packageName }
    if(only.isEmpty() || unit.any { it in only })unit else emptyList()
}.distinct()

/** null skips the connection. An empty filter reads the registered set, never the installed-app picker.
 * An app can lose its indicator setting without a package broadcast reaching our receiver. */
internal fun UiModel.returnRead(changed:Set<String>, automatic:Boolean, reopened:Boolean):Set<String>? {
    if(reopened && automatic && automaticReady && autoReapply && gate==Gate.READY &&
        scopeResolved && !scopePending && !scopePreview && !pairingExpired && !journalProblem &&
        !busy && !readRetryInterrupted && !readRetrying && reapplyReview==null && visibleEntries.any { it.enabled }) {
        return emptySet()
    }
    return returnTargets(changed,automatic).takeIf { it.isNotEmpty() }
}

internal fun UiModel.returnTargets(changed:Set<String>,automatic:Boolean):Set<String> {
    val registered=registeredReads(entries.filter{it.enabled},emptySet()).toSet()
    return changed.intersect(registered)+priorityOnReturn(automatic)
}

internal fun UiModel.priorityOnReturn(automatic:Boolean):Set<String> {
    if (!automatic || journalProblem || reapplyReview != null || readRetrying) return emptySet()
    return reapplyTargetPackages.toSet() + visibleEntries.filter {
        it.state==TargetState.UNSUPPORTED_STATE && OpenRecheck.candidate(it) &&
            it.identity.packageName !in pendingReadPackages
    }.map { it.identity.packageName }
}

/** Home-only read. Unsupported rows remain on hold for every other consumer of the journal. */
internal class HomeCheck {
    // NameNotFound is a completed observation, not fresh evidence for display or a write.
    var observed:Set<String> = emptySet()
        private set
    fun recordRead(rows:Map<String,Snapshot?>) { observed=rows.keys.toSet() }
    fun canDeferHistory(entries:List<Entry>,current:Map<String,Snapshot?>):Boolean =
        current.isNotEmpty() && current.values.none{it==null} && entries.any { e ->
            val pkg=e.identity.packageName
            val snapshot=current[pkg]?:return@any false
            snapshot.identity==e.identity && snapshot.bit==SENSITIVITY_BIT && e.enabled &&
                !e.managementExcluded && !e.restoreRequested && !e.locationRetired &&
                (e.needsReapply || returned[pkg]?.held==e)
        }
    val hidden = mutableMapOf<String,Entry>()
    val returned = mutableMapOf<String,OpenRecheck>()
    // Retire all attempted rows (including missing ones) before adding successful reads.
    fun merge(previous:UiModel, snapshots:List<Snapshot>, partial:Boolean):Pair<List<Snapshot>,Set<String>> {
        val old=if(partial)previous.candidates.filterNot { it.identity.packageName in observed } else emptyList()
        val kept=if(partial)previous.freshPackages - observed else emptySet()
        return (old+snapshots) to (kept+snapshots.map { it.identity.packageName })
    }
    fun read(e:Entry, all:Map<String,Snapshot?>, firmware:String, boot:String,
             verify:()->Snapshot?):Entry {
        val pkg=e.identity.packageName
        returned.remove(pkg)
        hidden.remove(pkg)
        val s=all[pkg]
        val held=Reconcile.read(e,s,firmware,boot,all,verify)
        if(s==null || held.state!=TargetState.UNSUPPORTED_STATE)return held
        val proof=OpenRecheck.confirm(e,held,s,firmware,boot) {
            try { verify() } catch (cancel:java.util.concurrent.CancellationException) { throw cancel }
            catch (_:Exception) { null }
        } ?: return held
        if(proof.hidden)hidden[pkg]=held else returned[pkg]=proof
        return held
    }
}

/** Captured only by the initiating Activity, never serialized or inferred from a replayed batch. */
internal class HomeBatch(private val id:Long, private val generation:Long, model:UiModel) {
    private val priorHidden=model.hiddenAtOpen
    private val prior = if(model.connected && !model.lastCheckFailed && !model.journalProblem &&
        !model.readRetryInterrupted && !model.rechecking && !model.checkingRegistered && !model.readRetrying)
        model.entries.filter { it.identity.packageName in model.freshPackages }.associateBy { it.identity.packageName }
    else emptyMap()

    fun fresh(batchId:Long, currentGeneration:Long, outcome:BatchOutcome, changed:Set<String>,
              connected:Boolean, sameScope:Boolean):Set<String> {
        if(id!=batchId || !connected || !sameScope || generation!=currentGeneration ||
            outcome.error.isNotEmpty() || outcome.cleanupWarning.isNotEmpty() || outcome.interruptedByException ||
            outcome.results.isEmpty() || outcome.results.any { !it.handled })return emptySet()
        val targets=outcome.results.mapTo(hashSetOf()){it.packageName}
        val verified=outcome.snapshots.mapTo(hashSetOf()){it.identity.packageName}
        for(e in outcome.entries){
            val pkg=e.identity.packageName
            if(pkg !in targets && prior[pkg]==e && (e.state==TargetState.APPLIED || e in priorHidden) && e.settlingVerified)verified+=pkg
        }
        return verified.withoutChanges(outcome.entries,changed)
    }
}

internal fun BatchOutcome.cleanAutomaticHide()=auto && hide && !show && !beforeUninstall &&
    error.isBlank() && cleanupWarning.isBlank() && !interruptedByException && !unsupportedFirmware &&
    results.isNotEmpty() && results.all { it.success }

internal fun UiModel.needsBatchDisplayRead() = WifiReturnCheck.ready(this) && scopeResolved &&
    !checkingRegistered && !rechecking && !lastCheckFailed && !firmwareNotice && !blockerReminder &&
    !app.bluedotoff.adb.AutoBlocker.isGuide(compatibility) && compatibility!=SetupFlow.OS_CHANGED &&
    pendingReadPackages.isEmpty() && visibleEntries.none { it.restoreRequested || it.needsReapply } &&
    visibleEntries.any { it.enabled && it.identity.packageName !in freshPackages }
