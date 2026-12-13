package app.bluedotoff

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.bluedotoff.core.*

/** Short read-only retries on the existing watch worker. Saved names are evidence, never execution authority. */
internal object CurrentReadRecovery {
    private class Ticket(val owner:Any,val entries:List<Entry>,val first:Long,val finished:(Set<String>)->Unit) {
        val names=entries.map{it.identity.packageName}.toSet()
        val budget=CurrentReadRetry()
        var due=0L
        var active=true
        var timer:Runnable?=null
        var deadline:Runnable?=null
        var dispatch:Runnable?=null
    }
    private val lock=Any()
    private val tickets=mutableMapOf<String,Ticket>()
    private val handler by lazy{Handler(Looper.getMainLooper())}
    private fun prefs(c:Context)=c.applicationContext.getSharedPreferences("current-read-recovery",Context.MODE_PRIVATE)
    private fun key(entries:List<Entry>)=entries.map{it.identity.packageName}.sorted().joinToString("|")
    private fun record(c:Context,add:Set<String> = emptySet(),remove:Set<String> = emptySet()):Boolean {
        val p=prefs(c);val old=p.getStringSet("unconfirmed",emptySet()).orEmpty();val names=(old+add)-remove
        if(names==old)return true
        return p.edit().putStringSet("unconfirmed",names).commit()
    }
    private fun expire(t:Ticket) {
        if(t.active&&(SystemClock.elapsedRealtime()-t.first !in 0 until CurrentReadRetry.MAX_LIFETIME_MS)){
            t.active=false;cancelTimers(t)
            // A read of progress can observe elapsed expiry before the delayed main-loop deadline.
            handler.post { LifecycleEvents.changed();t.finished(t.names) }
        }
    }
    fun pendingNames():Set<String> = synchronized(lock){tickets.values.forEach(::expire);tickets.values.filter{it.active}.flatMap{it.names}.toSet()}
    fun unconfirmedNames(c:Context):Set<String> = synchronized(lock){prefs(c).getStringSet("unconfirmed",emptySet()).orEmpty()-pendingNames()}
    fun interrupted(c:Context)=unconfirmedNames(c).isNotEmpty()
    fun admit(pkg:String):Boolean=synchronized(lock){
        val ticket=tickets.values.firstOrNull{pkg in it.names}?:return@synchronized true
        expire(ticket)
        // An exhausted episode permits a future event's one fresh observation, but never restarts its retry budget.
        if(!ticket.active)true else ticket.budget.ready("read",SystemClock.elapsedRealtime())
    }
    private fun cancelTimers(t:Ticket){t.timer?.let(handler::removeCallbacks);t.deadline?.let(handler::removeCallbacks);t.timer=null;t.deadline=null}
    /** End suppression immediately when a read fails for a different reason. Do not grant a new retry budget. */
    fun end(names:Collection<String>) {
        synchronized(lock){tickets.values.filter{t->t.names.any{it in names}}.forEach{it.active=false;cancelTimers(it)}}
        LifecycleEvents.changed()
    }
    /** A queued worker can be deferred or stop before reaching this unit. No read attempt was spent. */
    fun resumePending(names:Collection<String>) {
        synchronized(lock){tickets.values.filter{t->t.names.any{it in names}}.forEach { t ->
            expire(t)
            if(t.active&&t.timer==null)t.dispatch?.let { action ->
                t.timer=action
                if(!handler.postDelayed(action,(t.due-SystemClock.elapsedRealtime()).coerceAtLeast(1_000L))){t.active=false;cancelTimers(t)}
            }
        }}
    }
    /** Removes passive evidence only for registrations a user has removed/restored. Never called on a failed journal read. */
    fun reconcile(c:Context,entries:List<Entry>) {
        val active=entries.filter{it.enabled&&!it.managementExcluded&&it.state!=TargetState.MISSING_TARGET}.map{it.identity.packageName}.toSet()
        val removed=prefs(c).getStringSet("unconfirmed",emptySet()).orEmpty()-active
        if(removed.isNotEmpty())complete(c,removed)
    }
    fun complete(c:Context,names:Collection<String>) {
        synchronized(lock){
            tickets.entries.filter{(_,t)->t.names.any{it in names}}.map{it.key}.forEach{key->tickets.remove(key)?.let(::cancelTimers)}
            record(c,remove=names.toSet())
        }
    }
    fun cancelOwner(owner:Any) {
        synchronized(lock){tickets.entries.filter{it.value.owner===owner}.map{it.key}.forEach{key->tickets.remove(key)?.let(::cancelTimers)}}
        LifecycleEvents.changed()
    }
    fun defer(c:Context,owner:Any,entries:List<Entry>,error:Exception,isCurrent:()->Boolean,
        signal:(Set<String>)->Boolean,finished:(Set<String>)->Unit):Boolean {
        if(!CurrentReadIssue.retryable(error)||!isCurrent()||entries.isEmpty()||entries.any{it.managementExcluded})return false
        val now=SystemClock.elapsedRealtime()
        val ticket=synchronized(lock){
            val key=key(entries)
            val names=entries.map{it.identity.packageName}.toSet()
            tickets.entries.filter{it.key!=key&&it.value.names.any(names::contains)}.map{it.key}.forEach{tickets.remove(it)?.let(::cancelTimers)}
            val old=tickets[key]
            if(old!=null&&(old.owner!==owner||old.entries!=entries)){cancelTimers(old);tickets.remove(key)}
            val t=tickets.getOrPut(key){Ticket(owner,entries,now,finished)}
            expire(t)
            if(!t.active)return@synchronized null
            val due=t.budget.fail("read",now)
            if(due==null){t.active=false;cancelTimers(t);return@synchronized null}
            if(!record(c,add=t.names)){t.active=false;cancelTimers(t);return@synchronized null}
            if(t.deadline==null){
                t.deadline=Runnable {
                    val ended=synchronized(lock){if(tickets[key]!==t||!t.active)false else{t.active=false;cancelTimers(t);true}}
                    if(ended){LifecycleEvents.changed();finished(t.names)}
                }
                if(!handler.postDelayed(t.deadline!!,(t.first+CurrentReadRetry.MAX_LIFETIME_MS-now).coerceAtLeast(1L))){t.active=false;cancelTimers(t);return@synchronized null}
            }
            if(t.timer!=null&&t.due==due)return@synchronized t
            t.timer?.let(handler::removeCallbacks)
            t.due=due
            lateinit var action:Runnable
            action=Runnable { dispatch(c,t,action,isCurrent,signal,finished) }
            t.dispatch=action
            t.timer=t.dispatch
            if(!handler.postDelayed(t.timer!!,(due-now).coerceAtLeast(1L))){t.active=false;cancelTimers(t);return@synchronized null}
            t
        }
        LifecycleEvents.changed()
        return ticket!=null
    }
    private fun dispatch(c:Context,t:Ticket,action:Runnable,isCurrent:()->Boolean,signal:(Set<String>)->Boolean,finished:(Set<String>)->Unit) {
        val now=SystemClock.elapsedRealtime()
        fun isLive()=tickets[key(t.entries)]===t&&t.active&&t.timer===action
        val live=synchronized(lock){isLive()}
        if(!live)return
        val registered=runCatching{JournalStore(c).entries().associateBy{it.identity.packageName}}.getOrNull()
        val unchanged=registered!=null&&t.entries.all{registered[it.identity.packageName]==it&&WatchPolicy.eligible(it)}
        // The worker can succeed, end this episode or schedule its next attempt during the journal read.
        if(!synchronized(lock){isLive()})return
        if(!isCurrent()||!unchanged||now-t.first>=CurrentReadRetry.MAX_LIFETIME_MS){
            val ended=synchronized(lock){if(!isLive())false else{t.active=false;cancelTimers(t);true}}
            if(!ended)return
            // A user's restore/removal ends this task; failed storage or lost contact stays unconfirmed.
            if(registered!=null&&!unchanged)reconcile(c,registered.values.toList())
            LifecycleEvents.changed();finished(t.names);return
        }
        if(BatchRuntime.state.value.busy){
            val failed=synchronized(lock){if(!isLive())false else if(handler.postDelayed(action,1000L))false else{t.active=false;cancelTimers(t);true}}
            if(failed){LifecycleEvents.changed();finished(t.names)}
            return
        }
        val ready=synchronized(lock){if(!isLive())false else{t.timer=null;true}}
        if(!ready)return
        if(!signal(t.names)){
            val ended=synchronized(lock){if(tickets[key(t.entries)]!==t||!t.active||t.dispatch!==action)false else{t.active=false;cancelTimers(t);true}}
            if(ended){LifecycleEvents.changed();finished(t.names)}
        }
    }
}
