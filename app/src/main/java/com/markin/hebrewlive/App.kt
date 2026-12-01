package com.markin.hebrewlive

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** The process: one [Core] for the activity, the call service and the panel over the dialer. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        core = Core(this)
        CallService.update(this)
    }

    companion object {
        lateinit var core: Core
            private set
    }
}

/** After a restart of the phone or an update of the app: the service waits for calls again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            CallService.update(context.applicationContext)
        }
    }
}
