package com.markin.hebrewlive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process

/**
 * Restarts the app (0.19.0, the KleidiAI switch: the translator's library is chosen when the process starts). Runs in
 * its own process (":restart"): it ends the app's process, opens the app again in a new one and ends itself.
 */
class Restart : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pid = intent.getIntExtra(PID, 0)
        if (pid > 0) Process.killProcess(pid)
        // a moment for the old process to go, so the app starts in a new one
        Handler(Looper.getMainLooper()).postDelayed({
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            finish()
            Runtime.getRuntime().exit(0)
        }, 500)
    }

    companion object {
        private const val PID = "pid"

        fun now(context: Context) {
            context.startActivity(Intent(context, Restart::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(PID, Process.myPid()))
        }
    }
}
