package app.bluedotoff

import android.content.Context
import java.io.File

/** Test application sandbox only. Never compiled into an APK. */
internal object JournalTestFiles {
    fun clear(context:Context) {
        context.noBackupFilesDir.listFiles()?.filter { it.name == "original-bit-journal.json" || it.name.startsWith("original-bit-journal.json.") }
            ?.forEach { check(!it.isDirectory); check(it.delete()) }
    }
    fun forceReplicaRead(context:Context) { check(File(context.noBackupFilesDir,"original-bit-journal.json").delete()) }
}
