package app.karyaai.screen

import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import app.karyaai.net.ActStep
import app.karyaai.net.KaryaApi
import app.karyaai.net.Outcome
import app.karyaai.net.ScreenElement
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** What the user said or pressed when a task stopped to ask. [yes] is null unless it was a clear yes or no. */
data class Answer(val words: String, val yes: Boolean? = null)

/**
 * Do mode on other apps' screens. Reads the whole screen, takes one step, looks at what changed, and repeats.
 * The server decides each step. This class makes sure the step still fits what is on the screen.
 */
class Operator(
    private val service: KaryaService,
    private val api: KaryaApi,
    /** Opens an app by name, or the home screen if the name is empty. */
    private val open: suspend (String) -> Outcome,
    /** Shows the step that is about to happen. */
    private val onStep: (String) -> Unit,
    /** Puts a question to the user. Null if they never answered. */
    private val ask: suspend (ActStep) -> Answer?,
    /** Android wants the user's own decision. Tell them, and return a function that takes the message away. */
    private val onPermission: (String) -> (() -> Unit),
) {
    private val taken = mutableListOf<String>()
    private val seen = LinkedHashSet<String>()

    /** What we typed ourselves, by box. Anything else in a text box stays on the phone. */
    private val typed = mutableMapOf<String, String>()

    suspend fun run(goal: String, start: String?): Outcome {
        start?.let { taken += it }
        service.awaitOtherApp()
        var withoutChange = 0
        val scrollVisits = mutableMapOf<Pair<Int, String>, Int>()
        try {
            repeat(MAX_STEPS) {
                val screen = service.settledScreen()
                if (screen == null) {
                    if (!service.isScreenHidden) return Outcome.failed("could not read the screen")
                    if (!waitForUser(asked = "", top = true) { service.screen() != null }) return stopped("Android asked something only the user can answer, and they did not")
                    return@repeat
                }
                if (screen.isPrivate) return stopped("this screen is for payment or private details, so you do not look at it and the user must do this part")
                if (screen.packageName == service.packageName) {
                    // The other app may only be slow to open, for example after a permission box.
                    service.awaitOtherApp()
                    if (service.appRoot()?.packageName != service.packageName) return@repeat
                    if (taken.lastOrNull() != "went back") return stopped("the user came back to KaryaAI before the task was finished")
                    // Our own Back went one page too far.
                    taken[taken.lastIndex] = "went back too far, out of the app, and is now on the home screen"
                    open("")
                    service.awaitOtherApp()
                    return@repeat
                }
                if (screen.asksPermission) {
                    val asked = screen.fullLabels.firstOrNull { it.length > 12 }.orEmpty().replace('\n', ' ')
                    val low = (screen.items.lastOrNull()?.bounds?.centerY() ?: 0) > service.resources.displayMetrics.heightPixels * 0.55f
                    val answered = waitForUser(asked, top = low) { service.screen().let { it != null && it.fullSignature != screen.fullSignature } }
                    if (!answered) return stopped("Android asked for a permission and the user did not answer")
                    return@repeat
                }

                val step = api.act(
                    goal, screen.packageName, screen.title, screen.lines(typed).take(MAX_LINES), taken.takeLast(40),
                    (seen - screen.fullLabels.toSet()).toList().takeLast(60), screen.canScrollDown, screen.canScrollUp,
                )
                when (step.status) {
                    "done" -> return Outcome.done(step.detail)
                    "unsure" -> return Outcome("unsure", detail = step.detail)
                    "stop" -> return stopped(step.detail)
                    "ask" -> {
                        val answer = ask(step) ?: return Outcome("cancelled", reason = "you asked \"${step.say}\" but got no answer, so you did not go on")
                        taken += "asked the user \"${step.say}\", they answered \"${answer.words}\""
                        return@repeat
                    }
                }

                val item = step.item?.let { id -> screen.items.firstOrNull { it.id == id } ?: return@repeat }
                // The last word on money is here on the phone.
                if (item != null && step.status == "tap" && Guard.isPayButton(item.fullLabel)) {
                    return stopped("the next step is a payment, which the user must do themselves")
                }
                if (step.confirm) {
                    // The mark shows exactly what the yes is for.
                    item?.let { service.overlayState?.mark(it.bounds) }
                    val answer = ask(step) ?: return Outcome("cancelled", reason = "you asked \"${step.say}\" but got no answer, so you did not do it")
                    service.overlayState?.clear()
                    if (answer.yes == false) return Outcome("cancelled")
                    if (answer.yes != true) {
                        taken += "asked the user \"${step.say}\", they did not agree and said \"${answer.words}\""
                        return@repeat
                    }
                }

                // The screen may have moved on while we were deciding. Never act on something that has gone.
                val now = service.screen()
                if (now == null || now.isPrivate || !stillFits(screen, now, item, step.confirm)) return@repeat

                if (step.status.startsWith("scroll")) {
                    val visit = screen.fullSignature to step.status
                    scrollVisits[visit] = (scrollVisits[visit] ?: 0) + 1
                    if (scrollVisits.getValue(visit) > 2) return Outcome.failed("you kept returning to the same screen, so the task is not finished; offer to show the user how instead")
                } else {
                    scrollVisits.clear()
                }
                val what = describe(step, item)
                onStep(what)
                if (item != null) {
                    service.overlayState?.mark(item.bounds)
                    delay(350) // long enough to see what is being pressed
                    service.overlayState?.clear()
                }
                service.expectChange()
                val problem = perform(step, item, now)
                val after = if (problem == null) waitForChange(now) else now
                val changed = after == null || after.fullSignature != now.fullSignature
                val scrolled = step.status.startsWith("scroll")
                if (scrolled) seen += screen.fullLabels.map { it.replace('\n', ' ').take(100) } else if (changed) seen.clear()
                taken += when {
                    problem != null -> "$what: $problem"
                    // A text box may not show us its words, so silence there is not failure.
                    !changed && step.status != "type" -> "$what, but nothing on the screen changed"
                    else -> what + switched(item, after)
                }
                withoutChange = if (problem == null && (changed || step.status == "type")) 0 else withoutChange + 1
                if (withoutChange >= MAX_STUCK) return Outcome.failed("the phone did not respond to the last steps, so the task is not finished; offer to show the user how instead")
            }
            return Outcome.failed("it took too many steps, so the task is not finished")
        } finally {
            service.overlayState?.clear()
        }
    }

    private fun stopped(reason: String) = Outcome("stopped", reason = reason)

    private fun stillFits(before: Screen, now: Screen, item: Item?, agreed: Boolean): Boolean {
        if (before.packageName != now.packageName || before.title != now.title) return false
        if (item == null) return true
        if (!item.node.refresh() || !item.node.isVisibleToUser) return false
        // Lists reuse their rows, so the same view can now stand for someone else.
        val same = now.items.firstOrNull { it.bounds == item.bounds && it.kind == item.kind } ?: return false
        if (same.fullLabel != item.fullLabel || same.on != item.on) return false
        // A yes was for this message to this person. If a box was edited meanwhile, ask again.
        return !agreed || fields(before) == fields(now)
    }

    private fun fields(screen: Screen) = screen.items.filter { it.kind == "field" }.map { it.label to it.words }

    /** ", which turned it on", so that the task's own work is not mistaken for how the phone already was. */
    private fun switched(item: Item?, after: Screen?): String {
        if (item?.kind != "switch" || item.on == null) return ""
        val on = after?.items?.firstOrNull { it.kind == "switch" && it.name == item.name }?.on ?: return ""
        return if (on == item.on) "" else ", which turned it ${if (on) "on" else "off"}"
    }

    private suspend fun perform(step: ActStep, item: Item?, screen: Screen): String? {
        val ok = when (step.status) {
            "tap" -> press(item!!.node)
            "type" -> return type(item!!, step.text, step.enter)
            "slide" -> {
                if (ScreenReader.position(item!!.node) == step.percent) return "it is already there"
                slide(item.node, step.percent)
            }
            "scroll_down" -> screen.scroller(down = true)?.let { it.first.performAction(it.second) } == true
            "scroll_up" -> screen.scroller(down = false)?.let { it.first.performAction(it.second) } == true
            "back" -> service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            "open" -> {
                val opened = open(step.text)
                if (opened.status == "error") return opened.reason
                service.awaitOtherApp()
                true
            }
            else -> return "this version of the app cannot do that"
        }
        return if (ok) null else "it did not work"
    }

    /** Some rows show a switch that does not take the tap itself. The row around it does. */
    private fun press(node: AccessibilityNodeInfo): Boolean {
        var at: AccessibilityNodeInfo? = node
        repeat(4) {
            val n = at ?: return false
            if (n.isClickable) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            at = n.parent
        }
        return false
    }

    private suspend fun type(item: Item, text: String, enter: Boolean): String? {
        val node = item.node
        if (!node.isFocused) {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            delay(300)
        }
        val words = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, words)) return "this box does not accept typing"
        typed[item.label] = text
        if (!enter) return null
        delay(300)
        if (Build.VERSION.SDK_INT < 30) return "typed, but this phone does not let you press Enter; use a button or a result on the screen"
        node.refresh()
        val pressed = node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        return if (pressed) null else "typed, but Enter did not work; use a button or a result on the screen"
    }

    private fun slide(node: AccessibilityNodeInfo, percent: Int): Boolean {
        val range = node.rangeInfo ?: return false
        val value = range.min + (range.max - range.min) * percent / 100f
        val to = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value) }
        return node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, to)
    }

    private fun describe(step: ActStep, item: Item?): String = when (step.status) {
        "tap" -> "tapped ${item?.name}"
        "type" -> "typed '${step.text}' into ${item?.name}" + if (step.enter) " and pressed Enter" else ""
        "slide" -> "set ${item?.name} to ${step.percent}%"
        "scroll_down" -> "scrolled down"
        "scroll_up" -> "scrolled up"
        "back" -> "went back"
        else -> "opened ${step.text}"
    }.take(380)

    /** Slow pages need a moment. Returns the last thing seen, changed or not. */
    private suspend fun waitForChange(before: Screen): Screen? {
        var now = service.settledScreen()
        withTimeoutOrNull(1500) {
            while (now != null && now?.fullSignature == before.fullSignature) {
                delay(150)
                now = service.screen()
            }
        }
        return now
    }

    /** Permissions are the user's to give. Tell them, and wait for them to press the button themselves. */
    private suspend fun waitForUser(asked: String, top: Boolean, answered: () -> Boolean): Boolean {
        service.overlayState?.keepPanel(top)
        val done = onPermission(asked)
        try {
            val ok = withTimeoutOrNull(120_000) { while (!answered()) delay(250) } != null
            if (ok) taken += "Android asked for a decision ${if (asked.isEmpty()) "" else "(\"${asked.take(200)}\") "}and the user answered it themselves"
            return ok
        } finally {
            done()
        }
    }

    private companion object {
        const val MAX_STEPS = 30
        const val MAX_STUCK = 4
        const val MAX_LINES = 220
    }
}

/** One line of the screen for the server: everything readable, but nothing the user typed. */
internal fun Screen.lines(typed: Map<String, String>): List<ScreenElement> = parts.map { part ->
    val item = part.item ?: return@map ScreenElement(-1, Guard.mask(part.text).take(MAX_LABEL), "text")
    val label = if (item.kind == "field") {
        val inside = when {
            item.words.isEmpty() -> "empty"
            typed[item.label]?.trim() == item.words.trim() -> item.words.trim()
            else -> "has text"
        }
        "${item.label.take(80)}\n$inside"
    } else if (item.kind == "slider") {
        "${item.fullLabel}\n${item.words}"
    } else {
        item.fullLabel
    }
    ScreenElement(item.id, Guard.mask(label).take(MAX_LABEL), item.kind, item.on)
}

private const val MAX_LABEL = 300
