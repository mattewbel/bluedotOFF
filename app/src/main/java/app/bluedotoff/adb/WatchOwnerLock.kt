package app.bluedotoff.adb

import android.net.LocalServerSocket
import android.system.Os
import android.system.OsConstants

/** SPECIAL BUILD: kernel-owned, process-lifetime exclusion shared by every launch route.
 * This abstract socket is never accepted/read/written and exposes no privileged commands.
 * Failure is ambiguous (another owner, name reservation or OS failure): always fail closed. */
internal object WatchOwnerLock {
    private var owner: LocalServerSocket? = null
    @Synchronized fun acquire(): Boolean {
        if (owner != null) return false
        val socket = try { LocalServerSocket("app.bluedotoff.watch.owner.u0") }
            catch (_: Exception) { return false }
        try {
            val flags = Os.fcntlInt(socket.fileDescriptor, OsConstants.F_GETFD, 0)
            Os.fcntlInt(socket.fileDescriptor, OsConstants.F_SETFD, flags or OsConstants.FD_CLOEXEC)
        } catch (_: Exception) {
            runCatching { socket.close() }
            return false
        }
        owner = socket
        return true
    }
}
