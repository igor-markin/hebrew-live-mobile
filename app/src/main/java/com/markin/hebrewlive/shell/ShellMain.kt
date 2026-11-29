package com.markin.hebrewlive.shell

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import com.markin.hebrewlive.CallAudioService
import com.markin.hebrewlive.ShellEnv
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * The call-audio process, started by [ShellLink] through the app's own adb session:
 *
 *     CLASSPATH=<this APK> app_process /system/bin --nice-name=hebrewlive_shell com.markin.hebrewlive.shell.ShellMain <token> <version> <package>
 *
 * It runs as the shell user (uid 2000), which Android lets record a phone call. It hands its [CallAudioService]
 * binder to the app through the app's [ShellProvider] and then serves it; when the app's process dies it hands the
 * binder again to the next one. It ends when the app asks ([CallAudioService.destroy]), when the app is gone
 * (uninstalled) or with the phone.
 */
object ShellMain {
    private const val TAG = "HebrewLiveShell"

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size < 3) {
            System.err.println("usage: ShellMain <token> <version> <package>")
            exitProcess(2)
        }
        val (token, version, pkg) = args
        launchToken = token
        launchPackage = pkg
        Log.i(TAG, "start pid ${Process.myPid()} uid ${Process.myUid()} version $version")
        Looper.prepareMainLooper()
        // AudioRecord needs an ActivityThread with a system context. ActivityThread creates its Handler
        // on the calling thread's looper, so it must be made here, on the main thread, before anything else (as
        // scrcpy does); made later on a binder thread it throws.
        runCatching { ShellEnv.prepare() }.onFailure { Log.w(TAG, "shell environment", it) }
        val service = CallAudioService()
        thread(name = "deliver", isDaemon = true) { deliverForever(service, token, version.toIntOrNull() ?: 0, pkg) }
        Looper.loop()
    }

    @Volatile private var launchToken = ""
    @Volatile private var launchPackage = ""
    /** The app's APK lives here; anything else (or a quote) is refused. */
    private val APK = Regex("/data/app/[A-Za-z0-9._~=+/-]+/base\\.apk")

    /**
     * After an update: starts the new APK's process the way [ShellLink] does over adb, from this process, which
     * is already the shell user. No Wireless debugging needed. This process keeps serving until the app, given
     * the new binder, ends it; if the new one never comes, nothing is lost.
     */
    fun relaunch(apk: String, version: Int): String {
        if (!APK.matches(apk)) return "refused: $apk"
        val main = ShellMain::class.java.name
        val cmd = "setsid sh -c 'CLASSPATH=$apk exec app_process /system/bin --nice-name=hebrewlive_shell " +
            "$main $launchToken $version $launchPackage' </dev/null >/dev/null 2>&1 &"
        val p = ProcessBuilder("/system/bin/sh", "-c", cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        val code = p.waitFor()
        Log.i(TAG, "relaunch $version: $code $out")
        return if (code == 0) "ok" else "sh: $code $out"
    }

    /** Hands the binder to the app, waits for the app's process to die, hands it again. */
    private fun deliverForever(service: Binder, token: String, version: Int, pkg: String) {
        var failures = 0
        while (true) {
            val app = runCatching { deliver(service, token, version, pkg) }
                .onFailure { Log.w(TAG, "deliver", it) }.getOrNull()
            if (app == null) {
                failures++
                // the app was uninstalled, or it refuses this process (an older token): nothing to serve
                if (failures >= 20) {
                    Log.w(TAG, "the app does not take the binder: exit")
                    exitProcess(0)
                }
                Thread.sleep(3_000)
                continue
            }
            failures = 0
            val dead = java.util.concurrent.CountDownLatch(1)
            val recipient = IBinder.DeathRecipient { dead.countDown() }
            if (runCatching { app.linkToDeath(recipient, 0) }.isFailure) continue
            dead.await()
            Log.i(TAG, "the app's process died: hand the binder to the next one")
            Thread.sleep(1_000)
        }
    }

    /**
     * One hand-over through the app's provider (`<package>.shell`), the way Shizuku hands its binder:
     * IActivityManager.getContentProviderExternal, then IContentProvider.call. Returns the app's own binder (its
     * death means the app's process died), or null when the app said no.
     */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun deliver(service: Binder, token: String, version: Int, pkg: String): IBinder? {
        val authority = "$pkg.shell"
        val sm = Class.forName("android.os.ServiceManager")
        val amBinder = sm.getMethod("getService", String::class.java).invoke(null, "activity") as IBinder
        val am = Class.forName("android.app.IActivityManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, amBinder)!!
        val get = am.javaClass.methods.first { it.name == "getContentProviderExternal" && it.parameterTypes.size == 4 }
        val holder = get.invoke(am, authority, 0, null, authority) ?: return null
        val provider = holder.javaClass.getField("provider").get(holder) ?: return null
        try {
            val extras = Bundle().apply {
                putBinder(ShellProvider.KEY_BINDER, service)
                putString(ShellProvider.KEY_TOKEN, token)
                putInt(ShellProvider.KEY_VERSION, version)
            }
            val call = provider.javaClass.methods.first {
                it.name == "call" && it.parameterTypes.size == 5 && it.parameterTypes[0] == AttributionSource::class.java
            }
            val source = AttributionSource.Builder(Process.myUid()).setPackageName("com.android.shell").build()
            val reply = call.invoke(provider, source, authority, ShellProvider.METHOD, null, extras) as Bundle?
            return reply?.getBinder(ShellProvider.KEY_BINDER)
        } finally {
            runCatching {
                am.javaClass.methods.first { it.name == "removeContentProviderExternal" && it.parameterTypes.size == 2 }
                    .invoke(am, authority, null)
            }
        }
    }
}
