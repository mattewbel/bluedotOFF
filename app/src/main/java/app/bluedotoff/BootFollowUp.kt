package app.bluedotoff

import android.content.Context
import android.os.SystemClock
import app.bluedotoff.core.*

/** One short-lived boot check. No package names, new alarm, new transport or independent write path. */
internal object BootFollowUp {
    private fun prefs(c:Context)=c.getSharedPreferences("restart-follow-up",Context.MODE_PRIVATE)
    data class Ticket(val boot:String,val mode:String,val start:Long)
    private const val LIFETIME=45*60_000L
    // On the affected phone the reset was still spreading ~33s after unlock.
    const val SETTLE=36_000L
    const val VERIFY=50_000L

    @Synchronized fun arm(c:Context,boot:String,previous:List<Entry>) {
        if(!boot.startsWith("count:")||!RestartRecoveryJob.eligible(c))return
        val number=boot.substringAfter(':').toIntOrNull()?:return
        if(previous.none { it.identity.userId==0 && it.enabled && !it.managementExcluded && !it.restoreRequested &&
                it.bootSession.startsWith("count:") && it.bootSession.substringAfter(':').toIntOrNull()?.let { old->old in 0 until number }==true &&
                BootEvents.fromBroadcast(it,boot).state==TargetState.NEEDS_REAPPLY_BOOT })return
        val mode=WatchRecoveryJob.mode(c)?:return
        val p=prefs(c)
        if(p.getString("boot",null)==boot)return
        check(p.edit().clear().putLong("generation",generation(c)).putString("boot",boot).putString("mode",mode).putLong("start",SystemClock.elapsedRealtime()).commit())
    }
    @Synchronized fun active(c:Context,fresh:Boolean=true):Ticket? {
        val p=prefs(c)
        val start=p.getLong("start",-1)
        if(start<0 || fresh && SystemClock.elapsedRealtime()-start !in 0..LIFETIME)return null
        val boot=p.getString("boot",null)?:return null
        val mode=p.getString("mode",null)?:return null
        return Ticket(boot,mode,start).takeIf{boot==BootSession.current(c)&&mode==WatchRecoveryJob.mode(c)}
    }
    // A choice outlives process death. Completing one boot scan must not invalidate unrelated work.
    fun generation(c:Context)=prefs(c).getLong("generation",0)
    @Synchronized fun cancel(c:Context,ticket:Ticket?=null) {
        val p=prefs(c)
        if(ticket!=null&&(p.getString("boot",null)!=ticket.boot||p.getLong("start",-1)!=ticket.start))return
        if(ticket==null)p.edit().remove("start").putLong("generation",generation(c)+1).apply()
        else if(p.contains("start"))p.edit().remove("start").apply()
    }
    /** If Android lost the restart job with the app process, reconnect it to this boot at most once. */
    fun resumeMissing(c:Context,wanted:()->Boolean) {
        val ticket=active(c)?:return
        if(!wanted()||!RestartRecoveryJob.eligible(c)||ForegroundState.active||BatchRuntime.state.value.busy)return
        // Serialize periodic and one-off completions with boot, update and READY submissions.
        // Keep schedule's lock order (RestartRecoveryJob then BootFollowUp).
        synchronized(RestartRecoveryJob) {
            if(RestartRecoveryJob.usablePending(c))return
            if(!wanted() || ForegroundState.active || BatchRuntime.state.value.busy)return
            synchronized(this) {
                val p=prefs(c)
                if(p.getBoolean("resumed",false) || ticket!=active(c) || !RestartRecoveryJob.eligible(c))return
                if(RestartRecoveryJob.schedule(c,resetTries=false,onlyIfMissing=true,requiredTicket=ticket).getOrDefault(false))
                    p.edit().putBoolean("resumed",true).commit()
            }
        }
    }
    fun waitUntil(ticket:Ticket,offset:Long,wanted:()->Boolean):Boolean {
        while(wanted()) {
            val left=ticket.start+offset-SystemClock.elapsedRealtime()
            if(left<=0)return true
            SystemClock.sleep(minOf(left,500L))
        }
        return false
    }

    data class Scan(val returned:Map<String,Entry>,val unreadable:Int,val changed:Set<String>,val interrupted:Boolean=false)
    /** Called inside the authenticated connection's exclusive session. Read only APPLIED records.
     * No direct setter here. Even a confirmed return still has to pass the normal batch preflight. */
    fun scan(store:JournalStore,backend:BinderBackend,boot:String,wanted:()->Boolean):Scan {
        val entries=store.entries().filter { it.identity.userId==0 }
        val firmware=backend.compatibleFirmware()
        val interrupted=Scan(emptyMap(),0,emptySet(),interrupted=true)
        val marked=mutableListOf<Entry>()
        val changed=mutableSetOf<String>()
        var unreadable=0
        for(unit in WatchPolicy.units(entries,entries.map{it.identity.packageName}.toSet())) {
            if(unit.any { it.state!=TargetState.APPLIED||it.locationRetired||it.bootSession!=boot||it.firmware!=firmware.key })continue
            if(!wanted())return interrupted
            val fresh=try { unit.map { backend.read(it.identity.packageName) } }
                catch(_:Exception){unreadable+=unit.size;continue}
            if(fresh.none{it.bit==SENSITIVITY_BIT})continue
            if(unit.zip(fresh).all { (e,s)->e.identity==s.identity&&e.invariantDigest==s.invariantDigest() }&&
                WatchPolicy.skipReason(unit,fresh,firmware,boot)==null)marked+=unit
            else changed+=unit.map{it.identity.packageName}
        }
        if(!wanted()||!store.markReturned(marked,wanted))return interrupted
        return Scan(marked.associate{it.identity.packageName to it.copy(state=TargetState.NEEDS_REAPPLY_POLICY)},unreadable,changed)
    }
}
