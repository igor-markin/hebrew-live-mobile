package com.markin.hebrewlive

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.markin.hebrewlive.ui.ReturnBubble

/**
 * A small round button over the dialer during a call (10.12, Igor: no floating panel; «из звонилки назад — маленький
 * кружок поверх»): one tap opens the call's translation screen again. It never takes the keyboard focus, so the dialer
 * keeps working; it can be dragged up and down.
 */
class Overlay(private val context: Context, private val core: Core) : LifecycleOwner, SavedStateRegistryOwner {
    private val wm = context.getSystemService(WindowManager::class.java)
    private var view: ComposeView? = null
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    private var bubbleY = 300

    init {
        saved.performAttach()
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
    }

    private fun params() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.END
        y = bubbleY
    }

    fun show() {
        if (view != null) return
        val v = ComposeView(context).apply {
            setViewTreeLifecycleOwner(this@Overlay)
            setViewTreeSavedStateRegistryOwner(this@Overlay)
            setContent {
                ReturnBubble(core.state, onOpenApp = { openApp() },
                    onDrag = { dy -> bubbleY = (bubbleY + dy).coerceIn(0, 2400); relayout() })
            }
        }
        try {
            wm.addView(v, params())
            view = v
            registry.currentState = Lifecycle.State.RESUMED
            Trace.event("overlay", "shown" to true)
        } catch (e: Throwable) {
            Trace.error("overlay_show", e)
        }
    }

    private fun relayout() {
        val v = view ?: return
        runCatching { wm.updateViewLayout(v, params()) }
    }

    fun hide() {
        val v = view ?: return
        view = null
        registry.currentState = Lifecycle.State.CREATED
        runCatching { wm.removeView(v) }
        Trace.event("overlay", "shown" to false)
    }

    private fun openApp() {
        context.startActivity(Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_SCREEN, "live")
        })
    }
}
