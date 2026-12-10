package com.markin.hebrewlive

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.markin.hebrewlive.adb.PairingService
import com.markin.hebrewlive.ui.AppActions
import com.markin.hebrewlive.ui.HebrewLiveApp

/**
 * Hebrew Live's window: the screens of ui/ over the process's [Core]. It only asks Android for what the screens
 * need (permissions, the overlay setting, Wireless debugging, the share sheet); calls and models live in [Core] and
 * [CallService], so a call is translated with this window closed too.
 */
class MainActivity : ComponentActivity() {
    private val core get() = App.core
    private var afterMic: (() -> Unit)? = null

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        core.refreshAll()
        if (granted) afterMic?.invoke() else core.state.note = "Нет доступа к микрофону"
        afterMic = null
    }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { core.refreshAll() }
    /** «Выбрать файл» of «Мой голос» (0.23): any file; BlueVoice tells sound from a BlueTTS voice file. */
    private val voiceFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { core.importVoice(it) } }

    private val actions = object : AppActions by App.core {
        override fun requestMic() {
            afterMic = null
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }

        override fun startMic() {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) core.startMic()
            else {
                afterMic = { core.startMic() }
                micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        override fun voice(action: String, arg: String) {
            // the recording of «Мой голос» needs the microphone
            if (action == "record_me" && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                afterMic = { core.voice(action, arg) }
                micPermission.launch(Manifest.permission.RECORD_AUDIO)
            } else core.voice(action, arg)
        }

        override fun pickVoiceFile() {
            runCatching { voiceFile.launch(arrayOf("audio/*", "video/*", "application/json", "application/octet-stream", "text/plain")) }
                .onFailure { core.state.blueResult = "Не открылся выбор файла: ${it.message}" }
        }

        override fun requestCallLog() = permission.launch(Manifest.permission.READ_CALL_LOG)
        override fun requestNotifications() = permission.launch(Manifest.permission.POST_NOTIFICATIONS)

        override fun requestOverlay() {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        }

        override fun pairCallAccess() {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                // the code is typed into a notification: without them there is nowhere to type it
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                core.state.note = "Разреши уведомления: код сопряжения вводится в уведомлении"
                return
            }
            runCatching { PairingService.start(this@MainActivity) }
                .onFailure { core.state.note = "Не запустилось сопряжение: ${it.message}" }
            openWirelessDebugging()
        }

        override fun openWirelessDebugging() {
            // the Wireless debugging page itself where Settings allows it, else the developer options
            val direct = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", "toggle_adb_wireless") })
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { startActivity(direct) }.onFailure {
                core.state.note = "Включи «Параметры разработчика»: 7 раз нажми «Номер сборки» в «О телефоне»"
                runCatching { startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) }
            }
        }

        override fun toDialer() {
            moveTaskToBack(true)
        }
    }

    private val keepScreen: () -> Unit = {
        if (core.state.session != null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // the call's translation over the lock screen (10.12), as the dialer is; not the rest of the app
        setShowWhenLocked(core.state.session?.kind == "call")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        core.sendToBack = { moveTaskToBack(true) }
        core.shareText = { text ->
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }, "Текст звонка"))
        }
        core.shareFile = { uri, mime, title ->
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, title))
        }
        core.listeners += keepScreen
        val start = when {
            intent?.getStringExtra(EXTRA_SCREEN) == "live" -> "live"
            !core.setupWasDone && !core.state.ready -> "setup"
            else -> "home"
        }
        setContent { HebrewLiveApp(core.state, actions, start) }
        CallService.update(this)
    }

    /** 0.26.0 (T-497): keys the app gets while in front during a call or a sim (a headset's buttons); not consumed. */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (core.state.session?.kind == "call" && event.repeatCount == 0)
            Trace.event("key_app", "code" to event.keyCode, "name" to android.view.KeyEvent.keyCodeToString(event.keyCode),
                "action" to event.action, "device" to event.device?.name, "source" to event.source)
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_SCREEN)?.let { core.state.route = it }
    }

    override fun onResume() {
        super.onResume()
        core.refreshAll()
        core.activityVisible = true
        keepScreen()
    }

    override fun onPause() {
        core.activityVisible = false
        super.onPause()
    }

    override fun onDestroy() {
        core.listeners -= keepScreen
        if (core.sendToBack != null) core.sendToBack = null
        core.shareText = null
        core.shareFile = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SCREEN = "screen"
    }
}
