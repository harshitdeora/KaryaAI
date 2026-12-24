package app.karyaai.screen

import android.app.KeyguardManager
import android.graphics.PixelFormat
import android.graphics.Rect
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.karyaai.AssistantState
import app.karyaai.KaryaApp
import app.karyaai.Phase
import app.karyaai.ui.FloatingMic
import app.karyaai.ui.FloatingPanel
import app.karyaai.ui.Localized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** What the pen mark shows right now. */
class OverlayState {
    val mark = MutableStateFlow<Mark?>(null)

    sealed interface Mark {
        data class Around(val bounds: Rect) : Mark
        data object SwipeUp : Mark
    }

    fun mark(bounds: Rect) {
        mark.value = Mark.Around(bounds)
    }

    fun swipeHint() {
        mark.value = Mark.SwipeUp
    }

    fun clear() {
        mark.value = null
    }
}

/** The floating mic, the panel that opens from it, and the pen mark, over other apps. */
class Overlay(private val service: KaryaService, private val app: KaryaApp) {
    val state = OverlayState()
    val frontApp = MutableStateFlow("")

    private val windows = service.getSystemService(WindowManager::class.java)
    private val keyguard = service.getSystemService(KeyguardManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val owner = OverlayOwner()

    private val markView = MarkView(service)
    private val micView = compose { FloatingMic(onTap = ::onTap, onDrag = ::moveMic) }
    private val panelView = compose { FloatingPanel(app.assistant, onClose = ::closePanel) }

    private val micLayout = layout(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
        gravity = Gravity.TOP or Gravity.START
        x = service.resources.displayMetrics.run { widthPixels - (76 * density).toInt() }
        y = (service.resources.displayMetrics.heightPixels * 0.62f).toInt()
    }
    private val panelLayout = layout(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.BOTTOM }
    private val markLayout = layout(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
        flags = flags or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_LAYOUT_NO_LIMITS
        layoutInDisplayCutoutMode =
            if (android.os.Build.VERSION.SDK_INT >= 30) LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }

    fun start() {
        owner.resume()
        scope.launch {
            combine(app.assistant.state, frontApp, app.prefs.floatingMic, ::Triple).collectLatest { (assistant, front, micOn) ->
                val hidden = front == app.packageName || (Guard.isMoneyApp(front) && !assistant.busy)
                when {
                    hidden -> show(panel = false, mic = false)
                    assistant.busy -> show(panel = true, mic = false)
                    else -> {
                        // Leave the answer up long enough to read, then shrink back to the mic.
                        if (panelView.isAttachedToWindow) delay(5000)
                        show(panel = false, mic = micOn)
                    }
                }
            }
        }
        scope.launch {
            state.mark.collect { mark ->
                markView.show(mark)
                toggle(markView, markLayout, mark != null)
                // Keep the panel out of the way of the thing the user has to tap.
                val low = when (mark) {
                    is OverlayState.Mark.Around -> mark.bounds.centerY() > service.resources.displayMetrics.heightPixels * 0.55f
                    OverlayState.Mark.SwipeUp -> true
                    null -> return@collect
                }
                val gravity = if (low) Gravity.TOP else Gravity.BOTTOM
                if (panelLayout.gravity != gravity) {
                    panelLayout.gravity = gravity
                    if (panelView.isAttachedToWindow) windows.updateViewLayout(panelView, panelLayout)
                }
            }
        }
    }

    fun stop() {
        scope.cancel()
        listOf(markView, micView, panelView).forEach { toggle(it, markLayout, false) }
        owner.destroy()
    }

    private val AssistantState.busy get() = phase != Phase.Idle || card != null

    private fun onTap() {
        if (!keyguard.isKeyguardLocked) app.assistant.tapMic()
    }

    private fun closePanel() {
        app.assistant.stop()
        show(panel = false, mic = app.prefs.floatingMic.value)
    }

    private fun moveMic(dx: Float, dy: Float) {
        micLayout.x += dx.toInt()
        micLayout.y += dy.toInt()
        if (micView.isAttachedToWindow) windows.updateViewLayout(micView, micLayout)
    }

    private fun show(panel: Boolean, mic: Boolean) {
        toggle(panelView, panelLayout, panel)
        toggle(micView, micLayout, mic)
        if (!panel) panelLayout.gravity = Gravity.BOTTOM
    }

    private fun toggle(view: View, layout: LayoutParams, visible: Boolean) {
        if (visible == (view.parent != null)) return
        try {
            if (visible) windows.addView(view, layout) else windows.removeViewImmediate(view)
        } catch (e: WindowManager.BadTokenException) {
            Log.w("KaryaAI", "the service has gone, so there is nothing to draw on", e)
        }
    }

    private fun layout(width: Int, height: Int) = LayoutParams(
        width, height, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT,
    )

    private fun compose(content: @Composable () -> Unit) = ComposeView(service).apply {
        setViewTreeLifecycleOwner(owner)
        setViewTreeSavedStateRegistryOwner(owner)
        setContent { Localized(app.prefs, content) }
    }
}

/** Compose expects an activity around it. This is the little that it needs. */
private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this).apply {
        performAttach()
        performRestore(null)
    }
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    fun resume() {
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
    }
}
