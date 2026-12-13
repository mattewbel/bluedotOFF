package app.bluedotoff.core

/**
 * In-memory retry budget for transient current-state reads.
 *
 * This class does not classify failures or perform reads. The caller must call [ready] before each
 * scheduled retry, then call [fail] only if that read also failed. A successful read ends the
 * episode with [clear].
 */
class CurrentReadRetry {
    private data class Episode(
        val startedAt: Long,
        var lastNow: Long,
        var retryNumber: Int,
        var dueAt: Long,
        var inFlight: Boolean = false,
        var active: Boolean = true
    )

    private val episodes = mutableMapOf<String, Episode>()

    /**
     * Record a failed read and return the absolute elapsed-realtime time for the next retry.
     * The first failure schedules +5s, then +15s, then +30s. After the fourth failed read
     * (the initial read plus three retries), returns null and closes this key until [clear].
     *
     * Repeated calls before [ready] admits the due retry return the same deadline without spending
     * another retry or moving that deadline.
     */
    @Synchronized
    fun fail(key: String, nowElapsed: Long): Long? {
        require(key.isNotBlank()) { "key must not be blank" }
        require(nowElapsed >= 0L) { "elapsed time must not be negative" }

        val episode = episodes[key] ?: return scheduleFirst(key, nowElapsed)
        if (!observe(episode, nowElapsed)) return null
        if (!episode.active) return null
        if (expired(episode, nowElapsed)) {
            episode.active = false
            return null
        }
        if (!episode.inFlight) return episode.dueAt

        if (episode.retryNumber >= RETRY_DELAYS_MS.size) {
            episode.active = false
            episode.inFlight = false
            return null
        }
        episode.retryNumber++
        episode.dueAt = addSaturated(nowElapsed, RETRY_DELAYS_MS[episode.retryNumber - 1])
        episode.inFlight = false
        return episode.dueAt
    }

    /** True when no retry is scheduled yet or the scheduled retry is due. */
    @Synchronized
    fun ready(key: String, nowElapsed: Long): Boolean {
        require(nowElapsed >= 0L) { "elapsed time must not be negative" }
        val episode = episodes[key] ?: return true
        if (!observe(episode, nowElapsed) || !episode.active) return false
        if (expired(episode, nowElapsed)) {
            episode.active = false
            episode.inFlight = false
            return false
        }
        if (episode.inFlight) return true
        if (nowElapsed < episode.dueAt) return false
        episode.inFlight = true
        return true
    }

    /** Number of active retry episodes, including a due retry currently being executed. */
    @Synchronized
    fun pendingCount(nowElapsed: Long): Int {
        require(nowElapsed >= 0L) { "elapsed time must not be negative" }
        episodes.values.forEach { episode ->
            if (episode.active && (!observe(episode, nowElapsed) || expired(episode, nowElapsed))) {
                episode.active = false
                episode.inFlight = false
            }
        }
        return episodes.values.count { it.active }
    }

    /** Ends an episode and permits a future failure for the same key to start a fresh budget. */
    @Synchronized
    fun clear(key: String) {
        episodes.remove(key)
    }

    /** Ends every episode, including exhausted keys. */
    @Synchronized
    fun clearAll() {
        episodes.clear()
    }

    private fun scheduleFirst(key: String, nowElapsed: Long): Long {
        val due = addSaturated(nowElapsed, RETRY_DELAYS_MS.first())
        episodes[key] = Episode(startedAt = nowElapsed, lastNow = nowElapsed, retryNumber = 1, dueAt = due)
        return due
    }

    /** Close on a clock reversal; elapsed realtime is expected to be monotonic for an episode. */
    private fun observe(episode: Episode, nowElapsed: Long): Boolean {
        if (nowElapsed < episode.lastNow) {
            episode.active = false
            episode.inFlight = false
            return false
        }
        episode.lastNow = nowElapsed
        return true
    }

    private fun expired(episode: Episode, nowElapsed: Long) = nowElapsed - episode.startedAt >= MAX_LIFETIME_MS

    private fun addSaturated(nowElapsed: Long, delay: Long) =
        if (nowElapsed > Long.MAX_VALUE - delay) Long.MAX_VALUE else nowElapsed + delay

    companion object {
        const val MAX_LIFETIME_MS = 120_000L
        private val RETRY_DELAYS_MS = longArrayOf(5_000L, 15_000L, 30_000L)
    }
}
