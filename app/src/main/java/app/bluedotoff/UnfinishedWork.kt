package app.bluedotoff

import android.content.Context
import app.bluedotoff.core.Entry
import app.bluedotoff.core.TargetState

/**
 * A local, display-only reminder. A name in this set grants no permission to operate on
 * any installation. Resolving a row always opens the ordinary, freshly checked detail screen.
 */
internal object UnfinishedWork {
    data class Pending(val add:Set<String> = emptySet(), val restore:Set<String> = emptySet()) {
        val size get()=add.size+restore.size
        fun reconcile(entries:List<Entry>):Pending {
            val known=entries.filter{it.identity.userId==0}.associateBy{it.identity.packageName}
            return Pending(add.filterTo(linkedSetOf()){pkg->
                val e=known[pkg]
                e==null || (e.enabled && e.state!=TargetState.MISSING_TARGET &&
                    !e.managementExcluded && !e.restoreRequested && !e.locationRetired &&
                    !(e.enabled && e.state==TargetState.APPLIED && e.settlingVerified))
            },restore.filterTo(linkedSetOf()){pkg->
                known[pkg]?.let{it.enabled && !it.managementExcluded && it.state!=TargetState.MISSING_TARGET}==true
            })
        }
    }

    private fun prefs(c:Context)=c.getSharedPreferences("unfinished-choices",Context.MODE_PRIVATE)
    private fun current(c:Context)=Pending(prefs(c).getStringSet("add",null).orEmpty().toSet(),
        prefs(c).getStringSet("restore",null).orEmpty().toSet())
    private fun write(c:Context,p:Pending)=prefs(c).edit().putStringSet("add",p.add)
        .putStringSet("restore",p.restore).commit()

    // Never prune from a partially loaded screen. A failed journal read leaves all markers intact.
    @Synchronized fun read(c:Context,entries:List<Entry>?=null):Pending = runCatching {
        val p=current(c)
        if(p.size==0 || BatchRuntime.state.value.busy)return@runCatching Pending()
        val next=p.reconcile(entries?:JournalStore(c).entries())
        if(next!=p)write(c,next)
        next
    }.getOrDefault(Pending())

    @Synchronized fun dismiss(c:Context,shown:Pending) = runCatching {
        val p=current(c)
        write(c,Pending(p.add-shown.add,p.restore-shown.restore))
    }.getOrDefault(false)

    // Issued only after the manual batch acquires ownership. Never suppress a requested
    // restore or alter its journal if the reminder storage is unavailable.
    @Synchronized fun begin(c:Context,targets:Set<String>,hide:Boolean) = runCatching {
        val p=current(c)
        val next=if(hide)Pending(p.add+targets,p.restore-targets) else Pending(p.add-targets,p.restore+targets)
        if(next!=p)write(c,next) else true
    }.getOrDefault(false)

    @Synchronized fun finish(c:Context,outcome:BatchOutcome) = runCatching {
        val p=current(c)
        if(p.size==0)return@runCatching true
        val done=outcome.results.filter{it.handled}.map{it.packageName}.toSet()
        val left=if(outcome.hide)p.copy(add=p.add-done) else p.copy(restore=p.restore-done)
        val next=if(outcome.entries.isEmpty())left else left.reconcile(outcome.entries)
        if(p!=next)write(c,next) else true
    }.getOrDefault(false)
}
