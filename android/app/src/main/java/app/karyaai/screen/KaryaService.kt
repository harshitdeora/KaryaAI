package app.karyaai.screen

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import app.karyaai.KaryaApp
import app.karyaai.PausedFor
import app.karyaai.phone.PausedNotice
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull

/** Reads the screen, and shows the floating mic and the pen mark over other apps. */
class KaryaService : AccessibilityService() {
    private var overlay: Overlay? = null

    /** Label of the last thing the user tapped, so the guide knows which steps are finished. */
    @Volatile var lastTapped: String? = null

    /** Whether anything has scrolled since the guide last reset this. */
    @Volatile var didScroll = false

    @Volatile private var lastChange = 0L

    override fun onServiceConnected() {
        overlay?.stop() // Android may connect the same service twice
        overlay = Overlay(this, application as KaryaApp).also { it.start() }
        _running.value = this
        (application as KaryaApp).let {
            it.prefs.setPausedFor(null)
            PausedNotice.clear(it)
        }
        refreshFront()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.packageName == packageName) {
            // Our own screens and overlay. Only note when we come to the front.
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) refreshFront()
            return
        }
        lastChange = System.currentTimeMillis()
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED ->
                lastTapped = event.text.firstOrNull { !it.isNullOrBlank() }?.toString() ?: event.contentDescription?.toString()
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> didScroll = true
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_WINDOWS_CHANGED -> refreshFront()
        }
    }

    override fun onInterrupt() = Unit

    /**
     * Give the access up completely, when the user is done with us or is about to pay. Payment apps refuse to work
     * beside an app that can see and tap the screen, and they are right to. Android lets only the user turn it on again.
     */
    fun switchOff(why: PausedFor) {
        val app = application as KaryaApp
        app.prefs.setPausedFor(why)
        if (why == PausedFor.Payment) PausedNotice.show(app)
        disableSelf()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        shutDown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutDown()
        super.onDestroy()
    }

    /** Safe to call twice. Android does not promise which of its callbacks will come. */
    private fun shutDown() {
        val old = overlay ?: return
        overlay = null
        old.stop()
        if (_running.value === this) {
            _running.value = null
            (application as KaryaApp).assistant.stop()
        }
    }

    private fun refreshFront() {
        val window = appWindow() ?: return
        // A window we may not read is still not ours, so the panel has to show over it.
        overlay?.frontApp?.value = window.root?.packageName?.toString().orEmpty()
    }

    /**
     * After Android has killed or updated us, the switch can still say "on" while nothing reaches us any more.
     * Then there are no windows at all, not even the status bar.
     */
    suspend fun works(): Boolean {
        repeat(5) {
            if (windows.isNotEmpty()) return true
            delay(200)
        }
        return false
    }

    /** Something is in front that Android does not let us read, such as a permission box on newer phones. */
    val isScreenHidden: Boolean get() = appWindow()?.let { it.root == null } == true

    /** The app the user is looking at, ignoring the keyboard, the status bar and our own overlay. */
    fun appRoot(): AccessibilityNodeInfo? = appWindow()?.root

    private fun appWindow(): AccessibilityWindowInfo? {
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        return apps.firstOrNull { it.isActive } ?: apps.firstOrNull { it.isFocused } ?: apps.firstOrNull()
    }

    /** We are about to press something, so what follows is a change worth waiting for. */
    fun expectChange() {
        lastChange = System.currentTimeMillis()
    }

    /** Another app is about to open. Wait until it has replaced ours, so that we never read our own screen. */
    suspend fun awaitOtherApp() {
        lastChange = System.currentTimeMillis()
        withTimeoutOrNull(4000) {
            while (appRoot()?.packageName.let { it == null || it == packageName }) delay(80)
        }
    }

    /** Read the screen once it has stopped changing. Null if there is nothing to read. */
    suspend fun settledScreen(quietMs: Long = 350, timeoutMs: Long = 3000): Screen? {
        val initial = withTimeoutOrNull(timeoutMs) {
            var found = screen()
            while (found == null) {
                delay(100)
                found = screen()
            }
            found
        } ?: return null
        return awaitStableTree(initial, { screen() }, { it.settleSignature }, { delay(quietMs) })
    }

    fun screen(): Screen? {
        val window = appWindow() ?: return null
        val metrics = resources.displayMetrics
        val display = Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        return window.root?.let { ScreenReader.read(it, window.title?.toString().orEmpty().take(100), display) }
    }

    val overlayState: OverlayState? get() = overlay?.state

    companion object {
        private val _running = MutableStateFlow<KaryaService?>(null)

        /** The live service, or null while the user has it switched off. */
        val running: StateFlow<KaryaService?> = _running

        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            val me = ComponentName(context, KaryaService::class.java)
            return enabled.orEmpty().split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}

/** Compare fresh captures, bounded so screens that keep animating cannot block a task forever. */
internal suspend fun <T, K> awaitStableTree(
    initial: T, capture: () -> T?, signature: (T) -> K, pause: suspend () -> Unit, cycles: Int = 3,
): T {
    var last = initial
    var previousWasCaptured = true
    repeat(cycles) {
        pause()
        val current = capture()
        if (current == null) {
            previousWasCaptured = false
            return@repeat
        }
        if (previousWasCaptured && signature(current) == signature(last)) return current
        last = current
        previousWasCaptured = true
    }
    return last
}
