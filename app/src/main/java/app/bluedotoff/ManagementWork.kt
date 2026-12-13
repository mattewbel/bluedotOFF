package app.bluedotoff

import android.content.Context
import app.bluedotoff.adb.LocalAdbSession
import app.bluedotoff.adb.WatchClient
import app.bluedotoff.core.*

/** Local journal work under the same ownership as all target writers. Never opens a shell connection. */
internal object ManagementWork {
    fun run(app:Context,expected:List<Entry>,exclude:Boolean):BatchOutcome {
        val journal=JournalStore(app)
        var error=""
        try {
            LocalAdbSession.exclusive {
                ManagementExclusion.change(journal,expected,exclude)
                // Once committed and reread, presentation/contact cleanup cannot turn success into failure.
                runCatching{CurrentReadRecovery.complete(app,expected.map{it.identity.packageName})}
                runCatching{WatchClient.refreshManagedTargets(app)}
            }
        }catch(failure:Exception){error=UiText.error(failure.message?:UiText.GENERIC_ERROR)}
        val entries=try{journal.entries()}catch(_:Exception){error="복원 기록을 확인하지 못했어요";emptyList()}
        runCatching{ReapplyNotification.clear(app)}
        runCatching{StatusWidget.update(app)}
        return BatchOutcome(false,emptyList(),entries,emptyList(),error=error,managementExcluded=exclude)
    }
}
