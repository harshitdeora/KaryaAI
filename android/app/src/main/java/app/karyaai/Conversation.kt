package app.karyaai

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One entry in the chat, oldest first. */
sealed interface Entry {
    val id: Long

    /** What the user said or typed. */
    data class Said(override val id: Long, val text: String) : Entry

    /**
     * What KaryaAI answered. [retry] is the request to send again, if this is about a problem on the way. [failed]: it tried, and could not.
     * [kept]: about the user's own day, so its words never go to a server.
     */
    data class Reply(
        override val id: Long,
        val text: String,
        val language: String,
        val photo: Uri? = null,
        val problem: Boolean = false,
        val retry: String? = null,
        val failed: Boolean = false,
        val kept: Boolean = false,
    ) : Entry

    /** A task in other apps, with the steps so far. */
    data class Task(override val id: Long, val teaching: Boolean, val steps: List<String> = emptyList(), val status: Status = Status.Running) : Entry

    enum class Status { Running, Done, Stopped, Unfinished }
}

/** The chat on the home screen. [saved] is what was in it when the app last closed. */
class Conversation(saved: List<Entry> = emptyList()) {
    private val _entries = MutableStateFlow(saved)
    val entries: StateFlow<List<Entry>> = _entries
    private var last = saved.maxOfOrNull { it.id } ?: 0L

    fun said(text: String) = add(Entry.Said(++last, text.trim()))

    fun reply(text: String, language: String, photo: Uri? = null, failed: Boolean = false, kept: Boolean = false) =
        add(Entry.Reply(++last, text, language, photo, failed = failed, kept = kept))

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

/** What was asked and answered, oldest first, for a server that has forgotten it. Problems on the way were never part of it. */
fun List<Entry>.asked(most: Int = 6): List<Pair<String, String>> {
    val pairs = mutableListOf<Pair<String, String>>()
    var said: String? = null
    for (entry in this) when (entry) {
        is Entry.Said -> said = entry.text
        is Entry.Reply -> if (!entry.problem && said != null) {
            // The reason may be gone by the next try, but the model would go on repeating it.
            pairs += said to if (entry.failed) "That did not work this time." else if (entry.kept) "I told you." else entry.text
            said = null
        }
        is Entry.Task -> Unit
    }
    return pairs.takeLast(most)
}

/** Keeps the chat in a file in the app's own storage, which other apps cannot read. "New chat" empties it. */
class ChatFile(private val file: File) {
    @Serializable
    private data class Row(
        val id: Long, val kind: String, val text: String = "", val language: String = "", val photo: String? = null, val problem: Boolean = false,
        val steps: List<String> = emptyList(), val status: String = "", val failed: Boolean = false, val kept: Boolean = false,
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun read(photo: (String) -> Uri? = Uri::parse): List<Entry> = try {
        json.decodeFromString<List<Row>>(file.readText()).map { row ->
            when (row.kind) {
                "said" -> Entry.Said(row.id, row.text)
                "reply" -> Entry.Reply(row.id, row.text, row.language, row.photo?.let(photo), row.problem, failed = row.failed, kept = row.kept)
                else -> {
                    val status = Entry.Status.valueOf(row.status)
                    // Whatever was running when the app closed is not running any more.
                    Entry.Task(row.id, row.kind == "lesson", row.steps, if (status == Entry.Status.Running) Entry.Status.Stopped else status)
                }
            }
        }
    } catch (e: java.io.IOException) {
        emptyList() // there is none yet
    } catch (e: IllegalArgumentException) {
        emptyList() // half written, or from another version
    }

    fun write(entries: List<Entry>) {
        if (entries.isEmpty()) {
            file.delete()
            return
        }
        val rows = entries.map {
            when (it) {
                is Entry.Said -> Row(it.id, "said", it.text)
                is Entry.Reply -> Row(it.id, "reply", it.text, it.language, it.photo?.toString(), it.problem, failed = it.failed, kept = it.kept)
                is Entry.Task -> Row(it.id, if (it.teaching) "lesson" else "task", steps = it.steps, status = it.status.name)
            }
        }
        val whole = File(file.path + ".new")
        whole.writeText(json.encodeToString(rows))
        if (!whole.renameTo(file)) whole.delete()
    }
}
