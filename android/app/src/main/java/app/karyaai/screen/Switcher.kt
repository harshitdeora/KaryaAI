package app.karyaai.screen

import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Presses the one switch on the Wi-Fi or Bluetooth page that has just been opened. No model is needed for that. */
object Switcher {
    enum class Result { Done, NotThere, Failed }

    /**
     * Done once [isOn] says that it worked. NotThere: no such switch on the page. Newer Android versions show the
     * Wi-Fi switch only to registered disability tools, which we are not, and then the user has to press it.
     */
    suspend fun set(service: KaryaService, setting: String, on: Boolean, isOn: () -> Boolean?): Result {
        service.awaitOtherApp()
        val screen = service.settledScreen() ?: return Result.NotThere
        if (screen.isPrivate) return Result.NotThere
        val switches = screen.items.filter { it.kind == "switch" && it.on != null }
        val switch = switches.getOrNull(pick(switches.map { it.name to it.on }, setting, on) ?: return Result.NotThere) ?: return Result.NotThere
        service.overlayState?.mark(switch.bounds)
        delay(350) // long enough to see what is being pressed
        service.overlayState?.clear()
        if (!switch.node.refresh() || !press(switch.node)) return Result.Failed
        return withTimeoutOrNull(5_000) {
            while (isOn() != on) delay(150)
            Result.Done
        } ?: Result.Failed
    }

    /** Which switch it is: the one with the name, or the only one there. Never one that already is as wanted. */
    internal fun pick(switches: List<Pair<String, Boolean?>>, setting: String, on: Boolean): Int? {
        val name = NAMES[setting] ?: return null
        val named = switches.indices.filter { name.containsMatchIn(switches[it].first) }
        val index = named.singleOrNull() ?: switches.indices.singleOrNull() ?: return null
        return index.takeIf { switches[it].second != on }
    }

    private fun press(node: AccessibilityNodeInfo): Boolean {
        var at: AccessibilityNodeInfo? = node
        repeat(4) {
            val n = at ?: return false
            if (n.isClickable) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            at = n.parent
        }
        return false
    }

    private val NAMES = mapOf(
        "wifi" to Regex("^(use )?(wi-?fi|wlan|वाई[- ]?फ)", RegexOption.IGNORE_CASE),
        "bluetooth" to Regex("^(use )?(bluetooth|ब्लूटूथ)", RegexOption.IGNORE_CASE),
    )
}
