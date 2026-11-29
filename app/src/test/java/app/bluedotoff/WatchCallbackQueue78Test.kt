package app.bluedotoff

import app.bluedotoff.adb.WatchCallbackQueue
import java.util.concurrent.RejectedExecutionException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WatchCallbackQueue78Test {
    @Test fun busyWorkerCoalescesOnlyAdjacentPeriodicChecks() {
        val waiting = ArrayDeque<Runnable>()
        val order = mutableListOf<String>()
        val queue = WatchCallbackQueue { waiting.addLast(it) }
        fun tick() = queue.enqueue(true) { order += "heartbeat" }
        fun event(name: String) = queue.enqueue(false) { order += name }
        repeat(25) { tick() }
        assertEquals(1, waiting.size)
        event("package A")
        event("package B")
        repeat(25) { tick() }
        event("attach")
        event("retry")
        repeat(25) { tick() }
        waiting.removeFirst().run()
        tick() // Starting the first block must not clear the later pending check.
        while (waiting.isNotEmpty()) waiting.removeFirst().run()
        assertEquals(listOf("heartbeat","package A","package B","heartbeat","attach","retry","heartbeat"), order)
    }

    @Test fun aTickDuringDeliveryKeepsOneFollowUp() {
        val waiting = ArrayDeque<Runnable>()
        val queue = WatchCallbackQueue { waiting.addLast(it) }
        var delivered = 0
        queue.enqueue(true) { repeat(25) { queue.enqueue(true) { delivered++ } } }
        waiting.removeFirst().run()
        assertEquals(1, waiting.size)
        waiting.removeFirst().run()
        assertEquals(1, delivered)
    }

    @Test fun rejectedEnqueueDoesNotConsumeTheSlot() {
        var reject = true
        var ran = false
        val queue = WatchCallbackQueue { if (reject) throw RejectedExecutionException() else it.run() }
        assertThrows(RejectedExecutionException::class.java) { queue.enqueue(true) {} }
        reject = false
        queue.enqueue(true) { ran = true }
        assertEquals(true, ran)
    }
}
