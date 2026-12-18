package com.markin.hebrewlive

import android.content.Intent
import android.os.IBinder
import android.telecom.Call
import android.telecom.InCallService
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Follows phone calls without any screen of its own, so that the app's keypad and «Нажать» send a real DTMF tone into the
 * call, «Завершить» ends it and «Ответить с Тиргум» answers a ringing one (0.53.0); [changed] tells Core of each step.
 * Telecom binds it only while the app holds the MANAGE_ONGOING_CALLS app op, which the app's own shell process grants
 * ([CallAudio.allowCallControl]). Without it [dtmf] answers false and the key goes to the dialer as before.
 */
class CallWatch : InCallService() {
    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    // 0.24.5: the call's mute, as the dialer's button sets it (here or there)
    override fun onCallAudioStateChanged(audioState: android.telecom.CallAudioState?) {
        runCatching {
            val m = audioState?.isMuted ?: return
            if (m != muted) {
                muted = m
                Trace.event("call_watch", "muted" to m)
                onMuted?.invoke(m)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        bound = true
        Trace.event("call_watch", "bound" to true)
        return super.onBind(intent)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        bound = false
        followed.clear()
        runCatching { ended?.invoke() }
        Trace.event("call_watch", "bound" to false)
        return super.onUnbind(intent)
    }

    // Runs on the app's main thread, inside every phone call: nothing here may throw.
    override fun onCallAdded(call: Call) {
        runCatching {
            followed += call
            call.registerCallback(steps)
            Trace.event("call_watch", "added" to stateName(call))
            changed?.invoke()
        }.onFailure { Trace.error("call_watch", it) }
    }

    override fun onCallRemoved(call: Call) {
        runCatching {
            call.unregisterCallback(steps)
            followed -= call
            if (followed.isEmpty()) ended?.invoke()
            changed?.invoke()
        }
    }

    private val steps = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            runCatching { Trace.event("call_watch", "state" to stateName(call)); changed?.invoke() }
        }
    }

    companion object {
        /** No phone call is left: Core silences the Russian voice at once (16.12: it went on on the loudspeaker). */
        @Volatile var ended: (() -> Unit)? = null
        /** A call was added, changed its state or was removed (on the main thread). */
        @Volatile var changed: (() -> Unit)? = null
        @Volatile var bound = false
            private set
        @Volatile private var instance: CallWatch? = null
        /** The call's microphone is muted (Telecom's state, the dialer's button). */
        @Volatile var muted = false
            private set
        /** Told when the mute changes, from here or from the dialer. */
        @Volatile var onMuted: ((Boolean) -> Unit)? = null

        /** Mutes the call's microphone as the dialer's button does; false when Telecom has not bound us. */
        fun setMuted(on: Boolean): Boolean {
            val i = instance ?: return false
            if (!bound) return false
            i.setMuted(on)
            return true
        }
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

        /** The call that is talking now, if Telecom has given us one. */
        val active: Call? get() = followed.firstOrNull { stateOf(it) == Call.STATE_ACTIVE }

        /** An incoming call that rings now (not one waiting behind a call that is talking). */
        val ringing: Boolean get() = followed.any { stateOf(it) == Call.STATE_RINGING } && active == null

        /** A call that is dialing, connecting, talking or on hold. */
        val live: Boolean get() = followed.any { stateOf(it) in LIVE }
        private val LIVE = setOf(Call.STATE_ACTIVE, Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_HOLDING,
            Call.STATE_PULLING_CALL, Call.STATE_SELECT_PHONE_ACCOUNT, Call.STATE_NEW)

        /** Answers the ringing call, sound only; false when Telecom has given us none. */
        fun answer(): Boolean {
            val c = followed.firstOrNull { stateOf(it) == Call.STATE_RINGING } ?: return false
            c.answer(android.telecom.VideoProfile.STATE_AUDIO_ONLY)
            return true
        }

        /**
         * The other side as the phone knows it (10.12, Igor: «вместо собеседник пиши имя из контактов если записано или
         * номер»): the contact's name Telecom gives (no contacts permission needed), else the number; null without a
         * Telecom call (WhatsApp and other apps).
         */
        val who: String? get() {
            val c = followed.firstOrNull { stateOf(it) != Call.STATE_DISCONNECTED } ?: return null
            val d = c.details
            return d.contactDisplayName?.takeIf { it.isNotBlank() }
                ?: d.callerDisplayName?.takeIf { it.isNotBlank() }
                ?: d.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() }
        }

        /** Ends the phone call (the app's own «Завершить», 17.12); false when Telecom has given us none. */
        fun hangUp(): Boolean {
            val c = followed.firstOrNull { stateOf(it) != Call.STATE_DISCONNECTED } ?: return false
            c.disconnect()
            return true
        }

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
