package app.bluedotoff

import app.bluedotoff.core.*

/** A continuation is a new, independently preflighted batch of untouched records only. */
internal object RestartBatch {
    data class Plan(val rows:Map<String,Entry>,val groups:Map<String,List<String>>) {
        val names get()=rows.keys.toList()
    }
    fun plan(entries:List<Entry>,limit:Map<String,Entry>?=null):Plan {
        val byName=entries.filter{it.identity.userId==0}.associateBy{it.identity.packageName}
        val selected=linkedMapOf<String,Entry>()
        val groups=mutableMapOf<String,List<String>>()
        for(e in byName.values) {
            if(!e.needsReapply||WatchPolicy.retrying(e)||e.identity.packageName in selected)continue
            val ids=e.groupIdentities.ifEmpty{listOf(e.identity)}
            if(e.identity !in ids||ids.map{it.packageName}.distinct().size!=ids.size)continue
            val unit=ids.mapNotNull { id->byName[id.packageName]?.takeIf { row->
                row.identity==id && row.groupIdentities==e.groupIdentities && row.enabled &&
                !row.restoreRequested && !row.managementExcluded && !row.locationRetired &&
                (limit==null || limit[id.packageName]==row) && !WatchPolicy.retrying(row) &&
                (row.needsReapply || row.state==TargetState.APPLIED && row.settlingVerified)
            } }
            if(unit.size!=ids.size)continue
            val names=ids.map{it.packageName}
            unit.forEach { row->
                selected[row.identity.packageName]=row
                if(e.groupIdentities.isNotEmpty())groups[row.identity.packageName]=names
            }
        }
        return Plan(selected,groups)
    }

    fun rotate(base:Plan,tries:Int):Plan {
        if(tries<=0||base.rows.size<2)return base
        val units=base.names.map{base.groups[it]?:listOf(it)}.distinct()
        val index=(minOf(tries,2)*units.size/3).coerceAtLeast(1)
        return plan((units.drop(index)+units.take(index)).flatten().map{base.rows.getValue(it)})
    }

    /** Re-evaluate changed rows only as candidates for a later fresh job, never as authority to write. */
    fun outstanding(entries:List<Entry>,names:Set<String>)=plan(entries).rows.keys.any{it in names}

    fun uncertain(result:BatchResult)=!result.handled&&result.entry?.state in setOf(
        TargetState.FAILED_ROLLBACK,TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE,TargetState.PENDING_SHOW)

    /** Returns true only for a deferred run. Never schedule retries from Home counts (they include locks). */
    fun drain(initial:Plan,read:()->List<Entry>,wanted:()->Boolean,execute:(Plan)->BatchOutcome?):Boolean {
        var current=initial
        var stalls=0
        // Allow several independent windows with progress, never spin on a broken connection.
        repeat(24) {
            if(current.rows.isEmpty())return false
            if(!wanted())return true
            val result=execute(current)?:return true
            if(!wanted()||result.cleanupWarning.isNotBlank()||result.interruptedByException)return true
            val attempted=result.attemptedCount
            if(attempted==0||attempted>current.rows.size)return true
            val finished=result.results.take(attempted)
            if(finished.size!=attempted||finished.map{it.packageName}.toSet()!=current.names.take(attempted).toSet())return true
            // Uncertain writes and rollback locks end this run. A later run reads the journal anew.
            if(finished.any(::uncertain))return current.rows.size>attempted
            if(attempted==current.rows.size)return false
            stalls=if(finished.any{it.success})0 else stalls+1
            if(stalls>=3)return true
            val tail=current.names.drop(attempted).toSet()
            current=plan(read(),current.rows.filterKeys{it in tail})
        }
        return current.rows.isNotEmpty()
    }
}
