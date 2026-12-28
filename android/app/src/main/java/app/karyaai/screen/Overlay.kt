package app.karyaai.screen

import android.app.KeyguardManager
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.PowerManager
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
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
import app.karyaai.PausedFor
import app.karyaai.Phase
import app.karyaai.ui.FloatingMic
import app.karyaai.ui.FloatingPanel
import app.karyaai.ui.Localized
import app.karyaai.ui.asks
import app.karyaai.ui.working
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** What the pen mark shows right now. */
class OverlayState {
    val mark = MutableStateFlow<Mark?>(null)

    /** A loop around the thing to tap. */
    data class Mark(val bounds: Rect)

    fun mark(bounds: Rect) {
        mark.value = Mark(bounds)
    }

    /** Where the panel should be when there is no mark: true for the top of the screen, false for the bottom, null for either. */
    val panelOnTop = MutableStateFlow<Boolean?>(null)

    fun keepPanel(top: Boolean) {
        panelOnTop.value = top
    }

    /** KaryaAI is about to tap or swipe, and its own character must not catch that. */
    val aside = MutableStateFlow(false)

    suspend fun <T> outOfTheWay(act: suspend () -> T): T {
        aside.value = true
        try {
            delay(50) // Android needs a moment to hear about it
            return act()
        } finally {
            aside.value = false
        }
    }

    fun clear() {
        mark.value = null
        panelOnTop.value = null
    }
}

internal suspend fun <T> OverlayState?.performOnce(action: suspend () -> T): T =
    if (this == null) action() else outOfTheWay(action)

/** The floating mic, the panel that opens from it, and the pen mark, over other apps. */
class Overlay(private val service: KaryaService, private val app: KaryaApp) {
    val state = OverlayState()
    val frontApp = MutableStateFlow("")

    /** Android can be late to report that a picture chooser has closed over our own screen, but the screen itself knows. */
    private val front = combine(frontApp, app.inFront) { other, us -> if (us) app.packageName else other }

    private val windows = service.getSystemService(WindowManager::class.java)
    private val keyguard = service.getSystemService(KeyguardManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val owner = OverlayOwner()

    /** The user is typing in the panel, so it has the keyboard. */
    private val typing = MutableStateFlow(false)

    /** The user opened a long answer to read all of it, so it stays until they close it. */
    private val held = MutableStateFlow(false)

    /** The side of the screen where the character rests. */
    private val atLeft = MutableStateFlow(false)
    private var slide: ValueAnimator? = null

    private val screenOn = MutableStateFlow(true)
    private val screenChange = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screenOn.value = intent.action == Intent.ACTION_SCREEN_ON
        }
    }

    private val markView = MarkView(service)
    private val micView = compose {
        val assistantState by app.assistant.state.collectAsState()
        val types by app.prefs.types.collectAsState()
        val left by atLeft.collectAsState()
        val hearing by app.assistant.overhearing.collectAsState()
        FloatingMic(assistantState, types, hearing, left, onTap = ::onTap, onDrag = ::moveMic, onDrop = ::dropMic)
    }
    private val panelView = compose {
        val typing by typing.collectAsState()
        FloatingPanel(app.assistant, typing, onType = ::setTyping, onHold = { held.value = true }, onClose = ::closePanel)
    }

    private val micLayout = layout(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
        gravity = Gravity.TOP or Gravity.START
        flags = flags or LayoutParams.FLAG_LAYOUT_NO_LIMITS // so that it can go behind the edge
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
            var seen = "" // the last answer, once there was time to read it
            var spoken = false
            combine(app.assistant.state, front, app.prefs.floatingMic, typing, held) { assistant, front, micOn, typing, held ->
                Showing(assistant.view(typing || held), front, micOn, if (assistant.phase == Phase.Idle) assistant.notice?.name ?: assistant.reply else "", assistant.asks)
            }.distinctUntilChanged().collectLatest { (view, front, micOn, answer, asks) ->
                if (view == Look.Working) {
                    seen = ""
                    spoken = false
                    held.value = false
                }
                if (view == Look.Speaking) spoken = true
                when {
                    front == app.packageName -> {
                        seen = answer // it is in the chat there
                        show(panel = false, mic = false)
                    }
                    Guard.isMoneyApp(front) && (view == Look.Rest || view == Look.Staying) -> {
                        app.assistant.leave()
                        show(panel = false, mic = false)
                    }
                    view == Look.Open || view == Look.Speaking -> show(panel = true, mic = false)
                    // Out of the way while it works. The character is there to stop it.
                    view == Look.Working -> {
                        show(panel = false, mic = true)
                        rest(false)
                    }
                    answer.isNotEmpty() && answer != seen -> {
                        show(panel = true, mic = false)
                        delay(if (asks) 20_000 else if (spoken) 2_500 else readingTime(answer))
                        seen = answer
                        dock(view, micOn)
                    }
                    else -> dock(view, micOn)
                }
            }
        }
        scope.launch {
            // A task that ran into the payment app first gets to say why it stopped.
            combine(app.assistant.state, frontApp, app.prefs.payPause) { assistant, front, on -> on && !assistant.busy && Guard.isMoneyApp(front) }
                .first { it }
            service.switchOff(PausedFor.Payment)
        }
        screenOn.value = service.getSystemService(PowerManager::class.java).isInteractive
        ContextCompat.registerReceiver(
            service, screenChange, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) }, ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        scope.launch {
            combine(app.assistant.state, front, app.prefs.onlyInUse, typing, screenOn) { assistant, front, on, typing, screenOn ->
                when {
                    !on || assistant.busy || typing -> null
                    !screenOn -> 0L
                    front == app.packageName -> null
                    else -> UNUSED_MS
                }
            }.distinctUntilChanged().collectLatest { wait ->
                if (wait != null) {
                    delay(wait)
                    service.switchOff(PausedFor.NotInUse)
                }
            }
        }
        scope.launch { screenOn.collect { on -> if (!on) app.assistant.leave() } }
        // Give the keyboard back before the task goes on in the app below.
        scope.launch { app.assistant.state.collect { if (it.phase.working) setTyping(false) } }
        scope.launch {
            state.mark.collect { mark ->
                markView.show(mark)
                toggle(markView, markLayout, mark != null)
                // Keep the panel out of the way of the thing the user has to tap.
                if (mark != null) movePanelAway(mark.bounds)
            }
        }
        scope.launch {
            state.aside.collect { aside ->
                for ((view, layout) in listOf(micView to micLayout, panelView to panelLayout)) {
                    layout.flags = if (aside) layout.flags or LayoutParams.FLAG_NOT_TOUCHABLE else layout.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                    update(view, layout)
                }
            }
        }
        scope.launch { state.panelOnTop.collect { top -> if (top != null) panelAt(if (top) Gravity.TOP else Gravity.BOTTOM) } }
    }

    /** At the edge, half hidden. While it waits for the next step it stays in sight, because then the mic may be on. */
    private fun dock(view: Look, micOn: Boolean) {
        show(panel = false, mic = micOn || view == Look.Staying)
        rest(view != Look.Staying)
    }

    private fun movePanelAway(from: Rect) =
        panelAt(if (from.centerY() > service.resources.displayMetrics.heightPixels * 0.55f) Gravity.TOP else Gravity.BOTTOM)

    private fun panelAt(gravity: Int) {
        if (panelLayout.gravity == gravity) return
        panelLayout.gravity = gravity
        update(panelView, panelLayout)
    }

    fun stop() {
        scope.cancel()
        service.unregisterReceiver(screenChange)
        listOf(markView, micView, panelView).forEach { toggle(it, markLayout, false) }
        owner.destroy()
    }

    private val AssistantState.busy get() = phase != Phase.Idle || card != null || held

    private fun AssistantState.view(open: Boolean) = when {
        open || card != null || phase == Phase.Listening || (held && phase == Phase.Idle) -> Look.Open
        phase == Phase.Speaking -> Look.Speaking
        phase == Phase.Waiting && reply.isNotBlank() -> Look.Open // it says what the user has to do
        phase == Phase.Idle -> if (staying) Look.Staying else Look.Rest
        else -> Look.Working
    }

    private fun onTap() {
        if (keyguard.isKeyguardLocked) return
        // Open the way it was used last. The other way is one tap away in the panel.
        val types = app.prefs.types.value || !app.assistant.canHear
        val now = app.assistant.state.value
        when {
            now.held -> return // it is thinking about what the user just said
            now.phase.working -> {
                app.assistant.interrupt(byVoice = !types)
                if (types) setTyping(true)
            }
            types -> setTyping(true)
            else -> app.assistant.tapMic()
        }
    }

    /** Our panel normally never takes the keyboard from the app below. It has to while the user types in it. */
    private fun setTyping(on: Boolean) {
        if (typing.value == on) return
        if (on) app.assistant.preferTyping()
        panelLayout.flags =
            if (on) panelLayout.flags and LayoutParams.FLAG_NOT_FOCUSABLE.inv() or LayoutParams.FLAG_NOT_TOUCH_MODAL
            else panelLayout.flags or LayoutParams.FLAG_NOT_FOCUSABLE
        // The keyboard would cover the bottom of the screen.
        if (on) panelLayout.gravity = Gravity.TOP
        update(panelView, panelLayout)
        typing.value = on
    }

    private fun closePanel() {
        held.value = false
        setTyping(false)
        app.assistant.stop()
        show(panel = false, mic = app.prefs.floatingMic.value)
    }

    private fun moveMic(dx: Float, dy: Float) {
        slide?.cancel()
        micLayout.x += dx.toInt()
        micLayout.y += dy.toInt()
        update(micView, micLayout)
    }

    /** Let go of it, and it goes to the nearer side. */
    private fun dropMic() {
        atLeft.value = micLayout.x + micSize / 2 < service.resources.displayMetrics.widthPixels / 2
        rest(app.assistant.state.value.run { !phase.working && !staying })
    }

    private val micSize get() = (68 * service.resources.displayMetrics.density).toInt()

    /** With nothing to do, it slips half behind the edge of the screen, so that it covers as little as possible. */
    private fun rest(hidden: Boolean) {
        val metrics = service.resources.displayMetrics
        val out = if (hidden) -(micSize * 0.42f).toInt() else (6 * metrics.density).toInt()
        val to = if (atLeft.value) out else metrics.widthPixels - micSize - out
        micLayout.y = micLayout.y.coerceIn(0, (metrics.heightPixels - micSize).coerceAtLeast(0))
        slide?.cancel()
        if (micLayout.x == to) return
        slide = ValueAnimator.ofInt(micLayout.x, to).apply {
            duration = 260
            addUpdateListener {
                micLayout.x = it.animatedValue as Int
                update(micView, micLayout)
            }
            start()
        }
    }

    private fun show(panel: Boolean, mic: Boolean) {
        if (!panel) setTyping(false)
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

    /** Not isAttachedToWindow: that is still false right after it was added, and the change would be lost. */
    private fun update(view: View, layout: LayoutParams) {
        if (view.parent != null) windows.updateViewLayout(view, layout)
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

/** How long the floating mic stays after the last use. */
private const val UNUSED_MS = 2 * 60_000L

private enum class Look { Rest, Open, Speaking, Working, Staying }

private data class Showing(val view: Look, val front: String, val micOn: Boolean, val answer: String, val asks: Boolean)

/** How long a written answer stays. */
private fun readingTime(text: String) = (2_000L + 45L * text.length).coerceIn(3_000L, 12_000L)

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
