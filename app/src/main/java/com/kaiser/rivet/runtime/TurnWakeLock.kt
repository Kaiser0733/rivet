package com.kaiser.rivet.runtime

import android.content.Context
import android.os.PowerManager

/** Keeps the CPU awake while any turn runs; one lock shared by overlapping turns. */
internal class TurnWakeLock(context: Context) {
    private val lock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)
        .apply { setReferenceCounted(false) }
    private val owners = mutableSetOf<String>()

    @Synchronized fun acquire(owner: String) {
        if (!owners.add(owner)) return
        if (!lock.isHeld) lock.acquire()
    }

    @Synchronized fun release(owner: String) {
        if (!owners.remove(owner)) return
        if (owners.isEmpty() && lock.isHeld) lock.release()
    }

    @Synchronized fun releaseAll() {
        owners.clear()
        if (lock.isHeld) lock.release()
    }

    companion object {
        const val TAG = "rivet:turn"
    }
}
