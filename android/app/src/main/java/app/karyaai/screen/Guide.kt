package app.karyaai.screen

import android.os.SystemClock
import app.karyaai.net.GuideStep
import app.karyaai.net.KaryaApi
import app.karyaai.net.Outcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A task that starts on the screen the user is looking at, so nothing is opened first. */
const val HERE = "@here"

/**
 * Teach mode. Marks the next thing to tap and waits for the user to do it.
 * It scrolls to find that thing, but never taps anything itself.
 */
class Guide(
    private val service: KaryaService,
    private val api: KaryaApi,
    private val onThink: () -> Unit,
    private val paused: () -> Boolean,
    private val warn: suspend (String) -> Boolean,
    private val onStep: suspend (GuideStep) -> Unit,
) {
    suspend fun run(goal: String, app: String): Outcome = coroutineScope {
        val taken = mutableListOf<String>()
        if (app == HERE) taken += "had the right screen open already" else if (app.isNotEmpty()) taken += "opened $app"
        var lostInARow = 0
        val loops = LoopDetector()
        service.awaitOtherApp()
        try {
            repeat(TASK_STEP_BUDGET) {
                val screen = service.settledScreen() ?: return@coroutineScope Outcome.failed("could not read the screen")
                if (screen.isPrivate) {
                    return@coroutineScope Outcome("stopped", reason = "this screen asks for private or payment details, so you do not look at it")
                }
                if (loops.observe(screen.contentSignature)) return@coroutineScope Outcome.failed("the same screen kept appearing, so the lesson was stopped")
                onThink()
                service.lastTapped = null
                val step = api.guide(
                    goal, if (app == HERE) "" else app, screen.packageName, screen.title, screen.items.filter { it.kind != HELD }.map(Item::forServer), taken.takeLast(40), screen.moreBelow, screen.canScrollUp,
                )
                if (step.status == "done") return@coroutineScope Outcome.done(step.detail)
                if (step.status == "stop") return@coroutineScope Outcome("stopped", reason = step.detail)

                // The screen may have moved on while we were asking. Never mark something that has gone.
                val now = service.screen()
                if (now?.signature != screen.signature) {
                    service.lastTapped?.let { taken += "tapped ${it.take(100)}" }
                    return@repeat
                }

                val item = step.element?.let { id -> screen.items.firstOrNull { it.id == id } }
                if (step.status == "lost" && ++lostInARow > 2) {
                    return@coroutineScope Outcome.failed("you could not find the next step on this phone")
                }
                if (step.status != "lost") lostInARow = 0
                if (step.status.startsWith("scroll")) {
                    taken += scroll(now, down = step.status == "scroll")
                    return@repeat
                }

                val risk = item?.let { warning(it.name) }
                if (risk != null) {
                    if (!warn(risk)) return@coroutineScope Outcome("stopped", reason = "the user chose not to continue with a risky step")
                    val current = service.screen()
                    if (current == null || current.isPrivate || current.signature != screen.signature) return@repeat
                }
                val voice = launch { onStep(step) }
                waitForUser(screen, item, step.status)?.let { taken += it }
                voice.cancel()
            }
            Outcome.failed("it took too many steps")
        } finally {
            service.overlayState?.clear()
        }
    }

    /** Looking further down a page changes nothing, so the user need not do it. If it does not move, the server sees the same screen and looks elsewhere. */
    private fun scroll(screen: Screen, down: Boolean): String {
        service.expectChange()
        val moved = screen.scroller(down)?.let { (list, way) -> list.performAction(way) } == true
        return "scrolled ${if (down) "down" else "up"}" + if (moved) "" else ", but the page did not move"
    }

    /** Keep the mark on the item until the screen changes. Returns what the user did, or null if the screen changed by itself. */
    private suspend fun waitForUser(before: Screen, item: Item?, status: String): String? = coroutineScope {
        service.lastTapped = null
        service.didScroll = false
        var after = before
        var tappedAt = 0L
        val mark = markJob(this, item)
        try {
            while (true) {
                delay(150)
                if (paused()) continue
                val now = service.screen()
                val sliderMoved = item?.kind == "slider" && service.lastTapped != null
                if (now == null) continue
                after = now
                // Not every page shows that a tap did something. Look again anyway, instead of waiting for ever.
                if (service.lastTapped != null && tappedAt == 0L) tappedAt = SystemClock.uptimeMillis()
                val nothingShown = tappedAt != 0L && SystemClock.uptimeMillis() - tappedAt > 1500
                if (now.signature != before.signature || now.isPrivate || sliderMoved || nothingShown) break
            }
        } finally {
            mark.cancel()
            service.overlayState?.clear()
        }
        if (service.lastTapped == null) delay(200) // Android reports taps and scrolls a moment late.
        val tapped = service.lastTapped?.take(100)
        val sameScreen = after.packageName == before.packageName && mostlySame(before.labels, after.labels)
        val itemChanged = item != null && after.items.none { it.label == item.label && it.on == item.on }
        when {
            tapped != null -> "tapped $tapped"
            // Scrolling past the marked item is not tapping it. Saying so would mislead the next step.
            sameScreen && service.didScroll -> "scrolled"
            sameScreen && !itemChanged -> null
            // Some apps do not report taps.
            item != null -> "tapped ${item.label.lineSequence().first()}"
            status == "back" -> "went back"
            else -> "went to another screen"
        }
    }

    private fun markJob(scope: CoroutineScope, item: Item?): Job = scope.launch {
        while (item != null) {
            // Follow the item if the list moves under it.
            if (item.node.refresh() && item.node.isVisibleToUser) service.overlayState?.mark(item.bounds) else service.overlayState?.clear()
            delay(120)
        }
    }

    private fun warning(label: String): String? {
        val text = label.lowercase()
        return when {
            Regex("\\b(delete|erase|remove all|factory reset|reset phone)\\b|मिटा|डिलीट").containsMatchIn(text) -> "delete"
            Regex("\\b(install|install unknown apps|unknown sources)\\b|\\.apk\\b|इंस्टॉल").containsMatchIn(text) -> "install"
            Regex("\\b(disable protection|turn off protection|disable security)\\b").containsMatchIn(text) -> "security"
            else -> null
        }
    }

}
