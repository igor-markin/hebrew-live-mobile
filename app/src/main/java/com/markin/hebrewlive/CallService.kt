package com.markin.hebrewlive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings

/**
 * Waits for phone calls, and keeps the process alive during a session. A ringing call ([CallWatch]) gets the floating
 * «Ответить с Тиргум», a call answered as usual or dialed gets «Перевести» ([Overlay], 0.53.0); a call is translated only
 * through them. A call is seen by the audio mode (MODE_IN_CALL), which needs no permission; its audio comes through
 * the shell process Shizuku starts for the app (CallAudioService), so the app itself does not record during a call.
 */
class CallService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var audio: AudioManager
    private lateinit var overlay: Overlay
    private val core get() = App.core
    private var mic = false
    private val listener = AudioManager.OnModeChangedListener { mode -> onMode(mode) }
    private val refresh: () -> Unit = { refresh() }
    private val endLater = Runnable { if (!inCall(audio.mode) && !CallWatch.ringing) core.callEnded() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        audio = getSystemService(AudioManager::class.java)
        overlay = Overlay(this, core)
        channel()
        audio.addOnModeChangedListener(mainExecutor, listener)
        core.listeners += refresh
        Trace.event("call_service", "created" to true, "mode" to audio.mode)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // the notification's buttons, for a locked phone, where the floating one is not drawn
        when (intent?.action) {
            ACTION_ANSWER -> { core.answerWithTirgum(); return START_STICKY }
            ACTION_TRANSLATE -> { core.translateCall(); return START_STICKY }
        }
        if (intent?.action == ACTION_SAVE_LOG) {
            // from the notification: the journal goes to Downloads, the service goes on as it was
            core.saveLog()
            return START_STICKY
        }
        mic = intent?.getBooleanExtra(EXTRA_MIC, false) == true
        foreground()
        onMode(audio.mode)
        refresh()
        return START_STICKY
    }

    private fun foreground() {
        val types = if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        try {
            startForeground(ID, notification(), types)
        } catch (e: Throwable) {
            // the microphone type only from the front; the special use type always
            Trace.error("foreground", e, "mic" to mic)
            runCatching { startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }
        }
    }

    private fun onMode(mode: Int) {
        if (inCall(mode)) {
            main.removeCallbacks(endLater)
            core.callAudio()
        } else if (core.sessionKind == "call" || core.wanted) {
            // the mode may flicker while a call is put on hold or the route changes: a call ends after a moment
            main.removeCallbacks(endLater)
            main.postDelayed(endLater, 1500)
        }
    }

    private fun refresh() {
        val s = core.state.session
        val draw = Settings.canDrawOverlays(this)
        when {
            core.state.offer != null && draw -> overlay.show(core.state.offer)
            s?.kind == "call" && core.state.overlayOn && draw && !core.activityVisible -> overlay.show(null)
            else -> overlay.hide()
        }
        getSystemService(NotificationManager::class.java).notify(ID, notification())
    }

    private fun channel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Перевод звонков", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Tirgum ждёт звонка или переводит"
            setShowBadge(false)
        })
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_SCREEN, if (core.state.session != null) "live" else "home")
        }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val s = core.state.session
        val offer = core.state.offer
        val text = when {
            s?.kind == "call" -> "Перевожу звонок"
            s?.kind == "mic" -> "Перевожу с микрофона"
            offer == com.markin.hebrewlive.ui.Offer.ANSWER -> "Звонок: ответь с Тиргум, чтобы переводить"
            offer == com.markin.hebrewlive.ui.Offer.START -> "Звонок без перевода"
            else -> "Жду звонка: «Ответить с Тиргум» включит перевод"
        }
        fun action(what: String) = PendingIntent.getService(this, what.hashCode(), Intent(this, CallService::class.java).setAction(what),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val saveLog = PendingIntent.getService(this, 1, Intent(this, CallService::class.java).setAction(ACTION_SAVE_LOG),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Tirgum")
            .setContentText(text)
            .setContentIntent(open)
            .apply {
                when (offer) {
                    com.markin.hebrewlive.ui.Offer.ANSWER -> addAction(Notification.Action.Builder(null, "Ответить с Тиргум", action(ACTION_ANSWER)).build())
                    com.markin.hebrewlive.ui.Offer.START -> addAction(Notification.Action.Builder(null, "Перевести", action(ACTION_TRANSLATE)).build())
                    // not during a session
                    null -> if (s == null) addAction(Notification.Action.Builder(null, "Сохранить журнал", saveLog).build())
                }
            }
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    override fun onDestroy() {
        audio.removeOnModeChangedListener(listener)
        core.listeners -= refresh
        overlay.hide()
        main.removeCallbacksAndMessages(null)
        Trace.event("call_service", "destroyed" to true)
        super.onDestroy()
    }

    companion object {
        private const val ID = 7
        private const val CHANNEL = "service"
        private const val EXTRA_MIC = "mic"
        private const val ACTION_SAVE_LOG = "save_log"
        private const val ACTION_ANSWER = "answer"
        private const val ACTION_TRANSLATE = "translate"

        /** Runs the service: it always waits for calls, for the floating buttons. */
        fun update(context: Context, mic: Boolean = false) {
            val intent = Intent(context, CallService::class.java).putExtra(EXTRA_MIC, mic)
            try {
                context.startForegroundService(intent)
            } catch (e: Throwable) {
                // Android refuses a service started from the background: it starts with the app next time
                Trace.error("call_service_start", e)
            }
        }
    }
}
