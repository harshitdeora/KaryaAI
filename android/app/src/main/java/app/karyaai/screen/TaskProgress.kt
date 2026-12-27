package app.karyaai.screen

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Shared limit for screen-based tasks. */
internal const val TASK_STEP_BUDGET = 30

internal class LoopDetector {
    private var previous: Int? = null
    private var count = 0

    fun observe(signature: Int): Boolean {
        count = if (signature == previous) count + 1 else 1
        previous = signature
        return count >= 3
    }

    /** A verified edit or an answer from the user is progress, even when the screen stays the same. */
    fun progressed() {
        previous = null
        count = 0
    }
}

/**
 * Wait until the screen is a different one. While a page opens there is nothing to read for a moment, on some phones for longer.
 * That is not an answer yet, so it goes on looking, and gives such a page [grace] more. Returns the last thing seen.
 */
internal suspend fun <T : Any> awaitChange(
    capture: suspend () -> T?, changed: (T) -> Boolean, timeoutMs: Long, grace: Long = 2500, everyMs: Long = 100,
): T? {
    var last: T? = null
    withTimeoutOrNull(timeoutMs) {
        while (true) {
            last = capture()
            if (last?.let(changed) == true) break
            delay(everyMs)
        }
    }
    if (last == null) withTimeoutOrNull(grace) {
        while (last == null) {
            delay(everyMs)
            last = capture()
        }
    }
    return last
}

/** Two controls of the same name and kind on the same spot, such as a picture and its frame, are one thing to a person. */
internal fun sameSpot(a: IntArray, b: IntArray): Boolean {
    fun area(r: IntArray) = (r[2] - r[0]).coerceAtLeast(0).toLong() * (r[3] - r[1]).coerceAtLeast(0)
    val shared = area(intArrayOf(maxOf(a[0], b[0]), maxOf(a[1], b[1]), minOf(a[2], b[2]), minOf(a[3], b[3])))
    val smaller = minOf(area(a), area(b))
    return smaller > 0 && shared * 10 >= smaller * 9
}

/** Stable, comparable data needed to recognise a screen without retaining accessibility nodes. */
internal data class ControlStamp(
    val resourceId: String, val label: String, val className: String,
    val bounds: String, val state: String,
)

internal fun contentSignature(controls: List<ControlStamp>): Int = controls.map {
    listOf(it.resourceId, it.label, it.className).joinToString("\u0000")
}.sorted().hashCode()

internal fun fullSignature(controls: List<ControlStamp>, text: List<String>, window: String): Int =
    (contentSignature(controls) to controls.map {
        listOf(it.resourceId, it.label, it.className, it.bounds, it.state).joinToString("\u0000")
    }.sorted() to text).hashCode() * 31 + window.hashCode()

/** Never retry an already approved or recognisably consequential action with a gesture. */
internal fun mayOfferGesture(status: String, confirmed: Boolean, permission: Boolean, private: Boolean, label: String): Boolean {
    if (status != "tap" || confirmed || permission || private || Guard.isPayButton(label)) return false
    val consequential = Regex("\\b(send|call|delete|remove|share|post|install|submit|confirm|accept|agree|order|buy|pay|purchase|subscribe|reset|erase|transfer)\\b|भेज|कॉल|हटा|मिटा|इंस्टॉल|शेयर|भुगतान", RegexOption.IGNORE_CASE)
    return !consequential.containsMatchIn(label)
}

/** Gesture injection must not target system, installer or permission-controller windows. */
internal fun isSystemDialogPackage(name: String): Boolean {
    val pkg = name.lowercase()
    return pkg == "android" || pkg == "com.android.systemui" || pkg == "com.lbe.security.miui" || pkg == "com.miui.securitycenter" ||
        pkg.contains("permissioncontroller") || pkg.contains("packageinstaller")
}

/** True only when a non-empty node overlaps the display. */
internal fun overlapsDisplay(left: Int, top: Int, right: Int, bottom: Int, displayLeft: Int, displayTop: Int, displayRight: Int, displayBottom: Int): Boolean =
    left < right && top < bottom && left < displayRight && right > displayLeft && top < displayBottom && bottom > displayTop
