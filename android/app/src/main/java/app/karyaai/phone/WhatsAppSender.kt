package app.karyaai.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import app.karyaai.R
import app.karyaai.net.Outcome
import app.karyaai.screen.Guard
import app.karyaai.screen.KaryaService
import kotlinx.coroutines.delay

/**
 * Sends one photo on WhatsApp, after the user has said yes.
 *
 * Every step checks what is on screen before touching it. If the name matches nobody it stops and
 * says so, and if it matches more than one person the user picks. It only presses Send while the chosen
 * person's name is on the screen.
 */
class WhatsAppSender(
    private val context: Context,
    private val actions: PhoneActions,
    /** Lets the user say which of these contacts they meant. Null if they did not. */
    private val choose: suspend (List<String>) -> String?,
) {

    /** [contact] is the name in every script it may be saved in, as the user said it first. Only [MYSELF] is the user's own chat. */
    suspend fun send(service: KaryaService, photo: Uri, contact: List<String>): Outcome {
        val app = PACKAGES.firstOrNull { context.packageManager.getLaunchIntentForPackage(it) != null }
            ?: return Outcome.failed("WhatsApp is not on this phone")
        val share = Intent(Intent.ACTION_SEND)
            .setType("image/*")
            .setPackage(app)
            .putExtra(Intent.EXTRA_STREAM, photo)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (!actions.launch(share)) return Outcome.failed("WhatsApp did not open")

        fun root() = service.appRoot()?.takeIf { it.packageName == app }
        waitFor { root()?.takeIf { r -> r.find { it.isEditable || it.isSearch() } != null } }
            ?: return Outcome.failed("WhatsApp's contact list did not open")

        val own = contact == listOf(MYSELF)
        val person = when (val pick = if (own) pickOwn(service, ::root) else pick(service, ::root, contact)) {
            is Pick.One -> pick
            is Pick.Many -> {
                val name = choose(pick.found.map { it.name }) ?: return Outcome("cancelled", reason = "more than one contact matches ${contact.first()}, and the user did not say which one")
                val chosen = pick.found.first { it.name == name }
                look(service, ::root, chosen.spelling)
                when (val row = rowOf(::root, chosen)) {
                    is Pick.One -> row
                    is Pick.Twins -> return twins(row.name)
                    else -> return Outcome.failed("${chosen.name} is no longer in the list")
                }
            }
            is Pick.Twins -> return twins(pick.name)
            Pick.Nobody -> return Outcome.failed(
                if (own) "the user's own chat was not in WhatsApp's list, so nothing was sent. They can open WhatsApp, start a new chat, choose Message yourself, send any word there, and then ask again"
                else "no WhatsApp contact called ${contact.first()} was found",
            )
        }
        if (!person.row.press()) return Outcome.failed("could not choose ${person.name}")
        delay(700)

        // WhatsApp shows one or two screens here, each with its own Send button.
        var pressed = 0
        while (pressed < 3) {
            val ready = waitFor(if (pressed == 0) 6000 else 2500) { root()?.let { r -> r.find { it.isSend() }?.let { r to it } } } ?: break
            val (screen, send) = ready
            val named = screen.find {
                if (own) Names.isOwnChat(it.words()) || it.words() in Names.YOU else Names.compare(person.name, it.words()) != Names.Match.None
            } != null
            if (!named) return Outcome.failed("${person.name}'s name was not on the send screen, so nothing more was pressed")
            if (!send.press()) return Outcome.failed("the send button did not work")
            pressed++
            delay(900)
        }
        return when {
            pressed == 0 -> Outcome.failed("WhatsApp's send button was not found, so nothing was sent")
            root()?.find { it.isSend() } != null -> Outcome.failed("could not confirm that the photo was sent; ask the user to check WhatsApp")
            else -> Outcome.done(if (own) "photo sent to the user's own chat" else "photo sent to ${person.name}")
        }
    }

    private sealed interface Pick {
        class One(val name: String, val row: AccessibilityNodeInfo) : Pick
        class Many(val found: List<Found>) : Pick
        /** More than one row with this very name. Nothing on the screen says who is who. */
        class Twins(val name: String) : Pick
        data object Nobody : Pick
    }

    /**
     * WhatsApp's search only finds the letters as they were saved, so राहुल does not come up for Rahul. Look for every
     * spelling before choosing: which one we heard first says nothing about which contact was meant.
     */
    private suspend fun pick(service: KaryaService, root: () -> AccessibilityNodeInfo?, contact: List<String>): Pick {
        val found = mutableListOf<Found>()
        var searched = true
        for (spelling in contact) {
            searched = look(service, root, spelling) && searched
            root()?.let { matches(it, spelling) }.orEmpty().mapTo(found) { (row, match) -> Found(row.words(), spelling, match) }
        }
        val best = bestMatches(found)
        val one = best.singleOrNull() ?: return if (best.isEmpty()) Pick.Nobody else Pick.Many(best.take(6))
        // Without a search we have not seen everyone, so only an exact name is good enough.
        if (!searched && one.match != Names.Match.Exact) return Pick.Nobody
        // The list now shows the last search. Go back to the one that found them.
        if (one.spelling != contact.last()) look(service, root, one.spelling)
        return rowOf(root, one) ?: Pick.Nobody
    }

    /** The chat with oneself, which WhatsApp marks "(You)". It is often near the top; otherwise a search for that word brings it up. */
    private suspend fun pickOwn(service: KaryaService, root: () -> AccessibilityNodeInfo?): Pick {
        fun rows() = root()?.let(::nameRows).orEmpty().filter { Names.isOwnChat(it.words()) }.distinctBy { it.pressable() }
        service.settledScreen()
        var found = rows()
        val phone = Names.YOU.filter { it.first().code > 0x7f && Character.UnicodeScript.of(it.first().code) == Character.UnicodeScript.of(context.getString(R.string.type_instead).first().code) }
        for (word in listOf("You") + phone) {
            if (found.isNotEmpty() || !look(service, root, word)) break
            found = rows()
        }
        return if (found.size > 1) Pick.Twins(found.first().words()) else found.firstOrNull()?.let { Pick.One(it.words(), it) } ?: Pick.Nobody
    }

    private fun rowOf(root: () -> AccessibilityNodeInfo?, one: Found): Pick? {
        val rows = root()?.let { matches(it, one.spelling) }.orEmpty().map { it.first }.filter { it.words() == one.name }.distinctBy { it.pressable() }
        return if (rows.size > 1) Pick.Twins(one.name) else rows.firstOrNull()?.let { Pick.One(one.name, it) }
    }

    private fun twins(name: String) = Outcome(
        "stopped",
        reason = "nothing was sent, because more than one WhatsApp contact is saved as exactly $name and you cannot tell them apart. " +
            "The list is open with the photo ready: the user can tap the right $name there and then the send button",
    )

    /** The visible list may show one "Rahul" while others are further down, so search if possible. */
    private suspend fun look(service: KaryaService, root: () -> AccessibilityNodeInfo?, spelling: String): Boolean {
        val typed = root()?.let { openSearch(it, root) }?.let { type(it, spelling) } == true
        if (typed) service.settledScreen(quietMs = 700)
        return typed
    }

    private suspend fun openSearch(screen: AccessibilityNodeInfo, root: () -> AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        screen.find { it.isEditable }?.let { return it }
        if (screen.find { it.isSearch() }?.press() != true) return null
        return waitFor(3000) { root()?.find { it.isEditable } }
    }

    private fun type(field: AccessibilityNodeInfo, text: String): Boolean {
        val facts = Guard.Facts("${field.hintText ?: ""} ${field.contentDescription ?: ""}", field.isPassword, field.isEditable)
        if (Guard.isSecretField(facts)) return false
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val value = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value)
    }

    /** Names in the list that match, skipping the search box and the message previews under each name. */
    private fun matches(root: AccessibilityNodeInfo, contact: String): List<Pair<AccessibilityNodeInfo, Names.Match>> =
        nameRows(root).map { it to Names.compare(contact, it.words()) }.filter { it.second != Names.Match.None }

    private fun nameRows(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val all = root.findAll { !it.isEditable && it.text != null && it.pressable() != null }
        // WhatsApp gives names their own view ID. Use it when it is there; otherwise the text itself.
        return all.filter { it.viewIdResourceName?.contains("name") == true }.ifEmpty { all }
    }

    private suspend fun <T : Any> waitFor(timeoutMs: Long = 8000, look: () -> T?): T? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            look()?.let { return it }
            delay(150)
        }
        return null
    }

    companion object {
        /** How the server says that a photo is for the user's own chat. */
        const val MYSELF = "myself"
        private val PACKAGES = listOf("com.whatsapp", "com.whatsapp.w4b")
        private val SEARCH = setOf(
            "search", "खोजें", "सर्च करें", "ढूँढें", "शोधा",
            "খুঁজুন", "অনুসন্ধান", "શોધો", "ಹುಡುಕಿ", "തിരയുക", "ଖୋଜନ୍ତୁ", "ਖੋਜੋ", "தேடு", "శోధించండి", "వెతకండి",
        )
        private val SEND = setOf(
            "send", "भेजें", "सेंड करें", "पाठवा",
            "পাঠান", "મોકલો", "ಕಳುಹಿಸಿ", "അയയ്ക്കുക", "ପଠାନ୍ତୁ", "ਭੇਜੋ", "அனுப்பு", "அனுப்பவும்", "పంపు", "పంపండి",
        )
    }

    private fun AccessibilityNodeInfo.isSearch() =
        pressable() != null && (words().lowercase() in SEARCH || viewIdResourceName?.endsWith("search") == true)

    private fun AccessibilityNodeInfo.isSend() =
        pressable() != null && (contentDescription?.toString()?.lowercase() in SEND || viewIdResourceName?.endsWith("id/send") == true)
}

private fun AccessibilityNodeInfo.words(): String = (text ?: contentDescription)?.toString()?.trim().orEmpty()

/** This view, or the row around it that takes the tap. */
private fun AccessibilityNodeInfo.pressable(): AccessibilityNodeInfo? {
    var node: AccessibilityNodeInfo? = this
    repeat(5) {
        if (node?.isClickable == true) return node
        node = node?.parent
    }
    return null
}

private fun AccessibilityNodeInfo.press(): Boolean = pressable()?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true

private fun AccessibilityNodeInfo.find(test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
    if (!isVisibleToUser) return null
    if (test(this)) return this
    for (i in 0 until childCount) getChild(i)?.find(test)?.let { return it }
    return null
}

private fun AccessibilityNodeInfo.findAll(test: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> = buildList {
    fun walk(node: AccessibilityNodeInfo) {
        if (!node.isVisibleToUser) return
        if (test(node)) add(node)
        for (i in 0 until node.childCount) node.getChild(i)?.let(::walk)
    }
    walk(this@findAll)
}

/** A contact that came up, and the spelling that found it. */
data class Found(val name: String, val spelling: String, val match: Names.Match)

/** The contacts that could be meant, each once. Someone saved as exactly that name comes before "Rahul Office". */
fun bestMatches(found: List<Found>): List<Found> = found.filter { it.match == Names.Match.Exact }.ifEmpty { found }.distinctBy { it.name }
