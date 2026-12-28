package app.karyaai.screen

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import app.karyaai.net.ScreenElement
import app.karyaai.net.ScreenBounds
import kotlin.math.roundToInt

/** One thing on the screen that the user can tap, slide or type in. */
class Item(
    val node: AccessibilityNodeInfo,
    val id: Int,
    val label: String,
    val kind: String,
    val on: Boolean?,
    /** Everything written on it, for do mode. */
    val fullLabel: String = label,
    /** Where a slider is, or what is typed in a text box. The typed words never leave the phone, unless KaryaAI typed them. */
    val words: String = "",
    /** One of a list where only one can be on, such as 30 seconds or 1 minute. */
    val isOption: Boolean = false,
) {
    val name: String get() = label.lineSequence().first().take(100)
    // Keep the original position even if Android refreshes or recycles this view.
    val bounds: Rect = Rect().also(node::getBoundsInScreen)
    fun forServer() = element(label.take(120), if (isOption) "option" else kind, on.takeIf { kind == "switch" })
    fun element(text: String, type: String = kind, state: Boolean? = on): ScreenElement {
        val rect = bounds
        return ScreenElement(id, text, type, state, node.viewIdResourceName.orEmpty().take(200),
            node.className?.toString().orEmpty().take(200), node.isClickable,
            ScreenBounds(rect.left, rect.top, rect.right, rect.bottom))
    }
}

/** The kind of an item that can only be pressed and held. */
const val HELD = "words"

/** One readable thing in reading order: plain text, or something to act on. [hidden]: a row that Android keeps from us. */
class Part(val text: String, val item: Item? = null, val hidden: Boolean = false)

/**
 * Android leaves some switches out of what we can read, such as USB debugging. The user sees them, and we only see a gap in the
 * list. The server looks for the first words of this, see HIDDEN in operate.py.
 */
const val HIDDEN_ROW = "(Android hides something here from you, often a switch. Only the user can see it and press it.)"

class Screen(
    val packageName: String,
    val title: String,
    val items: List<Item>,
    val isPrivate: Boolean,
    val parts: List<Part> = emptyList(),
    val asksPermission: Boolean = false,
    private val scrollers: List<AccessibilityNodeInfo> = emptyList(),
    val windowId: Int = -1,
) {
    val fullLabels: List<String> get() = parts.filterNot { it.hidden }.map { it.text }

    /** Nothing but its title and perhaps a Back button: most likely it is still opening. */
    val isBlank: Boolean get() = !isPrivate && !asksPermission && items.none { it.kind == "field" } && parts.count { it.text != title } <= 1
    val canScrollDown get() = scroller(down = true) != null
    val canScrollUp get() = scroller(down = false) != null

    /**
     * Whether scrolling down would show more. Some pages say they can scroll although everything fits,
     * which shows as an empty space under the last thing on the page.
     */
    val moreBelow: Boolean
        get() {
            val list = scroller(down = true)?.first ?: return false
            val frame = Rect().also(list::getBoundsInScreen)
            val end = lowestEdge(list, 0) ?: return true
            return frame.bottom - end < frame.height() / 10
        }

    private fun lowestEdge(node: AccessibilityNodeInfo, depth: Int): Int? {
        if (!node.isVisibleToUser || depth > 25) return null
        if (node.childCount == 0) return if (depth == 0) null else Rect().also(node::getBoundsInScreen).bottom
        return (0 until node.childCount).mapNotNull { i -> node.getChild(i)?.let { lowestEdge(it, depth + 1) } }.maxOrNull()
    }

    /** Stable-tree comparison includes control identity and geometry, not only visible labels. */
    val settleSignature: Int get() = fullSignature

    private val controls = items.map {
        ControlStamp(it.node.viewIdResourceName.orEmpty(), it.label, it.node.className?.toString().orEmpty(),
            it.bounds.toShortString(), "${it.on}\u0000${it.words}")
    }

    /** Content identifies the visible controls without their positions. */
    val contentSignature: Int = contentSignature(controls)

    // Scrolling a document can change only the questions, leaving the browser toolbar in place.
    val progressSignature: Int = listOf(packageName, title, contentSignature, fullLabels).hashCode()

    /** Verification includes geometry, state and the foreground window. */
    val fullSignature: Int = fullSignature(controls, parts.map { it.text }, packageName + title)

    /** The biggest list that can still move that way, and the action that moves it. */
    fun scroller(down: Boolean): Pair<AccessibilityNodeInfo, Int>? {
        val ways = with(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD) {
            if (down) listOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id, id)
            else listOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.id)
        }
        return scrollers.mapNotNull { node -> ways.firstOrNull { way -> node.actionList.any { it.id == way } }?.let { node to it } }
            .maxByOrNull { (node, _) -> Rect().also(node::getBoundsInScreen).run { width() * height() } }
    }

    val labels: List<String> get() = items.map { it.label }

    /** Changes when the screen shows something different, but not when it only redraws. */
    val signature: Int = items.map { Triple(it.label, it.kind, it.on.takeIf { _ -> it.kind == "switch" }) }.hashCode() * 31 + packageName.hashCode()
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
    private val STATES = setOf("on", "off", "चालू", "बंद")

    fun read(root: AccessibilityNodeInfo, title: String, display: Rect): Screen {
        val packageName = root.packageName?.toString().orEmpty()
        val facts = mutableListOf<Guard.Facts>()
        val items = mutableListOf<Item>()
        val parts = mutableListOf<Part>()
        val scrollers = mutableListOf<AccessibilityNodeInfo>()
        var asksPermission = packageName.endsWith(".packageinstaller")
        var seen = 0

        fun walk(node: AccessibilityNodeInfo, insideItem: Boolean) {
            if (seen++ > MAX_NODES) return
            val frame = Rect().also(node::getBoundsInScreen)
            if (!node.isVisibleToUser || !overlapsDisplay(frame.left, frame.top, frame.right, frame.bottom, display.left, display.top, display.right, display.bottom)) {
                // Some apps call the frame around a text box invisible while the box itself is on the screen.
                for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, insideItem) }
                return
            }
            if (node.viewIdResourceName?.substringAfter('/')?.startsWith("permission_allow") == true) asksPermission = true
            if (node.isScrollable && !isSlider(node) && !movesSideways(node)) scrollers += node
            val fieldLabel = if (node.isEditable) {
                val previous = parts.lastOrNull()?.takeIf { it.item == null }?.text
                val earlier = parts.getOrNull(parts.size - 2)?.takeIf { it.item == null }?.text
                @Suppress("DEPRECATION")
                val labels = if (Build.VERSION.SDK_INT >= 36) node.labeledByList else listOfNotNull(node.labeledBy)
                val linked = labels.filter { it.isVisibleToUser && !it.isEditable && !it.isPassword }
                    .mapNotNull { (it.text ?: it.contentDescription)?.toString()?.trim() }
                    .filter { it.isNotBlank() }.distinct().joinToString(" ").ifBlank { null }
                contextualFieldLabel(label(node), previous, earlier, linked, Build.VERSION.SDK_INT >= 36 && node.isFieldRequired)
            } else ""
            if (node.isEditable || node.isPassword) {
                facts += Guard.Facts(
                    listOfNotNull(fieldLabel, node.hintText, node.contentDescription, node.viewIdResourceName?.substringAfter('/')?.replace('_', ' '))
                        .joinToString(" "),
                    node.isPassword, node.isEditable,
                )
            }
            // A row that opens something, with a switch inside it, is two separate things to tap.
            val usable = node.isEnabled && (node.isClickable || node.isEditable || isSlider(node) || (node.isCheckable && !insideItem))
            if (usable) {
                // Android writes "Wi-Fi" with a special hyphen. Use the plain one.
                val own = (if (node.isEditable) fieldLabel else label(node)).replace('\u2011', '-').replace('\u00a0', ' ')
                    .let { if (isSlider(node)) sliderName(it) else it }
                // A switch beside a row that opens a page says only "Off". It belongs to that row.
                val row = if (node.isCheckable && own.lowercase() in STATES) items.lastOrNull()?.takeIf { frame.centerY() in it.bounds.top..it.bounds.bottom } else null
                val label = if (row == null) own else "${row.name}\n$own"
                val twin = !node.isEditable && !node.isCheckable && !isSlider(node) && kind(node).let { kind ->
                    items.any { it.kind == kind && it.label == label && sameSpot(corners(it.bounds), corners(frame)) }
                }
                if (label.isNotBlank() && !frame.isEmpty && !twin && !onlyWraps(node, label)) {
                    // In Settings the row takes the tap, but the switch inside it knows whether it is on.
                    val switch = if (node.isCheckable) node else innerSwitch(node)
                    val item = Item(
                        node, items.size, label, if (switch != null) "switch" else kind(node), switch?.let(::checked) ?: selected(node),
                        fullLabel = if (node.isEditable || isSlider(node) || row != null) label else allWords(node).ifEmpty { label },
                        words = when {
                            isSlider(node) -> "at ${position(node)}%"
                            node.isEditable -> node.fieldValue()
                            else -> ""
                        },
                        isOption = switch?.className?.let { "Radio" in it || "CheckedTextView" in it } == true,
                    )
                    items += item
                    parts += Part(item.fullLabel, item)
                }
            } else if (!insideItem && onlyHeld(node)) {
                // A message in a chat: it cannot be tapped, but holding it opens a menu.
                val words = plain(node.text.toString())
                val item = Item(node, items.size, words, HELD, null)
                items += item
                parts += Part(words, item)
            } else if (!insideItem) {
                // Words that are not on a button: headings, messages, values.
                (node.text ?: node.contentDescription)?.toString()?.let(::plain)?.takeIf { it.isNotEmpty() }?.let { parts += Part(it) }
            }
            val rows = isRows(node)
            var end: Int? = null
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                if (rows && child.isVisibleToUser) {
                    val row = Rect().also(child::getBoundsInScreen)
                    if (hidesRow(end, row.top, minOf(display.width(), display.height()))) parts += Part("", hidden = true)
                    if (!row.isEmpty) end = maxOf(end ?: row.bottom, row.bottom)
                }
                walk(child, insideItem || usable)
            }
        }
        walk(root, false)

        val isPrivate = Guard.isPrivate(packageName, facts) || Guard.isSecretKeypad(parts.map { it.text } + title)
        if (isPrivate) return Screen(packageName, title, emptyList(), true)
        return Screen(packageName, title, items, false, parts, asksPermission, scrollers, root.windowId)
    }

    /** Browsers call every line of a page holdable, which says nothing. */
    private fun onlyHeld(node: AccessibilityNodeInfo) =
        node.isEnabled && node.isLongClickable && !node.text.isNullOrBlank() && !node.extras.containsKey("AccessibilityNodeInfo.chromeRole")

    /** A frame that has no words of its own, around a button that is listed by itself. A finger would press that button. */
    private fun onlyWraps(node: AccessibilityNodeInfo, label: String): Boolean {
        if (node.isEditable || node.isCheckable || isSlider(node) || !node.contentDescription.isNullOrBlank() || !node.text.isNullOrBlank()) return false
        fun button(n: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
            if (depth > 6 || !n.isVisibleToUser) return null
            if (depth > 0 && n.isClickable && n.isEnabled) return n
            // Words beside the button belong to the frame.
            if (depth > 0 && !(n.text ?: n.contentDescription).isNullOrBlank()) return null
            return (0 until n.childCount).firstNotNullOfOrNull { i -> n.getChild(i)?.let { button(it, depth + 1) } }
        }
        val inside = button(node, 0) ?: return false
        return kind(inside) == kind(node) && label(inside) == label
    }

    private fun corners(r: Rect) = intArrayOf(r.left, r.top, r.right, r.bottom)

    private fun plain(text: String) = text.replace('\u2011', '-').replace('\u00a0', ' ').trim()

    /** A plain list, one row below the other. */
    private fun isRows(node: AccessibilityNodeInfo): Boolean {
        val name = node.className?.toString().orEmpty()
        return ("RecyclerView" in name || "ListView" in name) && !movesSideways(node) && (node.collectionInfo?.columnCount ?: 1) <= 1
    }

    /** Rows of tabs, pictures and pages that move left and right. */
    private fun movesSideways(node: AccessibilityNodeInfo): Boolean {
        val name = node.className?.toString().orEmpty()
        val grid = node.collectionInfo
        return "Pager" in name || "Horizontal" in name || (grid != null && grid.rowCount == 1 && grid.columnCount > 1)
    }

    /** Which tab is open. Other things that are "selected" are mostly noise. */
    private fun selected(node: AccessibilityNodeInfo): Boolean? = if (node.isSelected) true else null

    /** Everything written on an item, without the buttons inside it, which are listed by themselves. */
    private fun allWords(item: AccessibilityNodeInfo): String {
        val words = LinkedHashSet<String>()
        fun gather(n: AccessibilityNodeInfo, depth: Int) {
            if (words.size >= 12 || depth > 10 || !n.isVisibleToUser || n.isPassword || n.isEditable) return
            if (depth > 0 && n.isClickable && n.isEnabled) return
            for (own in listOf(n.contentDescription, n.text)) own?.toString()?.let(::plain)?.takeIf { it.isNotEmpty() }?.let { words += it }
            for (i in 0 until n.childCount) n.getChild(i)?.let { gather(it, depth + 1) }
        }
        gather(item, 0)
        return words.joinToString("\n")
    }

    fun position(slider: AccessibilityNodeInfo): Int {
        val range = slider.rangeInfo ?: return 0
        val length = range.max - range.min
        return if (length <= 0) 0 else ((range.current - range.min) * 100 / length).roundToInt()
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
        if (node.isEditable) return fieldHint(node.hintText, node.contentDescription)
        val own = node.contentDescription?.toString() ?: node.text?.toString()
        if (!own.isNullOrBlank()) return own.trim()
        val words = mutableListOf<String>()
        // A button inside it, such as the picture in a row of chats, has its own name and is not what the row is called.
        fun gather(n: AccessibilityNodeInfo, depth: Int, buttonsToo: Boolean) {
            if (words.size >= 2 || depth > 6 || n.isPassword || n.isEditable) return
            if (!buttonsToo && depth > 0 && n.isClickable && n.isEnabled) return
            (n.text ?: n.contentDescription)?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { words += it }
            for (i in 0 until n.childCount) n.getChild(i)?.let { gather(it, depth + 1, buttonsToo) }
        }
        gather(node, 0, buttonsToo = false)
        if (words.isEmpty()) gather(node, 0, buttonsToo = true)
        return words.joinToString("\n")
    }

    @Suppress("DEPRECATION") // getChecked() replaces this only from Android 16 on.
    private fun checked(node: AccessibilityNodeInfo) = node.isChecked
}

/** Browser forms often give every answer box the same generic accessibility hint. */
internal val requiredMarker = Regex("""(?:[*＊]+|(?:is )?required(?: question)?|अनिवार्य(?: प्रश्न)?|ज़रूरी(?: सवाल)?)""", RegexOption.IGNORE_CASE)
private val genericHints = setOf("this is a required question", "your answer", "text box", "enter text", "enter your answer", "आपका जवाब", "आपका उत्तर")

internal fun contextualFieldLabel(
    label: String, previousText: String?, earlierText: String? = null, linked: String? = null, requiredByApp: Boolean = false,
): String {
    val previous = previousText?.trim().orEmpty()
    val separate = requiredMarker.matches(previous)
    val question = linked ?: if (separate) earlierText?.trim().orEmpty() else previous
    if (linked == null && label.lowercase() !in genericHints && label != question) {
        return if (requiredByApp && !requiredMarker.containsMatchIn(label)) "$label *" else label
    }
    val required = requiredByApp || separate || requiredMarker.containsMatchIn(previous) || requiredMarker.containsMatchIn(label)
    if (question.isBlank() || question.length > 120 || question.lowercase() in genericHints || requiredMarker.matches(question)) return label
    val name = if (required && !requiredMarker.containsMatchIn(question)) "$question *" else question
    if (linked != null || label == question) return name
    if (label.lowercase() !in genericHints || (label == "Text box" && !required)) return label
    return "$name — $label"
}

internal fun AccessibilityNodeInfo.fieldValue() = if (isShowingHintText) "" else text?.toString().orEmpty()

/** Some phones put the value first: "722,Brightness". */
internal fun sliderName(label: String): String = label.replace(Regex("^\\d+\\s*%?\\s*,\\s*(?=[^\\d\\s])"), "")

/** Whether so much is empty between the [end] of one row and the [top] of the next that a row must be missing. Groups of rows are closer than that. */
internal fun hidesRow(end: Int?, top: Int, screenWidth: Int): Boolean = end != null && top - end > screenWidth / 9

internal fun fieldHint(hint: CharSequence?, description: CharSequence?): String =
    listOfNotNull(hint, description).map { it.toString().trim() }.firstOrNull { it.isNotEmpty() } ?: "Text box"
