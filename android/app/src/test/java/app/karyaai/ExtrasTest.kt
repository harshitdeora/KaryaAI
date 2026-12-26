package app.karyaai

import app.karyaai.net.StudyQuestion
import app.karyaai.net.StudyVerdict
import app.karyaai.phone.Names
import app.karyaai.phone.StudyTest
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

class ChatFileTest {
    @get:Rule val folder = TemporaryFolder()
    private val all = listOf(
        Entry.Said(1, "अलार्म लगाओ"), Entry.Reply(2, "लगा दिया", "hi-IN"), Entry.Reply(3, "No internet", "en-IN", problem = true, retry = "x"),
        Entry.Task(4, false, listOf("“Clock”"), Entry.Status.Done), Entry.Task(5, true, listOf("a", "b"), Entry.Status.Running),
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
        val chat = Conversation(all)
        chat.said("next")
        assertEquals(6, chat.entries.value.last().id)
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
