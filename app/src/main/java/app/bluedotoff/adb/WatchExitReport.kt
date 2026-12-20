package app.bluedotoff.adb

import android.os.Binder
import android.os.IBinder
import android.os.Parcel

internal enum class WatchPhase { INITIAL_REPLY, TARGET_REPLY, FIRST_HEARTBEAT }

internal enum class WatchExitReason {
    INSTALL_LOOKUP_UNAVAILABLE, INSTALL_CHECK_FAILED, APP_REQUESTED_STOP, CONTACT_REFUSED,
    APP_REPLACED, APP_REMOVED, WATCH_LOOP_EXCEPTION, WATCH_LOOP_ENDED, STARTUP_EXCEPTION, RUNTIME_LINKAGE_ERROR,
    // The one-way callback encodes ordinals. Append new reasons after all previously shipped ones.
    INSTALL_LOOKUP_DENIED, INSTALL_UID_PACKAGES_UNAVAILABLE, INSTALL_IDENTITY_MISMATCH
}

/** One-way hint to the already authenticated app. No lookup of a replacement app, reply or privileged operation. */
internal object WatchExitReport {
    private const val DESCRIPTOR = "app.bluedotoff.watch.exit.v1"
    const val EXTRA = "exitReport"

    private const val PHASE = IBinder.FIRST_CALL_TRANSACTION + 1

    fun receiver(onPhase: (WatchPhase) -> Unit = {}, record: (WatchExitReason) -> Unit): IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if ((code != IBinder.FIRST_CALL_TRANSACTION && code != PHASE) || flags and IBinder.FLAG_ONEWAY == 0 ||
                Binder.getCallingUid() != 2000) return false
            data.enforceInterface(DESCRIPTOR)
            if (data.dataAvail() != 4) return false
            val value = data.readInt()
            if (code == PHASE) onPhase(WatchPhase.entries.getOrNull(value) ?: return false)
            else record(WatchExitReason.entries.getOrNull(value) ?: return false)
            return true
        }
    }

    fun send(endpoint: IBinder?, reason: WatchExitReason) = send(endpoint, IBinder.FIRST_CALL_TRANSACTION, reason.ordinal)
    fun phase(endpoint: IBinder?, value: WatchPhase) = send(endpoint, PHASE, value.ordinal)

    private fun send(endpoint: IBinder?, code: Int, value: Int) {
        if (endpoint == null) return
        runCatching {
            val parcel = Parcel.obtain()
            try {
                parcel.writeInterfaceToken(DESCRIPTOR)
                parcel.writeInt(value)
                endpoint.transact(code, parcel, null, IBinder.FLAG_ONEWAY)
            } finally {
                parcel.recycle()
            }
        }
    }
}
