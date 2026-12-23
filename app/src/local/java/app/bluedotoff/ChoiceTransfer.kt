package app.bluedotoff

import android.content.Context
import android.net.Uri
import app.bluedotoff.adb.WirelessWork
import app.bluedotoff.core.*
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.*

internal data class ChoicePreview(val total:Int,val apps:List<Snapshot>)

internal object ChoiceTransfer {
    fun bounded(input:InputStream):ByteArray {
        val bytes=ByteArrayOutputStream()
        val part=ByteArray(8192)
        while(true) {
            val n=input.read(part,0,minOf(part.size,ChoiceList.MAX_BYTES+1-bytes.size()))
            if(n<0)return bytes.toByteArray()
            require(n>0 && bytes.size()+n<=ChoiceList.MAX_BYTES)
            bytes.write(part,0,n)
        }
    }
    fun read(c:Context,uri:Uri):List<ChoiceList.Item> {
        require(uri.scheme=="content" && !uri.authority.isNullOrBlank())
        return ChoiceList.decode(requireNotNull(c.contentResolver.openInputStream(uri)).use(::bounded))
    }
    // Across picker recreation keep only a digest in saved state. A changed selection
    // must never silently travel to the destination chosen for a different list.
    fun exportBytes(expected:String,cached:ByteArray?,entries:()->List<Entry>):ByteArray {
        require(expected.isNotEmpty())
        val bytes=cached?:ChoiceList.encode(entries())
        require(BinderBackend.digest(bytes)==expected)
        return bytes
    }
    fun write(c:Context,uri:Uri,bytes:ByteArray) {
        require(uri.scheme=="content" && !uri.authority.isNullOrBlank())
        requireNotNull(c.contentResolver.openOutputStream(uri,"wt")).use{it.write(bytes)}
    }

    internal fun eligible(items:List<ChoiceList.Item>,scope:ApplicationScope,registered:List<Entry>,
            apps:List<DiscoveredApp>,current:List<Snapshot>):ChoicePreview {
        val names=items.map{it.packageName}.toSet()
        val ui=UiModel(entries=registered,discovered=apps,applicationScope=scope)
        val rows=ScopePolicy.list(apps,scope,AppFilter.ALL,"",false).filter{it.packageName in names}
        val snapshots=current.filter{it.identity.userId==0 && UidPolicy.userId(it.identity.uid)==0}.groupBy{it.identity.packageName}
        val allowed=rows.filter{it.authoritative && ui.canSelectAll(it)}.mapNotNull { row ->
            snapshots[row.packageName]?.singleOrNull()?.takeIf{
                it.identity.uid==row.uid && it.applicationScope==scope && ScopePolicy.includes(it,scope)
            }
        }
        val matches=ChoiceList.match(items,allowed,registered)
        return ChoicePreview(items.size,allowed.filter{it.identity.packageName in matches})
    }

    /** No permission operation here. Read the same picker scope and verify signing information
     * on the new device before letting the user choose specific items. */
    suspend fun preview(c:Context,items:List<ChoiceList.Item>,scope:ApplicationScope):ChoicePreview =
        withContext(Dispatchers.IO) {
            val job=currentCoroutineContext()
            fun checkVisit(){
                job.ensureActive()
                check(ForegroundState.canStartTargets && !BatchRuntime.state.value.busy)
            }
            checkVisit()
            val registered=JournalStore(c).entries()
            val wanted=items.map{it.packageName}.toSet()
            val snapshots=WirelessWork.run(c,true,hold=true,stillWanted={job.isActive && ForegroundState.canStartTargets}) { port ->
                checkVisit()
                val current=mutableListOf<Snapshot>()
                val scan=port.discover(checkCancelled=::checkVisit,onSnapshot={
                    if(it.identity.packageName in wanted)current+=it
                })
                eligible(items,scope,registered,scan.apps,current)
            }
            checkVisit()
            snapshots
        }
}
