// Exact build99 reader/writer fixture; only class renamed and unrelated BootSession removed.
package app.bluedotoff

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import app.bluedotoff.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Checked fsync + atomic rename, then exact reread. Corruption never means an empty journal. */
class Legacy99JournalStore(context: Context) : Journal {
    private val base = File(context.noBackupFilesDir, "original-bit-journal.json")
    // Parsing ~200 entries took ~67 ms and every commit parsed twice (measured 2026-10-11: 184 ms per commit, 74% of a
    // restore). The last parsed or written list is reused only while the file still holds exactly the bytes it came
    // from (reading and comparing ~100 KB is cheap); any difference, including corruption, falls back to a full parse
    // with the checksum check.
    companion object { private val lock = Any(); private var cached:List<Entry>?=null; private var cachedBytes:ByteArray?=null; private var serialized=HashMap<Entry,String>() }
    override fun entries(): List<Entry> = synchronized(lock) { val t=System.nanoTime(); read().also{Perf.add("journalRead",t)} }
    private fun read(): List<Entry> {
        if (!base.exists()) return emptyList()
        val stored=base.readBytes()
        cached?.let{list->if(cachedBytes?.contentEquals(stored)==true)return list}
        val root = JSONObject(String(stored,Charsets.UTF_8))
        check(root.getInt("schema") == 1) { "원래 상태 기록을 읽지 못해서, 안전을 위해 바꾸지 않아요." }
        val payload = root.getString("payload")
        check(BinderBackend.digest(payload.toByteArray()) == root.getString("checksum")) { "원래 상태 기록이 망가져서, 안전을 위해 바꾸지 않아요." }
        val items = JSONArray(payload)
        return parse(items).also{cached=it;cachedBytes=stored}
    }
    private fun parse(items:JSONArray):List<Entry> {
        return (0 until items.length()).map { index ->
            val o = items.getJSONObject(index); val signers = o.getJSONArray("signers")
            val entry=Entry(Identity(o.getString("packageName"), o.getInt("userId"), o.getInt("uid"), (0 until signers.length()).map { signers.getString(it) }, o.getLong("firstInstallTime"), o.getLong("versionCode"), o.getLong("lastUpdateTime")), o.getString("label"), o.getInt("originalBit"), o.getBoolean("enabled"), TargetState.valueOf(o.getString("state")), o.getLong("verifiedAt"), o.getString("firmware"), o.getString("boot"), o.getBoolean("changedByUs"), o.optString("error"), o.optString("invariantDigest"), o.optBoolean("settlingVerified",false),if(o.isNull("sharedUserId"))null else o.optString("sharedUserId").takeIf{it.isNotBlank()},o.optJSONArray("groupIdentities")?.let{group->(0 until group.length()).map{n->val g=group.getJSONObject(n);val ss=g.getJSONArray("signers");Identity(g.getString("packageName"),g.getInt("userId"),g.getInt("uid"),(0 until ss.length()).map{ss.getString(it)},g.getLong("firstInstallTime"),g.getLong("versionCode"),g.getLong("lastUpdateTime"))}}?:emptyList(),o.optBoolean("retryHide",false),o.optBoolean("restoreRequested",false),o.optBoolean("locationRetired",false))
            // Older manual holds kept the pre-operation revision. Learn the installed revision once without re-hiding.
            entry.copy(holdUpdateKnown=o.optBoolean("holdUpdateKnown",!entry.manualHold),lastFailure=o.optJSONObject("lastFailure")?.let(::failureEvidence))
        }
    }
    override fun commit(entry: Entry): Boolean = synchronized(lock) {
        val t=System.nanoTime()
        try {
            val all = read().filterNot { it.identity.packageName == entry.identity.packageName && it.identity.userId == entry.identity.userId } + entry
            write(all)
        } catch (_: Exception) { false }.also{Perf.add("journalCommit",t)}
    }
    override fun commitGroup(entries:List<Entry>):Boolean=synchronized(lock){try{
        require(entries.size in 2..SharedGroupPolicy.MAX_MEMBERS&&entries.map{it.identity.packageName}.distinct().size==entries.size)
        require(entries.all{it.groupIdentities==entries.first().groupIdentities}&&entries.map{it.identity}.sortedBy{it.packageName}==entries.first().groupIdentities)
        val names=entries.map{it.identity.packageName}.toSet();write(read().filterNot{it.identity.userId==0&&it.identity.packageName in names}+entries)
    }catch(_:Exception){false}}
    fun transform(action: (Entry) -> Entry): Boolean = synchronized(lock) { try { write(read().map(action)) } catch (_: Exception) { false } }
    private fun write(items: List<Entry>): Boolean {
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
        }
    private fun failureEvidence(o:JSONObject)=FailureEvidence(
        enumValue(o,"operation",FailureEvidence.Operation.UNKNOWN),enumValue(o,"phase",FailureEvidence.Phase.UNKNOWN),
        enumValue(o,"category",FailureEvidence.Category.UNKNOWN),o.optLong("recordedAt",0).coerceAtLeast(0),
        enumValue(o,"setter",FailureEvidence.Setter.UNKNOWN),enumValue(o,"rollbackPhase",FailureEvidence.RollbackPhase.UNKNOWN),
        enumValue(o,"rollbackCategory",FailureEvidence.Category.UNKNOWN),enumValue(o,"rollbackResult",FailureEvidence.RollbackResult.UNKNOWN))
    private inline fun <reified T:Enum<T>> enumValue(o:JSONObject,key:String,unknown:T):T=enumValues<T>().firstOrNull{it.name==o.optString(key)}?:unknown
    private fun publish(items:List<Entry>,payload:String): Boolean {
        val root = JSONObject().put("schema", 1).put("payload", payload).put("checksum", BinderBackend.digest(payload.toByteArray())).toString()
        base.parentFile!!.mkdirs()
        val next=File(base.path+".new")
        val bytes=root.toByteArray()
        cached=null;cachedBytes=null
        FileOutputStream(next).use { it.write(bytes);it.flush();it.fd.sync() }
        // No non-atomic fallback: unsupported filesystems stop before any permission write.
        Files.move(next.toPath(),base.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        // B-8: the rename itself survives a power cut only once the directory entry is synced too. Extra durability on
        // top of the checked file sync: where a directory cannot be opened (JVM test hosts) it stays as before.
        try{val dir=android.system.Os.open(base.parentFile!!.path,android.system.OsConstants.O_RDONLY,0)
            try{android.system.Os.fsync(dir)}finally{android.system.Os.close(dir)}
        }catch(e:Exception){android.util.Log.w("bluedotOFF","journal directory sync skipped: ${e.javaClass.simpleName}")}
        // Exact reread: the stored bytes must be exactly the bytes serialized from [items] (the parser round-trip is
        // covered by JournalStoreTest), which is cheaper than parsing the whole journal again.
        check(base.readBytes().contentEquals(bytes)) { "원래 상태 기록이 저장됐는지 확인하지 못했어요." }
        cached=items.toList();cachedBytes=bytes
        return true
    }
}
