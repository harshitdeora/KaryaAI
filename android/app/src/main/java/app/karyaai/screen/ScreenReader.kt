package app.karyaai.screen

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import app.karyaai.net.ScreenElement

/** One thing on the screen that the user can tap, slide or type in. */
class Item(val node: AccessibilityNodeInfo, val id: Int, val label: String, val kind: String, val on: Boolean?) {
    val bounds: Rect get() = Rect().also(node::getBoundsInScreen)
    fun forServer() = ScreenElement(id, label.take(120), kind, on)
}

class Screen(val packageName: String, val title: String, val items: List<Item>, val isPrivate: Boolean, val canScroll: Boolean) {
    val labels: List<String> get() = items.map { it.label }

    /** Changes when the screen shows something different, but not when it only redraws. */
    val signature: Int = items.map { Triple(it.label, it.kind, it.on) }.hashCode() * 31 + packageName.hashCode()
}

/** Is this still the same screen, perhaps scrolled or with some text updated? Then most of its items are still there. */
internal fun mostlySame(before: List<String>, now: List<String>): Boolean {
    val old = before.toSet()
    val new = now.toSet()
    return old.intersect(new).size * 2 >= minOf(old.size, new.size).coerceAtLeast(1)
}

/** Turns Android's tree of views into a short list of things a person could act on. */
object ScreenReader {
    private const val MAX_NODES = 1500

    fun read(root: AccessibilityNodeInfo, title: String): Screen {
        val packageName = root.packageName?.toString().orEmpty()
        val facts = mutableListOf<Guard.Facts>()
        val items = mutableListOf<Item>()
        var canScroll = false
        var seen = 0

        fun walk(node: AccessibilityNodeInfo, insideItem: Boolean) {
            if (seen++ > MAX_NODES || !node.isVisibleToUser) return
            if (node.isEditable || node.isPassword) {
                facts += Guard.Facts(
                    listOfNotNull(node.hintText, node.contentDescription, node.viewIdResourceName?.substringAfter('/')?.replace('_', ' '))
                        .joinToString(" "),
                    node.isPassword, node.isEditable,
                )
            }
            if (node.actionList.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id } && !isSlider(node)) {
                canScroll = true
            }
            // A row that opens something, with a switch inside it, is two separate things to tap.
            val usable = node.isEnabled && (node.isClickable || node.isEditable || isSlider(node) || (node.isCheckable && !insideItem))
            if (usable) {
                // Android writes "Wi-Fi" with a special hyphen. Use the plain one.
                val label = label(node).replace('\u2011', '-').replace('\u00a0', ' ')
                if (label.isNotBlank() && !Rect().also(node::getBoundsInScreen).isEmpty) {
                    // In Settings the row takes the tap, but the switch inside it knows whether it is on.
                    val switch = if (node.isCheckable) node else innerSwitch(node)
                    items += Item(node, items.size, label, if (switch != null) "switch" else kind(node), switch?.let(::checked))
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, insideItem || usable) }
        }
        walk(root, false)

        val isPrivate = Guard.isPrivate(packageName, facts)
        return Screen(packageName, title, if (isPrivate) emptyList() else items, isPrivate, canScroll)
    }

    private fun isSlider(node: AccessibilityNodeInfo) =
        node.rangeInfo != null && node.className?.contains("SeekBar", ignoreCase = true) == true

    /** The mute button beside a volume slider. It can have the same name as a menu item, e.g. "Ringtone". */
    private fun isSliderIcon(node: AccessibilityNodeInfo): Boolean {
        if (!node.text.isNullOrBlank() || node.className?.contains("Image") != true) return false
        val row = node.parent ?: return false
        val icon = Rect().also(node::getBoundsInScreen)
        return (0 until row.childCount).mapNotNull(row::getChild).any {
            isSlider(it) && Rect().also(it::getBoundsInScreen).centerY() in icon.top..icon.bottom
        }
    }

    private fun innerSwitch(row: AccessibilityNodeInfo, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > 4) return null
        for (i in 0 until row.childCount) {
            val child = row.getChild(i) ?: continue
            if (child.isCheckable && !child.isClickable) return child
            if (!child.isClickable) innerSwitch(child, depth + 1)?.let { return it }
        }
        return null
    }

    private fun kind(node: AccessibilityNodeInfo): String = when {
        node.isEditable -> "field"
        isSlider(node) -> "slider"
        node.className?.contains("Tab") == true -> "tab"
        node.className?.contains("Button") == true -> "button"
        isSliderIcon(node) -> "slider icon"
        else -> "item"
    }

    /** What a person would call this: its own words, else the words inside it. Never what someone typed. */
    private fun label(node: AccessibilityNodeInfo): String {
        if (node.isEditable) return (node.hintText ?: node.contentDescription ?: "Text box").toString()
        val own = node.contentDescription?.toString() ?: node.text?.toString()
        if (!own.isNullOrBlank()) return own.trim()
        val words = mutableListOf<String>()
        fun gather(n: AccessibilityNodeInfo, depth: Int) {
            if (words.size >= 2 || depth > 6 || n.isPassword || n.isEditable) return
            (n.text ?: n.contentDescription)?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { words += it }
            for (i in 0 until n.childCount) n.getChild(i)?.let { gather(it, depth + 1) }
        }
        gather(node, 0)
        return words.joinToString("\n")
    }

    @Suppress("DEPRECATION") // getChecked() replaces this only from Android 16 on.
    private fun checked(node: AccessibilityNodeInfo) = node.isChecked
}
