package app.bluedotoff

import app.bluedotoff.adb.WatchPermissionSignals
import org.junit.Assert.*
import org.junit.Test

class WatchPermissionSignalsTest {
    @Test fun firstPermissionChangeDoesNotWaitAndItsOwnWriteCannotCreateAFastLoop(){
        val signals=WatchPermissionSignals();val names=setOf("target")
        assertEquals(names,signals.offer(names,names,0))
        for(at in listOf(1L,749L,750L,1_500L,2_999L))assertTrue(signals.offer(names,names,at).isEmpty())
        assertEquals(names,signals.offer(names,names,3_000))
    }
    @Test fun aDifferentTargetDoesNotInheritTheFirstTargetsGap(){
        val signals=WatchPermissionSignals();val targets=setOf("a","b")
        assertEquals(setOf("a"),signals.offer(setOf("a"),targets,10))
        assertEquals(setOf("b"),signals.offer(targets,targets,11))
        assertTrue(signals.offer(targets,targets,12).isEmpty())
    }
    @Test fun aSharedUidGroupIsOneSetAndRemovedTargetsCannotReappear(){
        val signals=WatchPermissionSignals();val names=setOf("a","b")
        assertEquals(names,signals.offer(names,names,10))
        assertTrue(signals.offer(names,emptySet(),11).isEmpty())
        assertEquals(setOf("a"),signals.offer(names,setOf("a"),12))
    }
    @Test fun backwardsClockDoesNotBypassTheGap(){
        val signals=WatchPermissionSignals();val names=setOf("a")
        assertEquals(names,signals.offer(names,names,100))
        assertTrue(signals.offer(names,names,99).isEmpty())
        assertTrue(signals.offer(names,names,3_099).isEmpty())
        assertEquals(names,signals.offer(names,names,3_100))
    }
}
