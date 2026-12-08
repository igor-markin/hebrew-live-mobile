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
 * Waits for phone calls while autostart is on, and keeps the process (and its loaded models) alive during a
 * session. A call is seen by the audio mode (MODE_IN_CALL), which needs no permission; its audio comes through
 * the app's own shell process (shell/ShellLink), so the app itself does not record during a call. The panel over the dialer ([Overlay]) lives here.
 */
class CallService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var audio: AudioManager
    private lateinit var overlay: Overlay
    private val core get() = App.core
    private var mic = false
    private val listener = AudioManager.OnModeChangedListener { mode -> onMode(mode) }
    private val refresh: () -> Unit = { refresh() }
    private val endLater = Runnable { if (!inCall(audio.mode)) core.callEnded() }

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
        // 0.26.0 (T-497): a VoIP call (WhatsApp, Telegram) — what the shell can capture of it, once a call
        if (mode == android.media.AudioManager.MODE_IN_COMMUNICATION) core.voipSeen()
        if (inCall(mode)) {
            main.removeCallbacks(endLater)
            if (core.autostart || core.sessionKind == "call") core.callStarted()
        } else if (core.sessionKind == "call") {
            // the mode may flicker while a call is put on hold or the route changes: a call ends after a moment
            main.removeCallbacks(endLater)
            main.postDelayed(endLater, 1500)
        }
    }

    private fun refresh() {
        val s = core.state.session
        val show = s?.kind == "call" && core.state.overlayOn && Settings.canDrawOverlays(this) && !core.activityVisible
        if (show) overlay.show() else overlay.hide()
        getSystemService(NotificationManager::class.java).notify(ID, notification())
        if (s == null && !core.autostart) stopSelf()
    }

    private fun channel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Перевод звонков", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Hebrew Live ждёт звонка или переводит"
            setShowBadge(false)
        })
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_SCREEN, if (core.state.session != null) "live" else "home")
        }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val s = core.state.session
        val text = when {
            s?.kind == "call" -> if (s.recording) "Перевожу звонок · запись идёт" else "Перевожу звонок"
            s?.kind == "mic" -> "Перевожу с микрофона"
            else -> "Жду звонка: перевод включится сам"
        }
        val saveLog = PendingIntent.getService(this, 1, Intent(this, CallService::class.java).setAction(ACTION_SAVE_LOG),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Hebrew Live")
            .setContentText(text)
            .setContentIntent(open)
            .apply {
                // not during a session: the journal is packed once its recording is closed
                if (s == null) addAction(Notification.Action.Builder(null, "Сохранить журнал", saveLog).build())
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

        /** Runs the service when autostart is on or a session goes on, else stops it. */
        fun update(context: Context, mic: Boolean = false) {
            val core = App.core
            val need = core.autostart || core.sessionKind != null || mic
            val intent = Intent(context, CallService::class.java).putExtra(EXTRA_MIC, mic)
            try {
                if (need) context.startForegroundService(intent) else context.stopService(intent)
            } catch (e: Throwable) {
                // Android refuses a service started from the background: it starts with the app next time
                Trace.error("call_service_start", e, "need" to need)
            }
        }
    }
}
