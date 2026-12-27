package app.karyaai.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import app.karyaai.net.ActStep
import app.karyaai.net.KaryaApi
import app.karyaai.net.Outcome
import app.karyaai.net.ScreenElement
import app.karyaai.net.TaskStep
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the user said or pressed when a task stopped to ask. [yes] is null unless it was a clear yes or no. */
data class Answer(val words: String, val yes: Boolean? = null)

/** A task that starts on the screen the user is looking at, so nothing is opened first. */
const val HERE = "@here"

/**
 * Do mode on other apps' screens. Reads the whole screen, takes one step, looks at what changed, and repeats.
 * The server decides each step. This class makes sure the step still fits what is on the screen.
 */
class Operator(
    private val service: KaryaService,
    private val api: KaryaApi,
    /** Waits while the user is interrupting. */
    private val hold: suspend () -> Unit,
    /** Opens an app by name, or the home screen if the name is empty. */
    private val open: suspend (String) -> Outcome,
    /** Shows the step that is about to happen. */
    private val onStep: (ActStep, String) -> Unit,
    /** Puts a question to the user. Null if they never answered. */
    private val ask: suspend (ActStep) -> Answer?,
    /** The question before a tap is tried a second time. */
    private val again: (String) -> String,
    /** Android wants the user's own decision. Tell them, and return a function that takes the message away. */
    private val onPermission: (String) -> (() -> Unit),
) {
    private val taken = mutableListOf<String>()
    private val seen = LinkedHashSet<String>()
    private val history = mutableListOf<TaskStep>()
    private val answeredQuestions = mutableSetOf<Pair<Int, String>>()

    /** What we typed ourselves, by box. Anything else in a text box stays on the phone. */
    private val typed = mutableSetOf<Typed>()

    suspend fun run(goal: String, start: String?): Outcome {
        start?.let { taken += it }
        service.awaitOtherApp()
        var withoutChange = 0
        // A menu from a long press does not say what it belongs to, so the steps have to.
        var menuOf: String? = null
        // A step that seemed to do nothing. A slow page may only show it by the time we look again.
        var doubted: Pair<Screen, String>? = null
        val loops = LoopDetector()
        try {
            repeat(TASK_STEP_BUDGET) {
                hold()
                val screen = service.settledScreen()
                if (screen == null) {
                    if (!service.isScreenHidden) return Outcome.failed("could not read the screen")
                    if (!waitForUser(asked = "", top = true) { service.screen() != null }) return stopped("Android asked something only the user can answer, and they did not")
                    return@repeat
                }
                if (screen.isPrivate) return stopped("this screen is for payment or private details, so you do not look at it and the user must do this part")
                doubted?.let { (before, what) ->
                    if (screen.contentSignature != before.contentSignature || screen.title != before.title || screen.packageName != before.packageName) {
                        taken[taken.lastIndex] = what
                        history[history.lastIndex] = history.last().copy(outcome = "changed", afterSig = screen.fullSignature.toString())
                        withoutChange = 0
                    }
                }
                doubted = null
                if (loops.observe(screen.contentSignature)) return Outcome.failed("the same screen kept appearing, so the task was stopped")
                if (screen.packageName == service.packageName) {
                    val ourName = service.applicationInfo.loadLabel(service.packageManager).toString()
                    if (taken.lastOrNull() in setOf("tapped $ourName", "opened $ourName")) return Outcome.done("$ourName is open now")
                    // The other app may only be slow to open, for example after a permission box.
                    service.awaitOtherApp()
                    if (service.appRoot()?.packageName != service.packageName) return@repeat
                    if (taken.lastOrNull() != "went back") return stopped("the task is not finished, because KaryaAI was opened again while you were still working in the other app")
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
                    goal, screen.packageName, screen.title, budgetScreen(screen.lines(typed)), taken.takeLast(40).map { it.take(400) }, // the server takes no more
                    (seen - screen.fullLabels.toSet()).toList().takeLast(60), history.takeLast(5), screen.fullSignature.toString(),
                    screen.canScrollDown, screen.canScrollUp,
                )
                hold()
                when (step.status) {
                    "done" -> return Outcome.done(step.detail)
                    "shown" -> return Outcome.shown(step.detail)
                    "unsure" -> return Outcome("unsure", detail = step.detail)
                    "stop" -> return stopped(step.detail)
                    "ask" -> {
                        val question = screen.fullSignature to step.say.trim().lowercase()
                        if (!answeredQuestions.add(question)) return stopped("the same question was repeated without progress, so the task was stopped")
                        val answer = ask(step) ?: return Outcome("cancelled", reason = "you asked \"${step.say}\" but got no answer, so you did not go on")
                        taken += "asked the user \"${step.say}\", they answered \"${answer.words}\""
                        loops.progressed() // the screen is the same, but we now know more
                        return@repeat
                    }
                }

                val item = step.item?.let { id -> screen.items.firstOrNull { it.id == id } ?: return@repeat }
                val onto = step.onto?.let { id -> screen.items.firstOrNull { it.id == id } ?: return@repeat }
                // The last word on money is here on the phone.
                if (item != null && step.status in PRESSES && Guard.isPayButton(item.fullLabel)) {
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

                // Without the question, "tapped Delete" does not say what was deleted, and the user was told that it had never been there.
                val inMenu = menuOf?.takeIf { step.status == "tap" }?.let { " in the menu of ${it.take(80)}" }.orEmpty()
                val what = (describe(step, item, onto).take(if (step.confirm) 200 else 300) + inMenu) + if (step.confirm) ", which the user agreed to: \"${step.say.take(150)}\"" else ""
                onStep(step, item?.name.orEmpty())
                if (item != null) {
                    service.overlayState?.mark(item.bounds)
                    delay(350) // long enough to see what is being pressed
                    service.overlayState?.clear()
                }
                hold()
                // The screen can change while the mark is shown. Check again immediately before acting.
                val beforeAct = service.screen()
                if (beforeAct == null || beforeAct.isPrivate || !stillFits(screen, beforeAct, item, step.confirm)) return@repeat
                service.expectChange()
                val act = suspend { perform(step, item, onto, beforeAct) }
                var problem = service.overlayState?.outOfTheWay(act) ?: act()
                var after = if (problem == null || problem == NO_EFFECT) waitForChange(beforeAct, if (step.status == "tap") 2000 else 1500) else service.screen()
                // Nothing to read any more means that something else has come up, not that nothing happened.
                var changed = if (after == null) problem == null else after.fullSignature != beforeAct.fullSignature
                // Some controls say no and still do it, such as the pictures for light and dark mode, and the brightness slider of some phones.
                if (changed && problem == NO_EFFECT) problem = null
                if (!changed && after != null && item != null && !isSystemPackage(beforeAct.packageName) && !isSystemDialogPackage(beforeAct.packageName) && mayOfferGesture(step.status, step.confirm, beforeAct.asksPermission, beforeAct.isPrivate, item.fullLabel)) {
                    // A click may have succeeded without a visible change. Never silently repeat it.
                    val answer = ask(step.copy(status = "ask", say = again(item.name), confirm = true, speech = null))
                    if (answer?.yes == true) {
                        val fresh = service.screen()
                        if (fresh != null && !fresh.isPrivate && !fresh.asksPermission && !isSystemPackage(fresh.packageName) && !isSystemDialogPackage(fresh.packageName) && stillFits(beforeAct, fresh, item, true)) {
                            val sent = gestureTap(item)
                            after = if (sent) waitForChange(fresh) else fresh
                            changed = after != null && after.fullSignature != fresh.fullSignature
                            problem = if (sent && changed) null else "gesture retry did not produce a visible change"
                        } else problem = "the screen changed before the gesture retry"
                    } else {
                        return Outcome("cancelled", reason = "the user did not approve a gesture retry")
                    }
                }
                val scrolled = step.status.startsWith("scroll")
                if (scrolled) seen += screen.fullLabels.map { it.replace('\n', ' ').take(100) } else if (changed) seen.clear()
                taken += when {
                    problem != null -> "$what: $problem"
                    // A text box may not show us its words, so silence there is not failure.
                    !changed && step.status != "type" -> "$what, but nothing on the screen changed"
                    step.status == "hold" -> what + opened(beforeAct, after)
                    step.status == "back" && after != null && after.packageName != beforeAct.packageName && after.packageName != service.packageName -> "$what, which left the app"
                    else -> what + switched(item, after)
                }
                val outcome = when {
                    problem != null -> "failed"
                    !changed && step.status != "type" -> "unchanged"
                    else -> "changed"
                }
                menuOf = item?.name?.takeIf { step.status == "hold" && changed }
                history += TaskStep(history.size + 1, beforeAct.fullSignature.toString(), step.status, step.item, outcome, after?.fullSignature?.toString().orEmpty())
                if (step.status == "type" && problem == null && item != null && item.words != step.text) loops.progressed()
                if (outcome == "unchanged" || problem == NO_EFFECT) doubted = beforeAct to what
                withoutChange = if (problem == null && (changed || step.status == "type")) 0 else withoutChange + 1
                if (withoutChange >= MAX_STUCK) return Outcome.failed("the phone did not respond to the last steps, so the task is not finished; offer to explain it instead")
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

    /** ", which opened: Pin, Delete". */
    private fun opened(before: Screen, after: Screen?): String {
        val new = after?.items.orEmpty().map { it.name } - before.items.map { it.name }.toSet()
        return if (new.isEmpty()) "" else new.distinct().take(6).joinToString(prefix = ", which opened: ") { it.take(40) }
    }

    /** ", which turned it on", so that the task's own work is not mistaken for how the phone already was. */
    private suspend fun switched(item: Item?, after: Screen?): String {
        if (item?.kind != "switch" || item.on == null) return ""
        fun state(screen: Screen?) = screen?.items?.firstOrNull { it.kind == "switch" && it.name == item.name }?.on
        // Bluetooth takes a moment to go off, and until then its switch shows the old state.
        val on = withTimeoutOrNull(1500) {
            var now = state(after)
            while (now == item.on) {
                delay(150)
                now = state(service.screen())
            }
            now
        } ?: return ""
        return ", which turned it ${if (on) "on" else "off"}"
    }

    private suspend fun perform(step: ActStep, item: Item?, onto: Item?, screen: Screen): String? {
        val ok = when (step.status) {
            "tap" -> withContext(Dispatchers.Default) { press(item!!.node) }
            "hold" -> hold(item!!)
            "drag" -> onto != null && onto.node.refresh() && onto.node.isVisibleToUser && drag(item!!, onto)
            "swipe_left", "swipe_right" -> swipe(item, left = step.status == "swipe_left")
            "type" -> return type(item!!, screen, step.text, step.enter)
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
        return if (ok) null else NO_EFFECT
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

    /** Holding opens a menu or selects. Ask the app for it, and use a finger only if the app does not offer it. */
    private suspend fun hold(item: Item): Boolean {
        var at: AccessibilityNodeInfo? = item.node
        repeat(4) {
            val n = at ?: return@repeat
            if (n.isLongClickable) return n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
            at = n.parent
        }
        val (x, y) = middle(item) ?: return false
        return finger(GestureDescription.StrokeDescription(line(x, y, x, y), 0, HOLD_MS)) != null
    }

    /** Sideways, in the row of [item], or across the middle of the page, away from our own panel. */
    private suspend fun swipe(item: Item?, left: Boolean): Boolean {
        val metrics = service.resources.displayMetrics
        val y = item?.let { middle(it)?.second ?: return false } ?: (metrics.heightPixels * 0.4f)
        // Not from the very edge, where Android takes a swipe for "back".
        val far = metrics.widthPixels * 0.82f
        val near = metrics.widthPixels * 0.18f
        val path = if (left) line(far, y, near, y) else line(near, y, far, y)
        return finger(GestureDescription.StrokeDescription(path, 0, 250)) != null
    }

    private suspend fun drag(item: Item, onto: Item): Boolean {
        val (x, y) = middle(item) ?: return false
        val (toX, centre) = middle(onto) ?: return false
        // On a home screen the name is below the icon, and everything shrinks a little once something is picked up. The
        // icon itself is then a bit above the middle. In a list this is still the same row.
        val toY = centre - onto.bounds.height() * 0.15f
        // The finger stays down through all the parts. It holds with a movement too small to matter, because Android ends a
        // part that does not move at once.
        val grip = finger(GestureDescription.StrokeDescription(line(x, y, x + 1, y), 0, HOLD_MS, true)) ?: return false
        val there = finger(grip.continueStroke(line(x + 1, y, toX, toY), 0, 700, true)) ?: return false
        return finger(there.continueStroke(line(toX, toY, toX + 1, toY), 0, 400, false)) != null
    }

    private fun line(x: Float, y: Float, toX: Float, toY: Float) = Path().apply {
        moveTo(x, y)
        if (x != toX || y != toY) lineTo(toX, toY)
    }

    /** The middle of an item, if it is on the screen. */
    private fun middle(item: Item): Pair<Float, Float>? {
        val bounds = item.bounds
        val metrics = service.resources.displayMetrics
        val inside = !bounds.isEmpty && bounds.centerX() in 0 until metrics.widthPixels && bounds.centerY() in 0 until metrics.heightPixels
        return if (inside) bounds.exactCenterX() to bounds.exactCenterY() else null
    }

    /** Move a finger on the screen. Returns the stroke if Android carried it out. */
    private suspend fun finger(stroke: GestureDescription.StrokeDescription): GestureDescription.StrokeDescription? {
        val result = CompletableDeferred<Boolean>()
        val sent = service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) { result.complete(true) }
            override fun onCancelled(gestureDescription: GestureDescription) { result.complete(false) }
        }, null)
        return stroke.takeIf { sent && withTimeoutOrNull(3000) { result.await() } == true }
    }

    /** Fail closed for system apps and packages Android will not identify, including vendor permission UIs. */
    private fun isSystemPackage(name: String): Boolean = try {
        val info = service.packageManager.getApplicationInfo(name, 0)
        info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    } catch (_: PackageManager.NameNotFoundException) {
        true
    } catch (_: SecurityException) {
        true
    }

    /** The caller checks the current screen and asks before dispatching this tap. */
    private suspend fun gestureTap(item: Item): Boolean {
        if (!item.node.refresh() || !item.node.isVisibleToUser) return false
        val (x, y) = middle(item) ?: return false
        return finger(GestureDescription.StrokeDescription(line(x, y, x, y), 0, 80)) != null
    }

    private suspend fun type(item: Item, screen: Screen, text: String, enter: Boolean): String? {
        var node = item.node
        if (!node.isFocused) {
            fun focused() = service.appRoot()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            val before = focused()
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            startTyping(node)
            delay(300)
            // Some search boxes open a page of their own, with the real box on it. A box that had the cursor before is another one.
            val now = focused()
            if (now != null && now != node && now != before && now.isEditable && !now.isPassword && !(node.refresh() && node.isFocused)) node = now
        }
        val words = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, words)) return "this box does not accept typing"
        delay(300)
        if (!node.refresh()) return "text was entered, but the field could not be checked"
        val actual = node.text?.toString()
        if (actual == null || actual != text) return "text was entered, but the field did not confirm the expected text"
        typed += screen.typed(item, text)
        if (!enter) return null
        if (Build.VERSION.SDK_INT < 30) return "typed, but this phone does not let you press Enter; use a button or a result on the screen"
        node.refresh()
        val pressed = node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        return if (pressed) null else "typed, but Enter did not work; use a button or a result on the screen"
    }

    /** Press the box. Where only the bar around it takes the press, as in the settings of some phones, press that. */
    private fun startTyping(node: AccessibilityNodeInfo) {
        if (node.isClickable) {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            return
        }
        val height = Rect().also(node::getBoundsInScreen).height()
        val around = generateSequence(node.parent) { it.parent }.take(4).firstOrNull { it.isClickable } ?: return
        if (Rect().also(around::getBoundsInScreen).height() <= height * 3) around.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun slide(node: AccessibilityNodeInfo, percent: Int): Boolean {
        val range = node.rangeInfo ?: return false
        val value = range.min + (range.max - range.min) * percent / 100f
        val to = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value) }
        return node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, to)
    }

    /** For the model, which reads English best. What the user sees comes from `onStep`. */
    private fun describe(step: ActStep, item: Item?, onto: Item?): String = when (step.status) {
        "tap" -> "tapped ${item?.name}"
        "hold" -> "pressed and held ${item?.name}"
        "drag" -> "dragged ${item?.name} onto ${onto?.name}"
        "swipe_left" -> "swiped left"
        "swipe_right" -> "swiped right"
        "type" -> "typed '${step.text}' into ${item?.name}" + if (step.enter) " and pressed Enter" else ""
        "slide" -> "set ${item?.name} to ${step.percent}%"
        "scroll_down" -> "scrolled down"
        "scroll_up" -> "scrolled up"
        "back" -> "went back"
        else -> "opened ${step.text}"
    }

    /** Slow pages need a moment. Returns the last thing seen, changed or not, or null if there is nothing to read any more. */
    private suspend fun waitForChange(before: Screen, timeoutMs: Long = 1500): Screen? =
        awaitChange({ service.screen() }, { it.fullSignature != before.fullSignature }, timeoutMs)

    /** Permissions are the user's to give. Tell them, and wait for them to press the button themselves. */
    private suspend fun waitForUser(asked: String, top: Boolean, answered: suspend () -> Boolean): Boolean {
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
        const val MAX_STUCK = 4
        const val NO_EFFECT = "it did not work"
        const val HOLD_MS = 700L
        val PRESSES = setOf("tap", "hold", "drag")
    }
}

/**
 * Words we typed into a box. Its place on the screen is left out, because a form moves when it scrolls or the keyboard opens.
 * Boxes can share a name, so the words are part of it: only these exact words are ever shown again.
 */
internal data class Typed(val packageName: String, val title: String, val label: String, val words: String)

internal fun Screen.typed(item: Item, words: String) = Typed(packageName, title, item.label, words.trim())

/** One line of the screen for the server: everything readable, but nothing the user typed. */
internal fun Screen.lines(typed: Set<Typed>): List<ScreenElement> = parts.map { part ->
    if (part.hidden) return@map ScreenElement(-1, HIDDEN_ROW, "text")
    val item = part.item ?: return@map ScreenElement(-1, Guard.mask(part.text).take(MAX_LABEL), "text")
    val label = if (item.kind == "field") {
        val inside = when {
            item.words.isEmpty() -> "empty"
            typed(item, item.words) in typed -> item.words.trim()
            else -> "has text"
        }
        "${item.label.take(80)}\n$inside"
    } else if (item.kind == "slider") {
        "${item.fullLabel}\n${item.words}"
    } else {
        item.fullLabel
    }
    item.element(Guard.mask(label).take(MAX_LABEL), if (item.isOption) "option" else item.kind)
}

private const val MAX_LABEL = 300

/** Keep actionable controls first when the screen exceeds the estimated input budget. */
internal fun budgetScreen(lines: List<ScreenElement>, maxTokens: Int = 3800): List<ScreenElement> {
    var remaining = maxTokens.coerceAtLeast(0) * 4
    val selected = mutableListOf<Pair<Int, ScreenElement>>()
    val ordered = lines.withIndex().sortedBy { if (it.value.kind == "text") 1 else 0 }
    for ((index, element) in ordered) {
        // Allow for ids, types, JSON keys and formatting, as well as the label itself.
        val cost = element.label.length + element.kind.length + element.viewIdResourceName.length + element.className.length + 128
        if (selected.size < 220 && cost <= remaining) {
            selected += index to element
            remaining -= cost
        }
    }
    return selected.sortedBy { it.first }.map { it.second }
}
