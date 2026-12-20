package app.bluedotoff

import app.bluedotoff.core.Entry
import app.bluedotoff.core.Identity
import app.bluedotoff.core.Snapshot
import app.bluedotoff.core.TargetState
import org.junit.Assert.*
import org.junit.Test

class ChoiceListTest {
    private val digest = "a".repeat(64)
    private val id = Identity("test.app", 0, 10700, listOf(digest), 10, 1, 20)
    private val entry = Entry(id, "Test", 256, true, TargetState.APPLIED, 1, "fw", "boot", true)
    private val snapshot = Snapshot(id, "Test", listOf(id.packageName), true, true, true, false, 256, 0, 0, 0, 0, false)
    private fun invalid(action: () -> Unit) {
        try {
            action()
            fail("Expected invalid choice list")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test fun roundTripContainsOnlyPackageAndSigners() {
        val bytes = ChoiceList.encode(listOf(entry))
        assertEquals("BLUEDOTOFF-CHOICES 1\ntest.app\t$digest\n", bytes.toString(Charsets.US_ASCII))
        val items = ChoiceList.decode(bytes)
        assertEquals(listOf(ChoiceList.Item(id.packageName, listOf(digest))), items)
        assertEquals(setOf(id.packageName), ChoiceList.match(items, listOf(snapshot), emptyList()))
    }

    @Test fun rejectMalformedAndOversizedDocuments() {
        val row = "test.app\t$digest\n"
        listOf(
            "", "BLUEDOTOFF-CHOICES 2\n$row", "BLUEDOTOFF-CHOICES 1\n$row$row",
            "BLUEDOTOFF-CHOICES 1\n$row\n", "BLUEDOTOFF-CHOICES 1\n$row".dropLast(1),
            "BLUEDOTOFF-CHOICES 1\n../bad\t$digest\n",
            "BLUEDOTOFF-CHOICES 1\ntest.app\t$digest,$digest\n",
            "BLUEDOTOFF-CHOICES 1\ntest.app\t${digest.uppercase()}\n",
            "BLUEDOTOFF-CHOICES 1\ntest.app\t$digest\textra\n"
        ).forEach { invalid { ChoiceList.decode(it.toByteArray()) } }
        invalid { ChoiceList.decode(ByteArray(ChoiceList.MAX_BYTES + 1)) }
        invalid { ChoiceList.decode(byteArrayOf(0xff.toByte())) }
    }

    @Test fun exportOmitsInactiveAndProtectedAndRejectsEmpty() {
        val inactive = listOf(entry.copy(enabled = false), entry.copy(managementExcluded = true),
            entry.copy(restoreRequested = true), entry.copy(locationRetired = true),
            entry.copy(state = TargetState.PENDING_HIDE), entry.copy(sharedUserId = "shared"),
            entry.copy(groupIdentities = listOf(id)))
        inactive.forEach { invalid { ChoiceList.encode(listOf(it)) } }
        invalid { ChoiceList.encode(emptyList()) }
        invalid { ChoiceList.encode(listOf(entry, entry)) }
        invalid { ChoiceList.encode(listOf(entry.copy(identity = id.copy(signers = listOf("bad"))))) }
        assertEquals(1, ChoiceList.decode(ChoiceList.encode(inactive + entry)).size)
    }

    @Test fun matchRequiresFreshIndependentUnregisteredExactSignerSet() {
        val items = ChoiceList.decode(ChoiceList.encode(listOf(entry)))
        fun matches(s: Snapshot = snapshot, records: List<Entry> = emptyList(), excluded: Set<String> = emptySet()) =
            ChoiceList.match(items, listOf(s), records, excluded)
        assertTrue(matches().isNotEmpty())
        assertTrue(matches(snapshot.copy(fineFlags = 0)).isEmpty())
        assertTrue(matches(snapshot.copy(identity = id.copy(signers = listOf("b".repeat(64))))).isEmpty())
        assertTrue(matches(snapshot.copy(identity = id.copy(userId = 1, uid = 110700))).isEmpty())
        assertTrue(matches(snapshot.copy(peers = listOf("test.app", "test.other"))).isEmpty())
        assertTrue(matches(snapshot.copy(sharedUserId = "shared")).isEmpty())
        assertTrue(matches(snapshot.copy(peersAuthoritative = false)).isEmpty())
        assertTrue(matches(snapshot.copy(fineGranted = false)).isEmpty())
        assertTrue(matches(records = listOf(entry.copy(enabled = false))).isEmpty())
        assertTrue(matches(records = listOf(entry.copy(identity = id.copy(packageName = "test.other"),
            groupIdentities = listOf(id)))).isEmpty())
        assertTrue(matches(excluded = setOf(id.packageName)).isEmpty())
        assertTrue(ChoiceList.match(items, listOf(snapshot, snapshot), emptyList()).isEmpty())
        assertTrue(ChoiceList.match(items, emptyList(), emptyList()).isEmpty())
    }
}
