package app.bluedotoff

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import app.bluedotoff.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Latest verified journal copies preserve complete restore evidence and user intent. */
class JournalStore internal constructor(context: Context, io: JournalFileIo) : BootVerificationJournal {
    constructor(context: Context) : this(context, JournalFileIo())
    private val base = File(context.noBackupFilesDir, "original-bit-journal.json")
    private val path = base.canonicalPath
    private val files = JournalFiles(base, BinderBackend.digest(listOf(context.packageName, context.applicationInfo.uid,
        context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime).joinToString("|").toByteArray()), io)
    // Parsing ~200 entries took ~67 ms and every commit parsed twice (measured 2026-10-11: 184 ms per commit, 74% of a
    // restore). The last parsed or written list is reused only while the file still holds exactly the bytes it came
    // from (reading and comparing ~100 KB is cheap); any difference, including corruption, falls back to a full parse
    // with the checksum check.
    companion object { private val lock = Any(); private var cached:List<Entry>?=null; private var cachedBytes:ByteArray?=null; private var cachedPath:String?=null; private var cachedPayload:String?=null; private var serialized=HashMap<Entry,String>() }
    override fun entries(): List<Entry> = synchronized(lock) { val t=System.nanoTime(); read().also{Perf.add("journalRead",t)} }
    private fun read(): List<Entry> {
        val stored=files.read { decode(it) } ?: run {cached=null;cachedBytes=null;cachedPath=null;cachedPayload=null;return emptyList()}
        return decode(stored)
    }
    private fun decode(stored:ByteArray):List<Entry> {
        cached?.let{list->if(cachedPath==path && cachedBytes?.contentEquals(stored)==true)return list}
        val root = JSONObject(String(stored,Charsets.UTF_8))
        val schema=root.getInt("schema")
        check(schema in 1..3) { "원래 상태 기록을 읽지 못해서, 안전을 위해 바꾸지 않아요." }
        val payload = root.getString("payload")
        check(BinderBackend.digest(payload.toByteArray()) == root.getString("checksum")) { "원래 상태 기록이 망가져서, 안전을 위해 바꾸지 않아요." }
        val entries=if(cachedPath==path && payload==cachedPayload)cached?:parse(JSONArray(payload)) else parse(JSONArray(payload))
        return entries.also{
            check(schema>=2 || entries.none{it.managementExcluded||it.managementRevision!=0L}) { "원래 상태 기록을 읽지 못해서, 안전을 위해 바꾸지 않아요." }
            check(entries.map{it.identity.packageName to it.identity.userId}.distinct().size==entries.size)
            cached=entries;cachedBytes=stored;cachedPath=path;cachedPayload=payload
        }
    }
    private fun parse(items:JSONArray):List<Entry> {
        return (0 until items.length()).map { index ->
            val o = items.getJSONObject(index); val signers = o.getJSONArray("signers")
            val entry=Entry(Identity(o.getString("packageName"), o.getInt("userId"), o.getInt("uid"), (0 until signers.length()).map { signers.getString(it) }, o.getLong("firstInstallTime"), o.getLong("versionCode"), o.getLong("lastUpdateTime")), o.getString("label"), o.getInt("originalBit"), o.getBoolean("enabled"), TargetState.valueOf(o.getString("state")), o.getLong("verifiedAt"), o.getString("firmware"), o.getString("boot"), o.getBoolean("changedByUs"), o.optString("error"), o.optString("invariantDigest"), o.optBoolean("settlingVerified",false),if(o.isNull("sharedUserId"))null else o.optString("sharedUserId").takeIf{it.isNotBlank()},o.optJSONArray("groupIdentities")?.let{group->(0 until group.length()).map{n->val g=group.getJSONObject(n);val ss=g.getJSONArray("signers");Identity(g.getString("packageName"),g.getInt("userId"),g.getInt("uid"),(0 until ss.length()).map{ss.getString(it)},g.getLong("firstInstallTime"),g.getLong("versionCode"),g.getLong("lastUpdateTime"))}}?:emptyList(),o.optBoolean("retryHide",false),o.optBoolean("restoreRequested",false),o.optBoolean("locationRetired",false))
            // Older manual holds kept the pre-operation revision. Learn the installed revision once without re-hiding.
            entry.copy(holdUpdateKnown=o.optBoolean("holdUpdateKnown",!entry.manualHold),lastFailure=o.optJSONObject("lastFailure")?.let(::failureEvidence),
                managementExcluded=if(o.has("managementExcluded"))o.getBoolean("managementExcluded") else false,
                managementRevision=if(o.has("managementRevision"))o.getLong("managementRevision") else 0L).also{
                check(!it.managementExcluded||it.managementRevision>0) { "원래 상태 기록을 읽지 못해서, 안전을 위해 바꾸지 않아요." }
            }
        }
    }
    override fun commit(entry: Entry): Boolean = replace(entry,null)
    override fun finishUnchanged(expected:Entry,result:Entry):Boolean =
        expected.state==TargetState.NEEDS_REAPPLY_BOOT && expected.needsReapply &&
            expected.identity==result.identity && expected.originalBit==result.originalBit &&
            expected.groupIdentities.isEmpty() && result.groupIdentities.isEmpty() && replace(result,expected)

    private fun replace(entry:Entry,expected:Entry?):Boolean = synchronized(lock) {
        val t=System.nanoTime()
        try {
            val before=read()
            if(expected!=null)require(expected in before)
            requireManagementUnchanged(before,listOf(entry))
            val all = before.filterNot { it.identity.packageName == entry.identity.packageName && it.identity.userId == entry.identity.userId } + entry
            write(all)
        } catch (_: Exception) { false }.also{Perf.add("journalCommit",t)}
    }
    override fun commitGroup(entries:List<Entry>):Boolean=synchronized(lock){try{
        require(entries.size in 2..SharedGroupPolicy.MAX_MEMBERS&&entries.map{it.identity.packageName}.distinct().size==entries.size)
        require(entries.all{it.groupIdentities==entries.first().groupIdentities}&&entries.map{it.identity}.sortedBy{it.packageName}==entries.first().groupIdentities)
        val before=read();requireManagementUnchanged(before,entries)
        val names=entries.map{it.identity.packageName}.toSet();write(before.filterNot{it.identity.userId==0&&it.identity.packageName in names}+entries)
    }catch(_:Exception){false}}
    /** One durable publication for the intent only. Actual writes still use the per-unit safety engine. */
    override fun requestRestores(expected:List<Entry>):Boolean=synchronized(lock){try {
        val before=read()
        val names=expected.associateBy{it.identity.packageName}
        require(names.size==expected.size && names.isNotEmpty())
        require(expected.all{it.identity.userId==0 && it.enabled && !it.managementExcluded && it in before})
        for(e in expected) {
            val group=e.groupIdentities
            if(group.isNotEmpty()) {
                require(group.size in 2..SharedGroupPolicy.MAX_MEMBERS && e.identity in group)
                require(group.map{it.packageName}.distinct().size==group.size)
                require(group.all{id->names[id.packageName]?.let{it.identity==id && it.groupIdentities==group}==true})
            }
        }
        val after=before.map { e ->
            if(e.identity.userId==0 && e.identity.packageName in names) e.copy(restoreRequested=true,retryHide=false) else e
        }
        requireManagementUnchanged(before,after)
        write(after)
    }catch(_:Exception){false}}
    /** Only mark complete, unchanged records from a live post-boot read. Never replace a newer choice. */
    internal fun markReturned(expected:List<Entry>,stillWanted:()->Boolean):Boolean=synchronized(lock) {
        if(expected.isEmpty())return@synchronized true
        val before=read()
        val records=expected.toSet()
        if(!before.containsAll(records)||!stillWanted())return@synchronized false
        val after=before.map { if(it in records)it.copy(state=TargetState.NEEDS_REAPPLY_POLICY) else it }
        requireManagementUnchanged(before,after)
        write(after)
    }
    fun transform(action: (Entry) -> Entry): Boolean = synchronized(lock) { try {
        val before=read();val after=before.map(action);requireManagementUnchanged(before,after);write(after)
    } catch (_: Exception) { false } }
    // Home observations only. Always read both replicas and the authority first. Their
    // normal repair/migration runs even when there is no new generation to publish.
    internal fun reconcileHome(action:(Entry)->Entry):Boolean=synchronized(lock) { try {
        val before=read()
        val after=before.map(action)
        requireManagementUnchanged(before,after)
        if(before.isNotEmpty() && before==after && before.all {
            it.state==TargetState.APPLIED && it.enabled && it.settlingVerified && it.changedByUs &&
                !it.restoreRequested && !it.managementExcluded && !it.locationRetired && !it.retryHide &&
                it.error.isEmpty() && it.lastFailure==null && it.invariantDigest.isNotBlank()
        })true else write(after)
    } catch (_:Exception){false} }
    private fun requireManagementUnchanged(before:List<Entry>,after:List<Entry>) {
        val previous=before.associateBy{it.identity.packageName to it.identity.userId}
        after.forEach{e->
            val old=previous[e.identity.packageName to e.identity.userId]
            check(e.managementExcluded==(old?.managementExcluded?:false) && e.managementRevision==(old?.managementRevision?:0L))
            // Even a callback carrying the current revision cannot reconcile an excluded record behind the user's back.
            if(old?.managementExcluded==true)check(e==old)
        }
    }
    override fun changeManagement(expected:List<Entry>,exclude:Boolean):Boolean=synchronized(lock){try {
        val before=read()
        val next=ManagementExclusion.changed(expected,exclude)
        check(expected.all{e->before.singleOrNull{it.identity.packageName==e.identity.packageName&&it.identity.userId==e.identity.userId}==e})
        val replacements=next.associateBy{it.identity.packageName to it.identity.userId}
        write(before.map{replacements[it.identity.packageName to it.identity.userId]?:it})
    }catch(_:Exception){false}}
    private fun write(items: List<Entry>): Boolean {
        check(items.map{it.identity.packageName to it.identity.userId}.distinct().size==items.size)
        // Unchanged entries reuse their JSON text from the previous write; the payload is byte-identical to
        // JSONArray(objects).toString() (elements joined by ",", object keys in insertion order).
        val previous=serialized;val next=HashMap<Entry,String>(items.size*2)
        val payload=items.joinToString(",","[","]"){e->(previous[e]?:entryJson(e).toString()).also{next[e]=it}}
        serialized=next
        return publish(items,payload)
    }
    private fun entryJson(e:Entry)=JSONObject().apply {
            put("packageName", e.identity.packageName); put("userId", e.identity.userId); put("uid", e.identity.uid); put("signers", JSONArray(e.identity.signers)); put("firstInstallTime", e.identity.firstInstallTime); put("versionCode", e.identity.versionCode); put("lastUpdateTime", e.identity.lastUpdateTime)
            put("label", e.label); put("originalBit", e.originalBit); put("enabled", e.enabled); put("state", e.state.name); put("verifiedAt", e.lastVerifiedTime); put("firmware", e.firmware); put("boot", e.bootSession); put("changedByUs", e.changedByUs); put("error", e.error)
            put("invariantDigest",e.invariantDigest)
            e.lastFailure?.let { f -> put("lastFailure",JSONObject().put("operation",f.operation.name).put("phase",f.phase.name)
                .put("category",f.category.name).put("recordedAt",f.recordedAt).put("setter",f.setter.name)
                .put("rollbackPhase",f.rollbackPhase.name).put("rollbackCategory",f.rollbackCategory.name).put("rollbackResult",f.rollbackResult.name)) }
            if(e.manualHold || !e.holdUpdateKnown)put("holdUpdateKnown",e.holdUpdateKnown)
            if(e.groupIdentities.isNotEmpty())put("groupIdentities",JSONArray(e.groupIdentities.map{id->JSONObject().put("packageName",id.packageName).put("userId",id.userId).put("uid",id.uid).put("signers",JSONArray(id.signers)).put("firstInstallTime",id.firstInstallTime).put("versionCode",id.versionCode).put("lastUpdateTime",id.lastUpdateTime)}))
            put("settlingVerified",e.settlingVerified);put("retryHide",e.retryHide);put("restoreRequested",e.restoreRequested);put("locationRetired",e.locationRetired);put("sharedUserId",e.sharedUserId?:JSONObject.NULL)
            if(e.managementRevision>0){put("managementExcluded",e.managementExcluded);put("managementRevision",e.managementRevision)}
        }
    private fun failureEvidence(o:JSONObject)=FailureEvidence(
        enumValue(o,"operation",FailureEvidence.Operation.UNKNOWN),enumValue(o,"phase",FailureEvidence.Phase.UNKNOWN),
        enumValue(o,"category",FailureEvidence.Category.UNKNOWN),o.optLong("recordedAt",0).coerceAtLeast(0),
        enumValue(o,"setter",FailureEvidence.Setter.UNKNOWN),enumValue(o,"rollbackPhase",FailureEvidence.RollbackPhase.UNKNOWN),
        enumValue(o,"rollbackCategory",FailureEvidence.Category.UNKNOWN),enumValue(o,"rollbackResult",FailureEvidence.RollbackResult.UNKNOWN))
    private inline fun <reified T:Enum<T>> enumValue(o:JSONObject,key:String,unknown:T):T=enumValues<T>().firstOrNull{it.name==o.optString(key)}?:unknown
    private fun publish(items:List<Entry>,payload:String): Boolean {
        val stored=files.writePayload(payload) { candidate -> decode(candidate) }
        cached=items.toList();cachedBytes=stored;cachedPath=path;cachedPayload=payload
        return true
    }
}

object BootSession {
    fun current(context: Context): String {
        val count = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        // BOOT_COUNT is read-only; fallback wall-clock boot estimate is conservative and rounded.
        return if (count >= 0) "count:$count" else "estimate:${(System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60000}"
    }
}
