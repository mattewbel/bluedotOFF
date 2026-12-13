package app.bluedotoff

import android.system.Os
import android.system.OsConstants
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.util.UUID

/** File operations are injectable for crash tests. Android never ignores a durability failure. */
internal open class JournalFileIo {
    open fun read(file: File): ByteArray? = try { Files.readAllBytes(file.toPath()) } catch (_: NoSuchFileException) { null }
    open fun list(directory: File): Array<File> = try {
        Files.newDirectoryStream(directory.toPath()).use { paths -> paths.map { it.toFile() }.toTypedArray() }
    } catch (_: NoSuchFileException) { emptyArray() }
    open fun publish(file: File, bytes: ByteArray) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        val next = File(file.path + ".new")
        FileOutputStream(next).use { it.write(bytes); it.flush(); it.fd.sync() }
        Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        syncDirectory(file.parentFile!!)
        check(read(file)?.contentEquals(bytes) == true) { "Journal reread failed" }
    }
    open fun stabilize(file: File, bytes: ByteArray) {
        check(read(file)?.contentEquals(bytes) == true)
        // Opening an existing file for append does not change its content; it provides a writable descriptor for sync.
        FileOutputStream(file, true).use { it.fd.sync() }
        syncDirectory(file.parentFile!!)
        check(read(file)?.contentEquals(bytes) == true)
    }
    protected open fun syncDirectory(directory: File) {
        val fd = Os.open(directory.path, OsConstants.O_RDONLY, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }
}

/**
 * A and B are complete schema3 snapshots. F is the authority for the latest accepted generation, not a backup.
 * Update order: A(new), F(new), B(new), all durable; only then return success to a permission writer.
 * A crash before F leaves B matching old F. A crash after F leaves A matching new F.
 * A false return may leave new intent durable, just as a failed reread of the old single-file store could.
 * Caller serializes every operation with JournalStore's existing lock; never acquire the engine lock here.
 */
internal class JournalFiles(private val base: File, private val installation: String, private val io: JournalFileIo = JournalFileIo()) {
    private val mirror = File(base.path + ".mirror")
    private val fenceFile = File(base.path + ".fence")
    private val key = base.canonicalPath
    private data class Snapshot(val bytes: ByteArray, val lineage: String, val generation: Long, val installation: String)
    private data class Fence(val bytes: ByteArray, val lineage: String, val generation: Long, val hash: String, val initial: ByteArray?)
    private data class Trusted(val a: ByteArray, val f: ByteArray, val b: ByteArray, val installation: String)
    companion object {
        // Byte equality (including F), not timestamps, is required even when a generation was already verified.
        private val trusted = HashMap<String, Trusted>()
        private fun hash(bytes: ByteArray) = BinderBackend.digest(bytes)
        private fun bytes(value: String) = value.toByteArray(Charsets.UTF_8)
        private fun validHash(value: String) = value.matches(Regex("[0-9a-f]{64}"))
        private fun metadata(lineage: String, generation: Long, installation: String, checksum: String) =
            bytes("$lineage\n$generation\n$installation\n$checksum")
    }
    private fun snapshot(raw: ByteArray?, expectedPayload: String? = null): Snapshot? {
        if (raw == null) return null
        return runCatching {
            val o = JSONObject(String(raw, Charsets.UTF_8))
            check(o.getInt("schema") == 3)
            val lineage = o.getString("lineage"); check(UUID.fromString(lineage).toString() == lineage)
            val generation = o.getLong("generation"); check(generation > 0)
            val install = o.getString("installation"); check(validHash(install))
            val payload = o.getString("payload")
            check(expectedPayload == null || expectedPayload == payload)
            val checksum = o.getString("checksum"); check(hash(bytes(payload)) == checksum)
            check(hash(metadata(lineage, generation, install, checksum)) == o.getString("integrity"))
            Snapshot(raw, lineage, generation, install)
        }.getOrNull()
    }
    private fun encode(document: ByteArray, lineage: String, generation: Long): ByteArray {
        val o = JSONObject(String(document, Charsets.UTF_8))
        check(o.getInt("schema") in 1..3 && generation > 0)
        val checksum = o.getString("checksum"); check(hash(bytes(o.getString("payload"))) == checksum)
        return encodeVerified(o, lineage, generation, checksum)
    }
    private fun encodeVerified(o: JSONObject, lineage: String, generation: Long, checksum: String): ByteArray {
        return bytes(o.put("schema", 3).put("lineage", lineage).put("generation", generation)
            .put("installation", installation).put("integrity", hash(metadata(lineage, generation, installation, checksum))).toString())
    }
    private fun fence(raw: ByteArray): Fence {
        val root = JSONObject(String(raw, Charsets.UTF_8)); check(root.getInt("format") == 1)
        val payload = root.getString("payload"); check(hash(bytes(payload)) == root.getString("checksum"))
        val o = JSONObject(payload)
        check(o.getString("installation") == installation)
        val lineage = o.getString("lineage"); check(UUID.fromString(lineage).toString() == lineage)
        val generation = o.getLong("generation"); check(generation > 0)
        val digest = o.getString("snapshot"); check(validHash(digest))
        val initial = if (o.has("initial")) bytes(o.getString("initial")) else null
        if (initial != null) check(generation == 1L && hash(initial) == digest)
        return Fence(raw, lineage, generation, digest, initial)
    }
    private fun makeFence(content: ByteArray, initial: Boolean = false, expectedPayload: String? = null): ByteArray {
        val s = requireNotNull(snapshot(content, expectedPayload))
        val p = JSONObject().put("installation", installation).put("lineage", s.lineage)
            .put("generation", s.generation).put("snapshot", hash(content))
        if (initial) p.put("initial", String(content, Charsets.UTF_8))
        val payload = p.toString()
        return bytes(JSONObject().put("format", 1).put("payload", payload).put("checksum", hash(bytes(payload))).toString())
    }
    private fun matches(s: Snapshot?, f: Fence) = s != null && s.installation == installation &&
        s.lineage == f.lineage && s.generation == f.generation && hash(s.bytes) == f.hash
    private fun preserve(old: ByteArray?) {
        if (old == null) return
        val evidence = File(base.path + ".evidence-" + hash(old))
        val existing = io.read(evidence)
        if (existing == null) io.publish(evidence, old) else check(existing.contentEquals(old))
    }
    private fun relatedEvidence(): Boolean = io.list(requireNotNull(base.parentFile)).any {
        // Neither temporary name is a committed authority. Never recover a record from these files.
        it.name.startsWith(base.name + ".") && it.name != base.name + ".new" && it.name != fenceFile.name + ".new"
        // mirror/evidence temporaries occur only after F was published, so they remain protected history.
    }
    private fun validLegacy(raw: ByteArray?, validate: (ByteArray) -> Unit): Boolean = raw != null && runCatching {
        check(JSONObject(String(raw, Charsets.UTF_8)).getInt("schema") in 1..2)
        validate(raw)
        true
    }.getOrDefault(false)
    private fun samePayload(first: ByteArray, second: ByteArray): Boolean {
        val a = JSONObject(String(first, Charsets.UTF_8)); val b = JSONObject(String(second, Charsets.UTF_8))
        // Wrapper key order may change across an OS update; the exact legacy payload and checksum may not.
        return a.getString("payload") == b.getString("payload") && a.getString("checksum") == b.getString("checksum")
    }
    private fun remember(a: ByteArray, f: ByteArray, b: ByteArray) {
        check(io.read(base)?.contentEquals(a) == true && io.read(fenceFile)?.contentEquals(f) == true && io.read(mirror)?.contentEquals(b) == true)
        trusted[key] = Trusted(a, f, b, installation)
    }
    /** Bootstrap contains the exact original document. A crash during first migration never invents original values. */
    private fun initialize(document: ByteArray, validate: (ByteArray) -> Unit): ByteArray {
        validate(document)
        val encoded = encode(document, UUID.randomUUID().toString(), 1)
        val initializing = makeFence(encoded, initial = true)
        io.publish(fenceFile, initializing)
        return finishInitial(fence(initializing), io.read(base), io.read(mirror), validate)
    }
    private fun finishInitial(f: Fence, a: ByteArray?, b: ByteArray?, validate: (ByteArray) -> Unit): ByteArray {
        val target = requireNotNull(f.initial); val s = requireNotNull(snapshot(target))
        check(matches(s, f)); validate(target)
        listOf(a, b).filterNotNull().forEach { raw ->
            val current = snapshot(raw)
            if (current != null) check(matches(current, f))
            else {
                // Only the pre-migration legacy document may differ. Corrupt bytes are preserved before repair.
                val legacy = runCatching { JSONObject(String(raw, Charsets.UTF_8)) }.getOrNull()
                if (legacy?.optInt("schema") in 1..2) {
                    validate(raw)
                    check(samePayload(raw, target))
                }
            }
        }
        // Re-establish a visible but previously unsynced initializing fence before replacing either legacy file.
        io.stabilize(fenceFile, f.bytes)
        if (a != null && !a.contentEquals(target)) preserve(a)
        if (b != null && !b.contentEquals(target)) preserve(b)
        io.publish(base, target); io.publish(mirror, target)
        val complete = makeFence(target)
        io.publish(fenceFile, complete)
        remember(target, complete, target)
        return target
    }
    fun read(validate: (ByteArray) -> Unit): ByteArray? {
        try {
            val a = io.read(base); val b = io.read(mirror); val rawFence = io.read(fenceFile)
            if (rawFence == null) {
                trusted.remove(key)
                check(b == null) { "Journal authority is missing" }
                if (a == null) {
                    check(!relatedEvidence()) { "Journal history exists without its authority" }
                    return null // No local evidence cannot distinguish fresh install from total data loss.
                }
                val schema = JSONObject(String(a, Charsets.UTF_8)).getInt("schema")
                check(schema in 1..2) { "Protected journal authority is missing" }
                check(!relatedEvidence()) { "Protected journal history exists" }
                return initialize(a, validate)
            }
            val f = fence(rawFence)
            if (f.initial != null) { trusted.remove(key); return finishInitial(f, a, b, validate) }
            trusted[key]?.let {
                if (it.installation == installation && a?.contentEquals(it.a) == true && b?.contentEquals(it.b) == true && rawFence.contentEquals(it.f)) return a
            }
            trusted.remove(key)
            // A valid old-format document may contain changes made by an older app after a downgrade.
            // Keep that evidence as a conflict rather than classifying it as damaged schema3 bytes.
            check(!validLegacy(a, validate) && !validLegacy(b, validate)) { "Conflicting legacy journal" }
            val sa = snapshot(a); val sb = snapshot(b)
            val am = matches(sa, f); val bm = matches(sb, f)
            check(am || bm) { "No copy of the latest journal" }
            // Valid but conflicting content is not silently overwritten as accidental byte corruption.
            listOf(sa, sb).filterNotNull().forEach {
                check(it.installation == installation && it.lineage == f.lineage)
                check(it.generation != f.generation || hash(it.bytes) == f.hash)
            }
            if (sa != null && !am) check(bm && sa.generation == f.generation + 1)
            if (sb != null && !bm) check(am && sb.generation == f.generation - 1)
            val selected = if (am) sa!! else sb!!
            validate(selected.bytes)
            val source = if (am) base else mirror
            val other = if (am) mirror else base
            val otherBytes = if (am) b else a
            // A failed directory sync may leave new names visible. Stabilize source AND F before destroying old peer.
            io.stabilize(source, selected.bytes)
            io.stabilize(fenceFile, rawFence)
            if (otherBytes?.contentEquals(selected.bytes) != true) {
                preserve(otherBytes)
                io.publish(other, selected.bytes)
            } else io.stabilize(other, selected.bytes)
            remember(selected.bytes, rawFence, selected.bytes)
            return selected.bytes
        } catch (error: Exception) {
            trusted.remove(key)
            throw IllegalStateException("원래 상태 기록을 읽지 못해서, 안전을 위해 바꾸지 않아요.", error)
        }
    }
    /** The store already has the exact payload. Avoid encoding a temporary legacy document
     * and parsing it twice for each protected commit. Verify the FINAL serialized snapshot
     * against the supplied payload, checksum and integrity before publishing any bytes. */
    fun writePayload(payload: String, validate: (ByteArray) -> Unit): ByteArray {
        val before = read(validate)
        trusted.remove(key)
        try {
            val checksum = hash(bytes(payload))
            val document = JSONObject().put("schema", 2).put("payload", payload).put("checksum", checksum)
            if (before == null) return initialize(bytes(document.toString()), validate)
            val prior = requireNotNull(snapshot(before)); check(prior.generation < Long.MAX_VALUE)
            val next = encodeVerified(document, prior.lineage, prior.generation + 1, checksum)
            val nextFence = makeFence(next, expectedPayload = payload)
            io.publish(base, next)
            io.publish(fenceFile, nextFence)
            io.publish(mirror, next)
            remember(next, nextFence, next)
            return next
        } catch (error: Exception) { trusted.remove(key); throw error }
    }
}
