package app.bluedotoff.adb

import java.util.concurrent.Executor

/** Consecutive periodic checks share a queue slot until the worker starts that check. */
internal class WatchCallbackQueue(private val worker: Executor) {
    private var pendingHeartbeat: Any? = null

    @Synchronized
    fun enqueue(periodic: Boolean, work: () -> Unit) {
        val previous = pendingHeartbeat
        if (periodic && previous != null) return
        // An event, attach or explicit retry separates the checks on either side of it.
        val ticket = if (periodic) Any() else null
        pendingHeartbeat = ticket
        try {
            worker.execute {
                if (ticket != null) synchronized(this) {
                    if (pendingHeartbeat === ticket) pendingHeartbeat = null
                }
                work()
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            pendingHeartbeat = previous
            throw e
        }
    }
}
