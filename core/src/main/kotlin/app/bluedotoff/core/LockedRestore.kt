package app.bluedotoff.core

/** Same checks power the passive explanation and explicit single-app restore retry. Never permits hiding. */
object LockedRestore {
    /** One explicit detail-screen restore, bound to the record and read the user saw. Never a bulk/automatic bypass. */
    data class Request(val entry: Entry, val snapshot: Snapshot)
    enum class Block { RECORD, GROUP, FIRMWARE_UNKNOWN, FIRMWARE_CHANGED, READ_UNKNOWN,
        INSTALL_CHANGED, OWNER_UNKNOWN, OWNER_CHANGED, COMPARISON_MISSING, CONDITIONS_CHANGED, UNSAFE }

    fun ownerVerified(entry: Entry, snapshot: Snapshot) = snapshot.peersAuthoritative &&
        snapshot.peers == listOf(entry.identity.packageName) && snapshot.sharedUserId == entry.sharedUserId &&
        (snapshot.sharedUserId == null || snapshot.singletonVerified)

    fun blocked(entry: Entry, snapshot: Snapshot?, firmware: String?): Block? = when {
        !entry.enabled || entry.managementExcluded || entry.state != TargetState.FAILED_ROLLBACK || entry.identity.userId != 0 -> Block.RECORD
        entry.groupIdentities.isNotEmpty() -> Block.GROUP
        firmware.isNullOrBlank() -> Block.FIRMWARE_UNKNOWN
        entry.firmware != firmware -> Block.FIRMWARE_CHANGED
        snapshot == null -> Block.READ_UNKNOWN
        !entry.identity.sameInstall(snapshot.identity) -> Block.INSTALL_CHANGED
        !snapshot.peersAuthoritative || (snapshot.sharedUserId != null && !snapshot.singletonVerified) -> Block.OWNER_UNKNOWN
        !ownerVerified(entry, snapshot) -> Block.OWNER_CHANGED
        entry.invariantDigest.isBlank() -> Block.COMPARISON_MISSING
        entry.invariantDigest != snapshot.invariantDigest() -> Block.CONDITIONS_CHANGED
        !snapshot.safe() -> Block.UNSAFE
        else -> null
    }
}
