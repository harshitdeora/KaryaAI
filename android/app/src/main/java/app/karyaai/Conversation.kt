package app.karyaai

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** One entry in the chat, oldest first. */
sealed interface Entry {
    val id: Long

    /** What the user said or typed. [file] is the name of a file that went with it, empty for a picture. [picture] is the path of our small copy. */
    data class Said(override val id: Long, val text: String, val file: String? = null, val picture: String? = null) : Entry

    /**
     * What KaryaAI answered. [retry] is the request to send again, if this is about a problem on the way. [failed]: it tried, and could not.
     * [allow]: it only needs a permission, and [retry] asks for that again.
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
        val allow: Boolean = false,
    ) : Entry

    /** A task in other apps, with the steps so far. */
    data class Task(override val id: Long, val steps: List<String> = emptyList(), val status: Status = Status.Running) : Entry

    enum class Status { Running, Done, Stopped, Unfinished }
}

/** One conversation, as it is saved. */
data class Chat(val id: String = UUID.randomUUID().toString(), val entries: List<Entry> = emptyList())

/** The chat on the home screen. It starts with the one that was [saved] last, or with a new one. */
class Conversation(saved: Chat = Chat()) {
    private val _now = MutableStateFlow(saved)

    /** The open chat. Its number and its entries change together, so that one chat is never saved as another. */
    val now: StateFlow<Chat> = _now
    private var last = saved.entries.maxOfOrNull { it.id } ?: 0L

    fun said(text: String, file: String? = null, picture: String? = null) = add(Entry.Said(++last, text.trim(), file, picture))

    fun reply(text: String, language: String, photo: Uri? = null, failed: Boolean = false, kept: Boolean = false) =
        add(Entry.Reply(++last, text, language, photo, failed = failed, kept = kept))

    fun problem(text: String, language: String, retry: String? = null, allow: Boolean = false) = add(Entry.Reply(++last, text, language, problem = true, retry = retry, allow = allow))

    fun startTask() = add(Entry.Task(++last))

    fun step(text: String) = onTask { if (text.isBlank() || it.steps.lastOrNull() == text) it else it.copy(steps = it.steps + text) }

    fun endTask(status: Entry.Status) = onTask { it.copy(status = status) }

    /** Go on with another chat, or start a new one. */
    fun open(chat: Chat = Chat()) {
        last = maxOf(last, chat.entries.maxOfOrNull { it.id } ?: 0L)
        _now.value = chat
    }

    private fun change(entries: (List<Entry>) -> List<Entry>) = _now.update { it.copy(entries = entries(it.entries)) }

    private fun add(entry: Entry) = change { (it + entry).takeLast(MAX) }

    /** Only the task that is still running can change. */
    private fun onTask(change: (Entry.Task) -> Entry.Task) = change { all ->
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

/** Keeps one chat in a file in the app's own storage, which other apps cannot read. */
class ChatFile(private val file: File) {
    @Serializable
    private data class Row(
        val id: Long, val kind: String, val text: String = "", val language: String = "", val photo: String? = null, val problem: Boolean = false,
        val steps: List<String> = emptyList(), val status: String = "", val failed: Boolean = false, val kept: Boolean = false, val allow: Boolean = false,
        val file: String? = null, val picture: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun read(photo: (String) -> Uri? = Uri::parse): List<Entry> = try {
        json.decodeFromString<List<Row>>(file.readText()).map { row ->
            when (row.kind) {
                "said" -> Entry.Said(row.id, row.text, row.file, row.picture)
                "reply" -> Entry.Reply(row.id, row.text, row.language, row.photo?.let(photo), row.problem, failed = row.failed, kept = row.kept, allow = row.allow)
                else -> {
                    val status = Entry.Status.valueOf(row.status)
                    // Whatever was running when the app closed is not running any more.
                    Entry.Task(row.id, row.steps, if (status == Entry.Status.Running) Entry.Status.Stopped else status)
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
                is Entry.Said -> Row(it.id, "said", it.text, file = it.file, picture = it.picture)
                is Entry.Reply -> Row(it.id, "reply", it.text, it.language, it.photo?.toString(), it.problem, failed = it.failed, kept = it.kept, allow = it.allow)
                is Entry.Task -> Row(it.id, "task", steps = it.steps, status = it.status.name)
            }
        }
        val whole = File(file.path + ".new")
        whole.writeText(json.encodeToString(rows))
        if (!whole.renameTo(file)) whole.delete()
    }
}

/** One saved chat in the list. [at]: when it was last used. */
data class ChatInfo(val id: String, val title: String, val at: Long)

/** All chats, one file each. They stay on this phone until the user deletes them. Files are slow, so not for the main thread. */
class Chats(private val folder: File, private val photo: (String) -> Uri? = Uri::parse) {
    private val _list = MutableStateFlow<List<ChatInfo>>(emptyList())

    /** The newest first. */
    val list: StateFlow<List<ChatInfo>> = _list
    private var written: Chat? = null

    /** The only chat of earlier versions was a file of its own. */
    fun adopt(old: File) {
        if (old.exists() && folder.apply { mkdirs() }.exists()) old.renameTo(file(UUID.randomUUID().toString()))
    }

    /** The chat to go on with after the app was closed, if that was not long ago. */
    fun recent(within: Long, now: Long = System.currentTimeMillis()): Chat? =
        files().maxByOrNull { it.lastModified() }?.takeIf { now - it.lastModified() < within }?.let { read(it.nameWithoutExtension) }?.takeIf { it.entries.isNotEmpty() }

    @Synchronized fun load() {
        _list.value = files().mapNotNull { info(it.nameWithoutExtension, ChatFile(it).read(photo), it.lastModified()) }.sortedByDescending { it.at }
    }

    @Synchronized fun read(id: String): Chat = Chat(id, ChatFile(file(id)).read(photo)).also { written = it }

    @Synchronized fun write(chat: Chat) {
        // Only looking at an old chat does not make it a new one.
        if (chat == written || chat.entries.isEmpty()) return
        folder.mkdirs()
        ChatFile(file(chat.id)).write(chat.entries)
        written = chat
        val info = info(chat.id, chat.entries, file(chat.id).lastModified()) ?: return
        _list.update { all -> (listOf(info) + all.filter { it.id != chat.id }).sortedByDescending { it.at } }
    }

    @Synchronized fun delete(id: String) {
        for (entry in ChatFile(file(id)).read(photo)) if (entry is Entry.Said) entry.picture?.let { File(it).delete() }
        file(id).delete()
        _list.update { all -> all.filter { it.id != id } }
    }

    @Synchronized fun deleteAll() {
        folder.deleteRecursively()
        _list.value = emptyList()
    }

    private fun files() = folder.listFiles { it: File -> it.extension == "json" }.orEmpty()
    private fun file(id: String) = File(folder, "$id.json")

    private fun info(id: String, entries: List<Entry>, at: Long): ChatInfo? {
        val first = entries.firstNotNullOfOrNull { entry -> (entry as? Entry.Said)?.let { it.text.ifBlank { it.file } } }
            ?: entries.firstNotNullOfOrNull { (it as? Entry.Reply)?.text } ?: return null
        return ChatInfo(id, first.lineSequence().first().take(80), at)
    }
}
