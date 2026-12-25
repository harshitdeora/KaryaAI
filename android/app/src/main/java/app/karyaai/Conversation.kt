package app.karyaai

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** One entry in the chat, oldest first. */
sealed interface Entry {
    val id: Long

    /** What the user said or typed. */
    data class Said(override val id: Long, val text: String) : Entry

    /** What KaryaAI answered. [retry] is the request to send again, if this is about a problem on the way. */
    data class Reply(
        override val id: Long,
        val text: String,
        val language: String,
        val photo: Uri? = null,
        val problem: Boolean = false,
        val retry: String? = null,
    ) : Entry

    /** A task in other apps, with the steps so far. */
    data class Task(override val id: Long, val teaching: Boolean, val steps: List<String> = emptyList(), val status: Status = Status.Running) : Entry

    enum class Status { Running, Done, Stopped, Unfinished }
}

/** The chat on the home screen. Kept in memory only, so it is gone when the app closes. */
class Conversation {
    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries
    private var last = 0L

    fun said(text: String) = add(Entry.Said(++last, text.trim()))

    fun reply(text: String, language: String, photo: Uri? = null) = add(Entry.Reply(++last, text, language, photo))

    fun problem(text: String, language: String, retry: String? = null) = add(Entry.Reply(++last, text, language, problem = true, retry = retry))

    fun startTask(teaching: Boolean) = add(Entry.Task(++last, teaching))

    fun step(text: String) = onTask { if (text.isBlank() || it.steps.lastOrNull() == text) it else it.copy(steps = it.steps + text) }

    fun endTask(status: Entry.Status) = onTask { it.copy(status = status) }

    fun clear() {
        _entries.value = emptyList()
    }

    private fun add(entry: Entry) = _entries.update { (it + entry).takeLast(MAX) }

    /** Only the task that is still running can change. */
    private fun onTask(change: (Entry.Task) -> Entry.Task) = _entries.update { all ->
        all.map { if (it is Entry.Task && it.status == Entry.Status.Running) change(it) else it }
    }

    private companion object {
        const val MAX = 200
    }
}
