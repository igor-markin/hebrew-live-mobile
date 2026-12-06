package com.markin.hebrewlive

import android.content.Intent
import android.os.IBinder
import android.telecom.Call
import android.telecom.InCallService
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Follows phone calls without any screen of its own, so that «Нажать» sends a real DTMF tone into the call.
 * Telecom binds it only while the app holds the MANAGE_ONGOING_CALLS app op, which the app's own shell process grants
 * ([CallAudio.allowCallControl]). Without it [dtmf] answers false and the key goes to the dialer as before.
 */
class CallWatch : InCallService() {
    override fun onBind(intent: Intent?): IBinder? {
        bound = true
        Trace.event("call_watch", "bound" to true)
        return super.onBind(intent)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        bound = false
        followed.clear()
        Trace.event("call_watch", "bound" to false)
        return super.onUnbind(intent)
    }

    // Runs on the app's main thread, inside every phone call: nothing here may throw.
    override fun onCallAdded(call: Call) {
        runCatching {
            followed += call
            Trace.event("call_watch", "added" to stateName(call))
        }.onFailure { Trace.error("call_watch", it) }
    }

    override fun onCallRemoved(call: Call) {
        runCatching { followed -= call }
    }

    companion object {
        @Volatile var bound = false
            private set
        // Not `calls`: inside the service that name is InCallService.getCalls(), an unmodifiable list (Pixel 28.11 crash).
        private val followed = CopyOnWriteArrayList<Call>()

        private fun stateOf(c: Call): Int = c.details.state

        private fun stateName(c: Call) = when (stateOf(c)) {
            Call.STATE_ACTIVE -> "active"
            Call.STATE_DIALING -> "dialing"
            Call.STATE_RINGING -> "ringing"
            Call.STATE_HOLDING -> "holding"
            else -> stateOf(c).toString()
        }

        /** Telecom has bound us and a call is there (in any state). */
        val anyCall: Boolean get() = bound && followed.any { stateOf(it) != Call.STATE_DISCONNECTED }

        /** The call that is talking now, if Telecom has given us one. */
        val active: Call? get() = followed.firstOrNull { stateOf(it) == Call.STATE_ACTIVE }

        /** Plays `digit` into the active call for a quarter second; false when there is no call to play it into. */
        fun dtmf(digit: Char): Boolean {
            val c = active ?: return false
            c.playDtmfTone(digit)
            Thread.sleep(250)
            c.stopDtmfTone()
            return true
        }
    }
}
