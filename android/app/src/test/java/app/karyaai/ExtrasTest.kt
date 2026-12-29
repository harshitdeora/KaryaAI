package app.karyaai

import app.karyaai.net.StudyQuestion
import app.karyaai.net.StudyVerdict
import app.karyaai.phone.Names
import app.karyaai.phone.StudyTest
import app.karyaai.phone.otherScript
import app.karyaai.phone.plainText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WhichContactTest {
    private val latin = { s: String -> mapOf("राहुल" to "rahula", "राहुल वर्मा" to "rahula varma", "वर्मा वाले को" to "varma vale ko")[s] ?: s }
    private fun choose(said: String, vararg names: String) = Names.choose(said, names.toList(), latin)

    @Test fun `a button or the whole name is clear`() {
        assertEquals("Rahul", choose("Rahul", "Rahul", "Rahul Verma"))
        assertEquals("Rahul Varma", choose("राहुल वर्मा", "Rahul Varma", "Rahul Sharma"))
        assertEquals("Rahul Varma", choose("varma", "Rahul Varma", "Rahul Sharma"))
    }

    @Test fun `more words than the name are fine`() =
        assertEquals("Rahul Office", choose("Rahul Office wale ko bhejo", "Rahul Office", "Rahul Home"))

    @Test fun `anything unclear picks nobody`() {
        assertNull(choose("Rahul", "Rahul Verma", "Rahul Sharma"))
        assertNull(choose("राहुल", "Rahul Verma", "Rahul Sharma"))
        assertNull(choose("Priya", "Rahul Verma", "Rahul Sharma"))
        assertNull(choose("yes", "Rahul Verma", "Rahul Sharma"))
        assertNull(choose("Rahul Verma and Rahul Sharma", "Rahul Verma", "Rahul Sharma"))
    }
}

class ChatsTest {
    @get:Rule val folder = TemporaryFolder()
    private val chats by lazy { Chats(folder.root.resolve("chats")) { null } }
    private fun chat(id: String, vararg said: String) = Chat(id, said.mapIndexed { i, text -> Entry.Said(i + 1L, text) })
    private fun age(id: String, at: Long) = folder.root.resolve("chats/$id.json").setLastModified(at)

    @Test fun `each chat is kept, with its first words as the title`() {
        chats.write(chat("a", "set an alarm\nfor six", "thanks"))
        chats.write(chat("b", "रिंगटोन कैसे बदलें"))
        chats.write(Chat("empty"))
        assertEquals(setOf("set an alarm", "रिंगटोन कैसे बदलें"), chats.list.value.map { it.title }.toSet())
        val again = Chats(folder.root.resolve("chats")) { null }.apply { load() }
        assertEquals(chats.list.value.toSet(), again.list.value.toSet())
        assertEquals(listOf("set an alarm\nfor six", "thanks"), again.read("a").entries.map { (it as Entry.Said).text })
    }

    @Test fun `looking at an old chat does not move it to the top`() {
        chats.write(chat("old", "first")); chats.write(chat("new", "second"))
        age("old", 1000)
        chats.write(chats.read("old"))
        chats.load()
        assertEquals(listOf("new", "old"), chats.list.value.map { it.id })
    }

    @Test fun `only a chat from a short while ago is gone on with`() {
        assertNull(chats.recent(within = 1000))
        chats.write(chat("a", "hello"))
        age("a", 50_000)
        assertEquals("a", chats.recent(within = 1000, now = 50_500)?.id)
        assertNull(chats.recent(within = 1000, now = 60_000))
    }

    @Test fun `a deleted chat takes its picture with it`() {
        val picture = folder.root.resolve("chats").apply { mkdirs() }.resolve("p.jpg").apply { writeText("x") }
        chats.write(Chat("a", listOf(Entry.Said(1, "what is this", "", picture.path))))
        assertEquals(picture.path, (chats.read("a").entries.single() as Entry.Said).picture)
        chats.write(chat("b", "stays"))
        chats.delete("a")
        assertFalse(picture.exists())
        assertEquals(listOf("b"), chats.list.value.map { it.id })
        chats.deleteAll()
        chats.load()
        assertTrue(chats.list.value.isEmpty())
    }

    @Test fun `the one chat of earlier versions is kept`() {
        val old = folder.root.resolve("chat.json")
        ChatFile(old).write(listOf(Entry.Said(1, "from before")))
        chats.adopt(old)
        chats.load()
        assertEquals("from before", chats.list.value.single().title)
        assertFalse(old.exists())
    }
}

class FileWordsTest {
    @Test fun `a Word file gives its paragraphs and nothing else`() {
        val xml = "<w:body><w:p><w:r><w:t>Rent &amp; bills</w:t></w:r></w:p><w:p><w:r><w:t>Due </w:t></w:r><w:r><w:t>5 Jan</w:t></w:r></w:p></w:body>"
        assertEquals("Rent & bills\nDue 5 Jan", plainText(xml))
    }

    @Test fun `scripts that cannot be read off a picture are known`() {
        assertTrue("தமிழ் বাংলা ಕನ್ನಡ".filter { it != ' ' }.all(::otherScript))
        assertFalse("हिन्दी English 123".any(::otherScript))
    }
}

class ChatFileTest {
    @get:Rule val folder = TemporaryFolder()
    private val all = listOf(
        Entry.Said(1, "अलार्म लगाओ"), Entry.Reply(2, "लगा दिया", "hi-IN"), Entry.Reply(3, "No internet", "en-IN", problem = true, retry = "x"),
        Entry.Task(4, listOf("“Clock”"), Entry.Status.Done), Entry.Task(5, listOf("a", "b"), Entry.Status.Running),
    )

    @Test fun `the chat comes back as it was, without anything still running`() {
        val chat = ChatFile(folder.root.resolve("chat.json"))
        chat.write(all)
        val back = chat.read { null }
        assertEquals(all.take(2), back.take(2))
        assertEquals(all[3], back[3])
        assertNull((back[2] as Entry.Reply).retry) // the request is long gone
        assertEquals(Entry.Status.Stopped, (back[4] as Entry.Task).status)
    }

    @Test fun `a new entry does not reuse an old number`() {
        val chat = Conversation(Chat(entries = all))
        chat.said("next")
        assertEquals(6, chat.now.value.entries.last().id)
    }

    @Test fun `an emptied chat leaves no file, and a broken file is an empty chat`() {
        val file = folder.root.resolve("chat.json")
        val chat = ChatFile(file)
        assertEquals(emptyList<Entry>(), chat.read())
        chat.write(all)
        chat.write(emptyList())
        assertFalse(file.exists())
        file.writeText("[{\"id\":1,\"kind\":\"task\",\"status\":\"Nonsense\"}]")
        assertEquals(emptyList<Entry>(), chat.read())
    }

    @Test fun `the server is told what was answered, not what went wrong`() {
        val more = listOf(Entry.Said(6, "unanswered"), Entry.Said(7, "और?"), Entry.Reply(8, "ठीक है", "hi-IN"), Entry.Said(9, "now"))
        assertEquals(listOf("अलार्म लगाओ" to "लगा दिया", "और?" to "ठीक है"), (all + more).asked())
        assertEquals(listOf("और?" to "ठीक है"), (all + more).asked(most = 1))
        // The model would answer the next try from an old reason, such as a permission that is on by now.
        val failed = listOf(Entry.Said(1, "फॉर्म भरो"), Entry.Reply(2, "स्क्रीन अटक गई", "hi-IN", failed = true))
        assertEquals(listOf("फॉर्म भरो" to "That did not work this time."), failed.asked())
    }
}

class StudyTestTest {
    @Test fun `points add up and the test ends`() {
        var test = StudyTest(List(3) { StudyQuestion("q$it", "a$it") })
        for (verdict in listOf("right", "partly", "wrong")) {
            assertFalse(test.finished)
            test = test.answered(StudyVerdict("x", verdict, "y")).next()
        }
        assertTrue(test.finished)
        assertNull(test.question)
        assertEquals(1.5f, test.points)
    }
}

class SwitcherTest {
    private fun pick(vararg switches: Pair<String, Boolean?>, setting: String = "bluetooth", on: Boolean = true) =
        app.karyaai.screen.Switcher.pick(switches.toList(), setting, on)

    @Test fun `it finds the switch by name, or the only one there`() {
        assertEquals(1, pick("Airplane mode" to false, "Use Bluetooth" to false))
        assertEquals(0, pick("ब्लूटूथ" to false, "Something else" to true))
        assertEquals(0, pick("Wi-Fi" to false, setting = "wifi"))
        assertEquals(0, pick("On" to false))
    }

    @Test fun `it never presses a guess, or what is as wanted already`() {
        assertNull(pick("Airplane mode" to false, "Location" to false))
        assertNull(pick("Bluetooth" to true))
        assertNull(pick())
        assertNull(pick("Hotspot" to false, setting = "hotspot"))
    }
}
