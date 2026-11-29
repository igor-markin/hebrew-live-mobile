package com.markin.hebrewlive.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.os.IBinder
import android.util.Log
import com.markin.hebrewlive.Trace
import com.markin.hebrewlive.shell.ShellLink
import kotlin.concurrent.thread

/**
 * Pairing with Wireless debugging, once. The code dialog of «Подключить устройство с кодом» closes as soon as
 * Settings goes to the background, so the six digits are typed into this service's notification, over Settings.
 * (The same flow as Shizuku's pairing service; written anew here.)
 *
 * While it runs it watches mDNS for the pairing port; when the dialog is open the notification asks for the code.
 * On success it starts the shell process right away ([ShellLink.start]).
 */
class PairingService : Service() {
    private var watcher: Adb.Watcher? = null
    @Volatile private var port = -1
    @Volatile private var host = "127.0.0.1"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Сопряжение с отладкой по Wi-Fi", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                setShowBadge(false)
            })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                foreground(searching())
                watch()
            }
            ACTION_REPLY -> {
                val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)?.toString().orEmpty()
                val p = intent.getIntExtra(KEY_PORT, -1)
                val h = intent.getStringExtra(KEY_HOST) ?: host
                foreground(simple("Сопрягаю…", "Проверяю код"))
                if (p > 0) pair(h, p, code.filter { it.isDigit() }) else watch()
            }
            ACTION_STOP -> finish()
            else -> return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    private fun watch() {
        if (watcher != null) return
        val nsd = getSystemService(NsdManager::class.java) ?: return
        watcher = Adb.Watcher(nsd, Adb.PAIRING) { h, p ->
            if (p == port) return@Watcher
            port = p
            host = h.hostAddress ?: "127.0.0.1"
            Log.i(TAG, "pairing port $host:$p")
            notifyManager().notify(ID, askCode(host, p))
        }.also { it.start() }
    }

    private fun pair(h: String, p: Int, code: String) {
        thread(name = "adb-pair") {
            val result = runCatching { Adb.pair(this, h, p, code) }
            val error = result.exceptionOrNull()
            Trace.event("adb_pair", "ok" to result.isSuccess, "error" to error?.message?.take(200))
            if (error == null) {
                stopWatch()
                notifyManager().notify(ID, simple("Сопряжено", "Запускаю звук звонка…"))
                val ok = ShellLink.start(this)
                done(if (ok) simple("Hebrew Live: звук звонка работает", "«Отладку по Wi-Fi» можно выключить.")
                else simple("Сопряжено, но звук звонка не запустился", ShellLink.lastError.ifEmpty { "Открой Hebrew Live и нажми «Запустить»." }))
            } else {
                val text = when {
                    Adb.wrongCode(error) -> "Код не подошёл. Нажми «Подключить устройство с кодом» ещё раз."
                    error is java.net.ConnectException -> "Окно с кодом закрылось. Открой его снова."
                    else -> error.message ?: error.toString()
                }
                port = -1
                notifyManager().notify(ID, simple("Не сопряжено", text, retry = true))
            }
        }
    }

    private fun done(n: Notification) {
        stopForeground(STOP_FOREGROUND_DETACH)
        notifyManager().notify(ID, n)
        stopSelf()
    }

    private fun finish() {
        stopWatch()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopWatch() {
        watcher?.stop()
        watcher = null
    }

    override fun onDestroy() {
        stopWatch()
        super.onDestroy()
    }

    private fun foreground(n: Notification) {
        try {
            startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (e: Throwable) {
            Log.w(TAG, "startForeground", e)
            notifyManager().notify(ID, n)
        }
    }

    private fun notifyManager() = getSystemService(NotificationManager::class.java)

    private fun builder() = Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
        .setOnlyAlertOnce(false)

    private fun searching(): Notification = builder()
        .setContentTitle("Жду код сопряжения")
        .setContentText("В «Отладке по Wi-Fi» нажми «Подключить устройство с кодом»")
        .addAction(stopAction())
        .build()

    private fun askCode(h: String, p: Int): Notification {
        val input = RemoteInput.Builder(KEY_CODE).setLabel("Код из 6 цифр").build()
        val reply = PendingIntent.getForegroundService(this, 1,
            Intent(this, PairingService::class.java).setAction(ACTION_REPLY).putExtra(KEY_PORT, p).putExtra(KEY_HOST, h),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return builder()
            .setContentTitle("Введи код сопряжения")
            .setContentText("Шесть цифр из окна «Подключить устройство»")
            .addAction(Notification.Action.Builder(null, "Ввести код", reply).addRemoteInput(input).build())
            .addAction(stopAction())
            .build()
    }

    private fun simple(title: String, text: String, retry: Boolean = false): Notification = builder()
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .apply { if (retry) addAction(stopAction()) }
        .build()

    private fun stopAction(): Notification.Action = Notification.Action.Builder(null, "Отмена",
        PendingIntent.getService(this, 2, Intent(this, PairingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
    ).build()

    companion object {
        private const val TAG = "HebrewLiveAdb"
        private const val CHANNEL = "adb_pairing"
        private const val ID = 7301
        private const val ACTION_START = "start"
        private const val ACTION_REPLY = "reply"
        private const val ACTION_STOP = "stop"
        private const val KEY_CODE = "code"
        private const val KEY_PORT = "port"
        private const val KEY_HOST = "host"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, PairingService::class.java).setAction(ACTION_START))
        }
    }
}
