package app.bluedotoff

import android.content.Context
import android.content.pm.LauncherApps
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import app.bluedotoff.core.*

/** A completed full read is evidence only for the inventory actually observed. */
internal fun fullReadCovered(entries:List<Entry>, snapshots:List<Snapshot>, unchanged:Boolean,
                             confirmedAbsent:Set<Identity> = emptySet(), reconciled:List<Entry> = entries):Boolean {
    if(!unchanged)return false
    val observed=snapshots.associateBy{it.identity.packageName}
    fun seen(id:Identity)=observed[id.packageName]?.let{id.sameInstall(it.identity)}==true
    // Only explicit absence from this read counts. A saved MISSING_TARGET, a skipped read
    // or a missing peer in a shared transaction is not sufficient evidence.
    return entries.all { row ->
        val id=row.identity
        if(row.groupIdentities.isNotEmpty())seen(id)&&row.groupIdentities.all(::seen)
        else if(id.packageName !in observed)id in confirmedAbsent
        else if(seen(id))true
        else {
            // A new install can retire a single history row during this read. Count the
            // observation only after reconciliation, never as proof of a successful hide.
            val now=observed.getValue(id.packageName).identity
            id !in confirmedAbsent && id.userId==now.userId && now.signers.isNotEmpty() &&
                now.firstInstallTime>0 && now.firstInstallTime!=id.firstInstallTime &&
                reconciled.any{it.identity==id && it.groupIdentities.isEmpty() &&
                    !it.enabled && it.state==TargetState.INACTIVE_INSTALL}
        }
    }
}

/** A hint only. Never carry an Android callback over a pause, or accept another profile. */
internal class HomePackageObserver(context:Context, private val changed:(String)->Unit) : AutoCloseable {
    private val launchers=context.getSystemService(LauncherApps::class.java)
    private var current:LauncherApps.Callback?=null
    fun start(){
        val source=launchers ?: return
        if(current!=null)return
        val callback=object:LauncherApps.Callback(){
            override fun onPackageChanged(pkg:String,user:UserHandle){
                if(current===this && user==Process.myUserHandle())changed(pkg)
            }
            override fun onPackageAdded(pkg:String,user:UserHandle) {}
            override fun onPackageRemoved(pkg:String,user:UserHandle) {}
            override fun onPackagesAvailable(names:Array<out String>,user:UserHandle,replacing:Boolean) {}
            override fun onPackagesUnavailable(names:Array<out String>,user:UserHandle,replacing:Boolean) {}
        }
        current=callback
        try { source.registerCallback(callback,Handler(Looper.getMainLooper())) }
        catch(_:RuntimeException){ close() } // Keep the original receiver and on-open path.
    }
    override fun close(){
        val callback=current ?: return
        current=null
        try { launchers?.unregisterCallback(callback) } catch(_:RuntimeException) {}
    }
}

/** UI thread owns the queue. The worker checks the volatile lease as well as live connection and visit guards. */
internal class HomeSignals {
    companion object {
        const val SETTLE_MS=1500L
        const val MAX_PASSES=3
    }
    class Lease {
        @Volatile var valid=true
            private set
        fun cancel(){valid=false}
    }
    class Read(val lease:Lease,val records:Map<String,Entry>,val allowed:()->Boolean) {
        init { require(records.isNotEmpty()) }
        fun current()=lease.valid && allowed()
    }
    private val queued=linkedMapOf<String,Entry>()
    private var inFlight:Read?=null
    private val attempted=mutableSetOf<String>()
    private val awaitingConfirmation=mutableSetOf<String>()
    private var passes=0
    private var lease=Lease()
    fun pending()=queued.keys.toSet()
    fun discardPending(){ queued.clear() }
    fun discardReviewed(packages:Set<String>){ packages.forEach { queued.remove(it) } }
    /** Invalidate work already taken by a reader while retaining unconsumed hints. */
    fun suspendReads(){
        inFlight?.records?.forEach { (pkg,row) ->
            if(pkg !in attempted && pkg !in queued)queued[pkg]=row
        }
        inFlight=null
        lease.cancel()
        lease=Lease()
    }
    fun finish(read:Read){if(inFlight===read)inFlight=null}
    fun cancel(){
        lease.cancel()
        lease=Lease()
        queued.clear()
        inFlight=null
    }
    fun nextLink(){
        cancel()
        attempted.clear()
        awaitingConfirmation.clear()
        passes=0
    }
    // An ordinary reapply owns all overlapping signals. A *later*, independently
    // verified full read must confirm the hide before another event can qualify.
    // Neither manual nor signal-triggered writes re-arm on this link.
    fun confirmed(model:UiModel){
        if(awaitingConfirmation.isEmpty())return
        val done=awaitingConfirmation.filter { pkg ->
            pkg in model.freshPackages && model.signalEntry(pkg)?.state==TargetState.APPLIED
        }
        attempted.removeAll(done.toSet())
        awaitingConfirmation.removeAll(done.toSet())
    }
    fun attempted(targets:Collection<String>,ordinaryAuto:Boolean=false){
        if(ordinaryAuto)awaitingConfirmation.addAll(targets.filterNot { it in attempted })
        else awaitingConfirmation.removeAll(targets.toSet())
        attempted.addAll(targets)
        targets.forEach { queued.remove(it) }
    }
    fun offer(model:UiModel,pkg:String):Boolean {
        if(passes>=MAX_PASSES || pkg in attempted || !model.allowsSignal())return false
        val row=model.signalEntry(pkg) ?: return false
        if(row.state==TargetState.NEEDS_REAPPLY_POLICY)return false
        queued[pkg]=row
        return true
    }
    fun take(model:UiModel,allowed:()->Boolean):Read? {
        // Ordinary reads and 131's verified batch may have covered the hint while waiting.
        val selected=linkedMapOf<String,Entry>()
        for((pkg,prior) in queued){
            if(pkg in attempted)continue
            val row=model.entries.singleOrNull { it.identity.packageName==pkg } ?: continue
            // A covering display read may have seen a return. Never write from that read.
            // Recheck on the original signal only, with unchanged identity and original evidence.
            val returned=row.state==TargetState.NEEDS_REAPPLY_POLICY && prior.copy(state=row.state)==row
            if((returned || pkg !in model.freshPackages && prior==row) && model.signalEntry(pkg)==row)
                selected[pkg]=row
        }
        queued.clear()
        if(selected.isEmpty() || passes>=MAX_PASSES || !model.allowsSignal() || !allowed())return null
        passes++
        return Read(lease,selected,allowed).also { inFlight=it }
    }
}

internal fun UiModel.allowsSignal()=page==Page.HOME && gate==Gate.READY && autoReapply &&
    !backgroundWatch && !watchRunning && !pcOnly && !shizuku && scopeResolved && !scopePending &&
    !scopePreview && !journalProblem && !pairingExpired && !managementBusy && !readRetryInterrupted &&
    !readRetrying && reapplyReview==null && uninstallCheck==null && !uninstallPrecheckBlocked &&
    !showUninstallReadError && sharedOffer==null && !firmwareNotice && !blockerReminder

// Only a settled, registered singleton. Shared units still use the normal all-peer checks on return.
internal fun UiModel.signalEntry(pkg:String):Entry? {
    if(pkg in pendingReadPackages || approvedGroups.any{pkg in it})return null
    val row=entries.singleOrNull{it.identity.packageName==pkg} ?: return null
    if(!OpenRecheck.candidate(row) || entries.any { e -> e.groupIdentities.any { it.packageName==pkg } })return null
    return row.takeIf { it.state==TargetState.APPLIED || it.state==TargetState.NEEDS_REAPPLY_POLICY || it in hiddenAtOpen }
}

/** Do not widen a signal into the whole pending list. Only this read supplies evidence. */
internal fun UiModel.signalTargets(read:HomeSignals.Read,checked:HomeCheck):List<String> {
    if(!read.current() || !allowsSignal() || !connected || !automaticReady || lastCheckFailed ||
        rechecking || busy || checkingRegistered)return emptyList()
    return read.records.keys.filter { pkg ->
        val before=read.records.getValue(pkg)
        val row=entries.singleOrNull { it.identity.packageName==pkg } ?: return@filter false
        val live=candidates.singleOrNull { it.identity.packageName==pkg } ?: return@filter false
        if(pkg !in checked.observed || pkg !in freshPackages || pkg in pendingReadPackages ||
            before.identity!=live.identity || before.copy(state=row.state,error=row.error)!=row || live.bit==0 ||
            !live.safe() || !live.singletonVerified || !live.peersAuthoritative || live.peers!=listOf(pkg) ||
            !OpenRecheck.candidate(row) || approvedGroups.any{pkg in it} ||
            entries.any { e -> e.groupIdentities.any { it.packageName==pkg } })return@filter false
        val proof=checked.returned[pkg]
        (row.state==TargetState.NEEDS_REAPPLY_POLICY && row.needsReapply &&
            row.invariantDigest==live.invariantDigest() && before.invariantDigest==row.invariantDigest) ||
            (proof!=null && proof.held==row && !proof.hidden)
    }
}
