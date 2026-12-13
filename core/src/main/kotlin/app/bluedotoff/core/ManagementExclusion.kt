package app.bluedotoff.core

/** A local management choice, never a restoration result or permission to bypass an old lock. */
object ManagementExclusion {
    fun canExclude(entry:Entry)=entry.enabled && !entry.managementExcluded && entry.state in
        setOf(TargetState.FAILED_ROLLBACK,TargetState.SHARED_UID_CHANGED,TargetState.NEEDS_REVIEW)

    fun unit(entries:List<Entry>,packageName:String):List<Entry> {
        val selected=entries.singleOrNull{it.identity.userId==0&&it.identity.packageName==packageName}
            ?:throw SafetyException("관리 기록이 바뀌었어요. 다시 확인해 주세요.")
        if(selected.groupIdentities.isEmpty())return listOf(selected)
        val identities=selected.groupIdentities
        val group=identities.map{id->entries.singleOrNull{it.identity==id}}
        if(group.any{it==null}||group.filterNotNull().any{it.groupIdentities!=identities})
            throw SafetyException("묶음에 든 앱의 기록을 모두 확인해야 해요.")
        return group.filterNotNull()
    }

    fun changed(expected:List<Entry>,exclude:Boolean):List<Entry> {
        require(expected.isNotEmpty() && expected.map{it.identity.packageName}.distinct().size==expected.size && expected.all{it.identity.userId==0})
        require(unit(expected,expected.first().identity.packageName).toSet()==expected.toSet())
        if(exclude)require(expected.all{it.enabled&&!it.managementExcluded&&it.state !in
            setOf(TargetState.PENDING_HIDE,TargetState.PENDING_RESTORE,TargetState.PENDING_SHOW)} && expected.any(::canExclude))
        else require(expected.all{it.managementExcluded})
        return expected.map{require(it.managementRevision<Long.MAX_VALUE);it.copy(managementExcluded=exclude,managementRevision=it.managementRevision+1)}
    }

    /** The app also holds its connection/session owner. Started writes finish before this lock is granted. */
    fun change(journal:Journal,expected:List<Entry>,exclude:Boolean):List<Entry> = synchronized(SafetyEngine.writeLock) {
        val next=changed(expected,exclude)
        val all=journal.entries()
        if(expected.any{e->all.singleOrNull{it.identity.packageName==e.identity.packageName&&it.identity.userId==e.identity.userId}!=e})
            throw SafetyException("관리 기록이 바뀌었어요. 다시 확인해 주세요.")
        if(!journal.changeManagement(expected,exclude))throw JournalPersistenceException()
        val saved=journal.entries()
        if(next.any{e->saved.singleOrNull{it.identity.packageName==e.identity.packageName&&it.identity.userId==e.identity.userId}!=e})throw JournalPersistenceException()
        next
    }
}
