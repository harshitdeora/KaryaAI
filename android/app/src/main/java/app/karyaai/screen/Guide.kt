package app.karyaai.screen

import app.karyaai.net.GuideStep
import app.karyaai.net.KaryaApi
import app.karyaai.net.Outcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Teach mode. Marks the next thing to tap and waits for the user to do it.
 * It never taps anything itself.
 */
class Guide(
    private val service: KaryaService,
    private val api: KaryaApi,
    private val onStep: suspend (GuideStep) -> Unit,
) {
    suspend fun run(goal: String, app: String): Outcome = coroutineScope {
        val taken = mutableListOf<String>()
        if (app.isNotEmpty()) taken += "opened $app"
        var lostInARow = 0
        service.awaitOtherApp()
        try {
            repeat(MAX_STEPS) {
                val screen = service.settledScreen() ?: return@coroutineScope Outcome.failed("could not read the screen")
                if (screen.isPrivate) {
                    return@coroutineScope Outcome("stopped", reason = "this screen asks for private or payment details, so you do not look at it")
                }
                val step = api.guide(goal, app, screen.packageName, screen.title, screen.items.map(Item::forServer), taken, screen.canScroll)
                if (step.status == "done") return@coroutineScope Outcome.done("the user finished the task themselves")

                // The screen may have moved on while we were asking. Never mark something that has gone.
                val now = service.screen()
                if (now?.signature != screen.signature) return@repeat

                val item = step.element?.let { id -> screen.items.firstOrNull { it.id == id } }
                if (step.status == "lost" && ++lostInARow > 2) {
                    return@coroutineScope Outcome.failed("you could not find the next step on this phone")
                }
                if (step.status != "lost") lostInARow = 0

                val voice = launch { onStep(step) }
                waitForUser(screen, item, scroll = step.status == "scroll")?.let { taken += it }
                voice.cancel()
            }
            Outcome.failed("it took too many steps")
        } finally {
            service.overlayState?.clear()
        }
    }

    /** Keep the mark on the item until the screen changes. Returns what the user did, or null if the screen changed by itself. */
    private suspend fun waitForUser(before: Screen, item: Item?, scroll: Boolean): String? = coroutineScope {
        service.lastTapped = null
        service.didScroll = false
        var after = before
        val mark = markJob(this, item, scroll)
        try {
            while (true) {
                delay(150)
                val now = service.screen()
                val sliderMoved = item?.kind == "slider" && service.lastTapped != null
                if (now == null) continue
                after = now
                if (now.signature != before.signature || now.isPrivate || sliderMoved) break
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
            else -> "went to another screen"
        }
    }

    private fun markJob(scope: CoroutineScope, item: Item?, scroll: Boolean): Job = scope.launch {
        if (scroll) service.overlayState?.swipeHint()
        while (item != null) {
            // Follow the item if the list moves under it.
            if (item.node.refresh() && item.node.isVisibleToUser) service.overlayState?.mark(item.bounds) else service.overlayState?.clear()
            delay(120)
        }
    }

    private companion object {
        const val MAX_STEPS = 25
    }
}
