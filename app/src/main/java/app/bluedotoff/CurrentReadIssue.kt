package app.bluedotoff

import app.bluedotoff.core.CurrentStateUnavailableException

/** Only incomplete current-state replies are retried, never a setter, journal failure or lost helper. */
object CurrentReadIssue {
    fun retryable(error:Exception)=error is CurrentStateUnavailableException
    val delays=longArrayOf(5_000L,15_000L,30_000L)
}
