package app.bluedotoff.core

/** Diagnostic facts only: never inputs to restoration eligibility. No exception messages or app identifiers. */
data class FailureEvidence(
    val operation: Operation = Operation.UNKNOWN,
    val phase: Phase = Phase.UNKNOWN,
    val category: Category = Category.UNKNOWN,
    val recordedAt: Long = 0,
    val setter: Setter = Setter.UNKNOWN,
    val rollbackPhase: RollbackPhase = RollbackPhase.UNKNOWN,
    val rollbackCategory: Category = Category.UNKNOWN,
    val rollbackResult: RollbackResult = RollbackResult.UNKNOWN,
) {
    enum class Operation { UNKNOWN, HIDE, RESTORE, SHOW }
    enum class Phase { UNKNOWN, CHECKED_SETTER, VERIFY_IMMEDIATE, VERIFY_500MS, VERIFY_1500MS, WAIT }
    enum class Category { UNKNOWN, TRANSPORT, SECURITY, OWNERSHIP, STATE_CHANGED, INTERRUPTED, REJECTED }
    enum class Setter { UNKNOWN, NOT_INVOKED, INVOKED_RESULT_UNKNOWN, RETURNED }
    enum class RollbackPhase { UNKNOWN, READ, CHECKED_SETTER, VERIFY }
    enum class RollbackResult { UNKNOWN, NOT_NEEDED, VERIFIED_ORIGINAL, CONDITIONS_DIFFER, READ_OR_WRITE_FAILED }

    companion object {
        fun category(error: Exception): Category = when (error) {
            is OwnershipChangedException -> Category.OWNERSHIP
            is java.io.IOException -> Category.TRANSPORT
            is SecurityException -> Category.SECURITY
            is InterruptedException -> Category.INTERRUPTED
            is SafetyException -> Category.REJECTED
            else -> Category.UNKNOWN
        }
    }
}
