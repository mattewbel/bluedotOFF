package app.bluedotoff

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class RestartBatchWaitTest {
    @Test fun timeoutStopsEntryToTheNextAppWhileTheAlreadyStartedAppSettles(){
        val permit=AtomicBoolean(true);val done=CountDownLatch(1)
        val firstStarted=CountDownLatch(1);val finishFirst=CountDownLatch(1)
        val firstSettled=AtomicBoolean(false);val secondStarted=AtomicBoolean(false)
        val worker=Thread{
            try{firstStarted.countDown();finishFirst.await();firstSettled.set(true);if(permit.get())secondStarted.set(true)}
            finally{done.countDown()}
        }.apply{start()}
        try{
            assertTrue(firstStarted.await(2,TimeUnit.SECONDS))
            assertFalse(RestartRecoveryJob.awaitBatch(done,permit,1))
            assertFalse(permit.get());assertFalse(firstSettled.get())
            finishFirst.countDown();worker.join(2_000)
            assertFalse(worker.isAlive);assertTrue(firstSettled.get());assertFalse(secondStarted.get())
        }finally{finishFirst.countDown();worker.join(2_000)}
    }
    @Test fun completedWorkKeepsItsPermitAndReportsCompletion(){
        val permit=AtomicBoolean(true)
        assertTrue(RestartRecoveryJob.awaitBatch(CountDownLatch(0),permit,1));assertTrue(permit.get())
    }
    @Test fun interruptedWaitAlsoPreventsStartingMoreApps(){
        val permit=AtomicBoolean(true);val interrupted=AtomicBoolean(false)
        val worker=Thread{
            Thread.currentThread().interrupt()
            try{RestartRecoveryJob.awaitBatch(CountDownLatch(1),permit,1_000)}
            catch(_:InterruptedException){interrupted.set(true)}
        }.apply{start()}
        worker.join(2_000);assertFalse(worker.isAlive);assertTrue(interrupted.get());assertFalse(permit.get())
    }
}
