package app.bluedotoff

import android.app.Application
import android.os.Looper
import app.bluedotoff.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class HomeSignalIntegrationTest {
    private fun snapshot(i:Int):Snapshot {
        val pkg="demo.signal$i"
        return Snapshot(Identity(pkg,0,11000+i,listOf("cert"),1,1,35),pkg,listOf(pkg),
            true,true,true,false,0x300,0x300,0,4,4,false,singletonVerified=true)
    }
    private fun entry(s:Snapshot)=Entry(s.identity,s.label,256,true,TargetState.APPLIED,42,
        "fw","count:1",true,invariantDigest=s.invariantDigest(),settlingVerified=true)

    // Exercise the Activity's real package-change entry point without a device transport.
    // create() intentionally leaves the screen stopped, so no privileged work can start.
    @Test fun stoppedSignalsInvalidateOnlyTheAffectedRowsAndDoNotStartWork() {
        val type=MainActivity::class.java
        val controller=Robolectric.buildActivity(type).create()
        try {
            val activity=controller.get()
            val rows=(1..3).map{entry(snapshot(it))}
            val names=rows.map{it.identity.packageName}.toSet()
            val model=UiModel(gate=Gate.READY,entries=rows,connected=true,automaticReady=true,
                autoReapply=true,scopeResolved=true,freshPackages=names)
            type.getDeclaredMethod("setModel",UiModel::class.java).apply{isAccessible=true}.invoke(activity,model)
            val signal=type.getDeclaredMethod("onHomePackageChanged",String::class.java).apply{isAccessible=true}
            val read=type.getDeclaredMethod("getModel").apply{isAccessible=true}
            signal.invoke(activity,rows[1].identity.packageName)
            signal.invoke(activity,rows[1].identity.packageName)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
            val after=read.invoke(activity) as UiModel
            assertEquals(names-rows[1].identity.packageName,after.freshPackages)
            assertFalse(BatchRuntime.state.value.busy)
        } finally { controller.destroy() }
    }

    @Test fun visibleHomeCoalescesSignalsWithoutStartingWhenAutomaticIsOff() {
        val type=MainActivity::class.java
        val controller=Robolectric.buildActivity(type).create()
        ForegroundState.started(); ForegroundState.resumed()
        try {
            val activity=controller.get()
            val rows=(1..3).map{entry(snapshot(it))}
            val names=rows.map{it.identity.packageName}.toSet()
            activity.getSharedPreferences("ui-state",0).edit().putBoolean("autoReapply",false)
                .putBoolean("backgroundWatch",false).commit()
            val model=UiModel(gate=Gate.READY,entries=rows,connected=true,automaticReady=true,
                autoReapply=false,scopeResolved=true,freshPackages=names)
            type.getDeclaredMethod("setModel",UiModel::class.java).apply{isAccessible=true}.invoke(activity,model)
            val visit=type.getDeclaredField("watchVisit").apply{isAccessible=true}
            visit.set(activity,visit.type.getDeclaredConstructor().apply{isAccessible=true}.newInstance())
            val signal=type.getDeclaredMethod("onHomePackageChanged",String::class.java).apply{isAccessible=true}
            val read=type.getDeclaredMethod("getModel").apply{isAccessible=true}
            repeat(4){ signal.invoke(activity,rows[0].identity.packageName) }
            signal.invoke(activity,rows[1].identity.packageName)
            assertEquals(setOf(rows[2].identity.packageName),(read.invoke(activity) as UiModel).freshPackages)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
            assertFalse(BatchRuntime.state.value.busy)
        } finally {
            ForegroundState.paused(); ForegroundState.stopped(); controller.destroy()
        }
    }

    @Test fun targetedFollowupReadsOnlyRegisteredGroupAndPreservesOtherResults() {
        val samples=(1..4).map(::snapshot)
        val rows=samples.map(::entry)
        val group=rows.first().copy(groupIdentities=listOf(rows[0].identity,rows[1].identity))
        val entries=listOf(group)+rows.drop(2)
        val pkg=rows[1].identity.packageName
        val targets=registeredReads(entries,setOf(pkg))
        assertEquals(listOf(rows[0].identity.packageName,pkg),targets)
        val check=HomeCheck()
        val live=samples.associateBy{it.identity.packageName}.mapValues{(k,v)->
            if(k==pkg)v.copy(fineFlags=0x100) else v
        }.filterKeys{it in targets}
        val proof=check.read(rows[1],live,"fw","count:1"){live[pkg]}
        assertEquals(TargetState.UNSUPPORTED_STATE,proof.state)
        assertTrue(pkg in check.returned)
        assertTrue(registeredReads(entries,setOf("unrelated")).isEmpty())
    }

    @Test fun manualAndOptOutCannotArmAutomaticReturn() {
        val row=entry(snapshot(1)).copy(state=TargetState.NEEDS_REAPPLY_POLICY)
        val model=UiModel(gate=Gate.READY,entries=listOf(row),automaticReady=true,
            autoReapply=true,scopeResolved=true)
        assertTrue(model.returnTargets(emptySet(),false).isEmpty())
        assertNull(model.copy(autoReapply=false).returnRead(emptySet(),false,true))
        val choice=OpenAutoChoice()
        var enabled=true
        val automatic=choice.permit(true){enabled}
        val manual=choice.permit(false){enabled}
        enabled=false; choice.cancel(); enabled=true
        assertFalse(automatic())
        assertTrue(manual())
    }

    @Test fun repeatedManualRefreshPreservesOnlyAnExistingSignalAndOptOutBlocksIt() {
        val type=MainActivity::class.java
        val controller=Robolectric.buildActivity(type).create()
        val blocker=kotlinx.coroutines.Job()
        try {
            val activity=controller.get()
            fun field(name:String)=type.getDeclaredField(name).apply{isAccessible=true}
            val row=entry(snapshot(1))
            val pkg=row.identity.packageName
            val model=UiModel(gate=Gate.READY,entries=listOf(row),connected=true,
                automaticReady=true,autoReapply=true,scopeResolved=true)
            type.getDeclaredMethod("setModel",UiModel::class.java).apply{isAccessible=true}.invoke(activity,model)
            // Keep the refresh in flight without opening a privileged connection.
            field("refreshJob").set(activity,blocker)
            val signals=field("homeSignals").get(activity) as HomeSignals
            assertTrue(signals.offer(model,pkg))
            val old=checkNotNull(signals.take(model){true})
            field("signalReading").set(activity,setOf(pkg))
            val checkType=type.declaredClasses.single{it.simpleName=="Check"}
            val registered=checkType.enumConstants.single{(it as Enum<*>).name=="REGISTERED"}
            val manual=type.getDeclaredMethod("manualCheck",checkType).apply{isAccessible=true}
            repeat(4){manual.invoke(activity,registered)}
            assertFalse(old.current())
            assertEquals(setOf(pkg),signals.pending())
            assertFalse(BatchRuntime.state.value.busy)
            val disable=type.getDeclaredMethod("autoReapplyChanged",Boolean::class.javaPrimitiveType)
                .apply{isAccessible=true}
            disable.invoke(activity,false)
            val disabled=type.getDeclaredMethod("getModel").apply{isAccessible=true}.invoke(activity) as UiModel
            assertFalse(disabled.autoReapply)
            assertNull(signals.take(disabled){true})
            assertFalse(signals.offer(disabled,pkg))
            assertFalse(BatchRuntime.state.value.busy)
        } finally { blocker.cancel(); controller.destroy() }
    }

    @Test fun leavingHomeRevokesTakenAndQueuedSignals() {
        val type=MainActivity::class.java
        val controller=Robolectric.buildActivity(type).create()
        try {
            val activity=controller.get()
            val signals=type.getDeclaredField("homeSignals").apply{isAccessible=true}.get(activity) as HomeSignals
            val row=entry(snapshot(1))
            val model=UiModel(gate=Gate.READY,entries=listOf(row),connected=true,
                automaticReady=true,autoReapply=true,scopeResolved=true)
            assertTrue(signals.offer(model,row.identity.packageName))
            val read=checkNotNull(signals.take(model){true})
            type.getDeclaredMethod("cancelHomeSignals").apply{isAccessible=true}.invoke(activity)
            assertFalse(read.current())
            assertNull(signals.take(model){true})
            assertFalse(BatchRuntime.state.value.busy)
        } finally { controller.destroy() }
    }
}
