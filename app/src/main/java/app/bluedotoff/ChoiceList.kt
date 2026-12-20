package app.bluedotoff

import app.bluedotoff.core.Entry
import app.bluedotoff.core.Snapshot
import app.bluedotoff.core.TargetState
import app.bluedotoff.core.UidPolicy

/** A portable list of choices only. Decoding and matching never change device state. */
object ChoiceList {
    const val MAX_BYTES = 256 * 1024
    private const val MAX_ITEMS = 1000
    private const val MAX_SIGNERS = 16
    private const val HEADER = "BLUEDOTOFF-CHOICES 1"
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")
    private val digestPattern = Regex("[0-9a-f]{64}")

    data class Item(val packageName: String, val signers: List<String>)

    private fun valid(item: Item): Boolean =
        item.packageName.length in 1..255 && packagePattern.matches(item.packageName) &&
            item.signers.size in 1..MAX_SIGNERS && item.signers.all { digestPattern.matches(it) } &&
            item.signers == item.signers.distinct().sorted()

    private fun independent(s: Snapshot): Boolean =
        s.identity.userId == 0 && UidPolicy.userId(s.identity.uid) == 0 &&
            UidPolicy.application(s.identity.uid) && s.peersAuthoritative &&
            s.peers == listOf(s.identity.packageName) && s.sharedUserId == null

    internal fun portable(e: Entry): Boolean =
        e.enabled && !e.managementExcluded && !e.restoreRequested && !e.locationRetired &&
            (e.state == TargetState.APPLIED || e.needsReapply) &&
            e.identity.userId == 0 && UidPolicy.userId(e.identity.uid) == 0 &&
            UidPolicy.application(e.identity.uid) && e.sharedUserId == null && e.groupIdentities.isEmpty()

    /** Shared groups are deliberately left for manual selection on the destination. */
    fun encode(entries: List<Entry>): ByteArray {
        val items = entries.filter(::portable).map { Item(it.identity.packageName, it.identity.signers.sorted()) }
        require(items.size in 1..MAX_ITEMS && items.all(::valid) &&
            items.map { it.packageName }.distinct().size == items.size) { "내보낼 선택 목록이 없거나 올바르지 않아요." }
        val bytes = buildString {
            append(HEADER).append('\n')
            items.sortedBy { it.packageName }.forEach {
                append(it.packageName).append('\t').append(it.signers.joinToString(",")).append('\n')
            }
        }.toByteArray(Charsets.US_ASCII)
        require(bytes.size <= MAX_BYTES)
        return bytes
    }

    /** Strict ASCII, canonical lines, no ignored fields or duplicate packages. */
    fun decode(bytes: ByteArray): List<Item> {
        require(bytes.size in (HEADER.length + 2)..MAX_BYTES && bytes.all { it.toInt() in 9..126 })
        val lines = bytes.toString(Charsets.US_ASCII).split('\n')
        require(lines.size in 3..(MAX_ITEMS + 2) && lines.first() == HEADER && lines.last().isEmpty())
        val items = lines.subList(1, lines.lastIndex).map { line ->
            val fields = line.split('\t')
            require(fields.size == 2 && fields[1].length <= MAX_SIGNERS * 65)
            Item(fields[0], fields[1].split(',')).also { require(valid(it)) }
        }
        require(items.map { it.packageName }.distinct().size == items.size)
        return items
    }

    /**
     * Supply fresh, currently pickable snapshots and the complete journal, including inactive
     * records. Registered packages and all recorded group members are conservatively omitted.
     * The caller must still use the normal confirmation and fresh preflight before applying.
     */
    fun match(items: List<Item>, candidates: List<Snapshot>, registered: List<Entry>, excluded: Set<String> = emptySet()): Set<String> {
        require(items.size in 1..MAX_ITEMS && items.all(::valid) &&
            items.map { it.packageName }.distinct().size == items.size)
        val blocked = excluded + registered.flatMap { e ->
            listOf(e.identity.packageName) + e.groupIdentities.map { it.packageName }
        }
        val byName = candidates.groupBy { it.identity.packageName }
        return items.filter { item ->
            val s = byName[item.packageName]?.singleOrNull()
            item.packageName !in blocked && s != null && independent(s) && s.bit != 0 && s.safe() &&
                s.identity.signers.sorted() == item.signers
        }.map { it.packageName }.toSet()
    }
}
