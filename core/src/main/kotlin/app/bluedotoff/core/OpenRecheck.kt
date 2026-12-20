package app.bluedotoff.core

/**
 * Volatile evidence for one foreground check. Never publish a new automatic-work marker to the
 * journal: a widget, restart or watch must not inherit this decision. The saved comparison stays
 * intact until a normal verified transaction replaces it.
 */
class OpenRecheck private constructor(val held: Entry, private val observed: Snapshot) {
    val hidden get() = observed.bit == 0

    internal fun permits(record: Entry?, live: Snapshot?, firmware: String?, boot: String?): Boolean {
        if (hidden || held != record) return false
        if (live == null) return true // admission only, the writer always supplies a fresh read
        return firmware == held.firmware && boot == held.bootSession &&
            live.applicationScope == observed.applicationScope && observed.invariantEquals(live, observed.bit)
    }

    companion object {
        private const val WHEN_DENIED = 0x200
        private val allowed = setOf(TargetState.APPLIED, TargetState.NEEDS_REAPPLY_POLICY, TargetState.UNSUPPORTED_STATE)

        fun candidate(e: Entry) = e.state in allowed && !e.manualHold && e.enabled && !e.managementExcluded &&
            !e.restoreRequested && !e.locationRetired && !e.retryHide && e.settlingVerified &&
            e.identity.userId == 0 && e.sharedUserId == null && e.groupIdentities.isEmpty() &&
            e.holdUpdateKnown && e.invariantDigest.isNotBlank() && e.bootSession.startsWith("count:")

        /** Only the two denied-use indicators can differ in the recorded comparison. The granted
         * fine indicator is already omitted by Snapshot.invariantDigest. Never use a reconstructed
         * snapshot to read, write, settle, roll back, or replace the saved comparison. */
        fun confirm(e: Entry, held: Entry, s: Snapshot, firmware: String, boot: String,
                    verify: () -> Snapshot?): OpenRecheck? {
            if (!candidate(e) || held.state != TargetState.UNSUPPORTED_STATE ||
                held != e.copy(state=held.state, error=held.error) || e.identity != s.identity ||
                e.firmware != firmware || e.bootSession != boot || !s.fineGranted || !s.coarseGranted || !s.safe() ||
                !s.peersAuthoritative || !s.singletonVerified || s.sharedUserId != null ||
                s.peers != listOf(s.identity.packageName) || !UidPolicy.application(s.identity.uid) ||
                s.systemCritical || s.persistent || s.criticalPackage) return null
            val prior = e.invariantDigest
            if (prior == s.invariantDigest()) return null
            val fine = s.fineFlags xor WHEN_DENIED
            val coarse = s.coarseFlags xor WHEN_DENIED
            if (s.copy(fineFlags=fine).invariantDigest() != prior &&
                s.copy(coarseFlags=coarse).invariantDigest() != prior &&
                s.copy(fineFlags=fine, coarseFlags=coarse).invariantDigest() != prior) return null
            val current = verify() ?: return null
            if (s.applicationScope != current.applicationScope || !s.invariantEquals(current, s.bit)) return null
            return OpenRecheck(held, current)
        }
    }
}
