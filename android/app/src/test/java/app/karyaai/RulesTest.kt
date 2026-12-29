package app.karyaai

import app.karyaai.phone.Found
import app.karyaai.phone.Names
import app.karyaai.phone.bestApp
import app.karyaai.phone.bestMatches
import app.karyaai.phone.nextTextSize
import app.karyaai.phone.pickClock
import app.karyaai.phone.sameApp
import app.karyaai.screen.Guard
import app.karyaai.screen.Guard.Facts
import app.karyaai.screen.mostlySame
import app.karyaai.screen.OverlayState
import app.karyaai.screen.FormPage
import app.karyaai.screen.performOnce
import app.karyaai.screen.safeFormStep
import app.karyaai.screen.contextualFieldLabel
import app.karyaai.net.ActStep
import app.karyaai.net.FormProgress
import app.karyaai.ui.Lesson
import app.karyaai.voice.SpeechDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardTest {
    private fun field(text: String) = Facts(text, isPassword = false, isField = true)

    @Test fun `payment and bank apps are private`() {
        for (app in listOf(
            "com.phonepe.app", "com.phonepe.app.business", "net.one97.paytm", "com.paytm.business",
            "com.google.android.apps.nbu.paisa.user", "in.org.npci.upiapp", "com.somebank.mobile",
            "in.co.unionbank", "com.samsung.android.spay", "com.axis.mobile",
            "com.google.android.apps.walletnfcrel", "com.Version1", "com.nextbillion.groww", "com.zerodha.kite3", "com.bharatpe.app",
        ))
            assertTrue(app, Guard.isMoneyApp(app))
    }

    @Test fun `of two clocks the one with the alarms opens`() {
        val both = listOf("google.clock", "oneplus.clock")
        assertEquals("oneplus.clock", sameApp("google.clock", both, both, null, "oneplus.clock"))
        assertEquals("oneplus.clock", sameApp("google.clock", both, both, "oneplus.clock", "google.clock"))
        assertEquals("google.clock", sameApp("google.clock", both, both, "some.calendar", null))
        assertEquals("google.clock", sameApp("google.clock", listOf("google.clock"), both, null, "oneplus.clock")) // called something else
        assertEquals("whatsapp", sameApp("whatsapp", listOf("whatsapp"), both, "oneplus.clock", null))
    }

    @Test fun `ordinary apps are not`() {
        for (app in listOf("com.whatsapp", "com.android.settings", "com.google.android.youtube", "com.google.android.deskclock", "com.android.vending"))
            assertFalse(app, Guard.isMoneyApp(app))
    }

    @Test fun `secret boxes make any screen private`() {
        for (f in listOf(
            field("Enter OTP"), field("UPI PIN"), field("4 digit mpin"), field("CVV"),
            field("पासवर्ड"), field("पिन डालें"), field("கடவுச்சொல்"), field("ওটিপি"), field("పాస్‌వర్డ్"),
            field("பின்"), field("உங்கள் UPI பின்னை உள்ளிடவும்"), field("4 இலக்க பின் எண்"), field("പിൻ നൽകുക"),
            Facts("", true, true),
        ))
            assertTrue(f.text, Guard.isPrivate("com.example", listOf(f)))
    }

    @Test fun `ordinary boxes do not`() {
        for (f in listOf(field("Search"), field("PIN code"), field("पिन कोड"), field("পিন কোড"), field("பின் கோடு"), field("பின்னூட்டம்"), field("பின்தொடர்பவர்கள்"), field("പിൻ കോഡ്"), field("പിൻവലിക്കാനുള്ള കാരണം"), field("Message"), field("Shopping list"), Facts("Forgot password?", false, false)))
            assertFalse(f.text, Guard.isPrivate("com.example", listOf(f)))
    }
}

class DoModeGuardTest {
    @Test fun `number keys under a secret title are private`() {
        val keys = ('0'..'9').map { it.toString() }
        assertTrue(Guard.isSecretKeypad(keys + "Enter UPI PIN"))
        assertFalse(Guard.isSecretKeypad(keys + "Calculator"))
        assertFalse(Guard.isSecretKeypad(listOf("Never share your OTP", "Send")))
    }

    @Test fun `codes in messages are hidden, ordinary numbers are not`() {
        assertEquals("Your OTP is ••••. Do not share.", Guard.mask("Your OTP is 482913. Do not share."))
        assertEquals("•••• आपका ओटीपी है", Guard.mask("4829 आपका ओटीपी है"))
        assertEquals("আপনার ওটিপি ••••", Guard.mask("আপনার ওটিপি 482913"))
        assertEquals("Card •••• saved", Guard.mask("Card 4111 1111 1111 1111 saved"))
        for (plain in listOf("Meet at 7:30", "Call 98765 43210", "128 GB used", "Alarm 06:00")) assertEquals(plain, Guard.mask(plain))
    }

    @Test fun `pay buttons are never pressed`() {
        for (label in listOf("Pay ₹299", "Buy now", "Place order", "भुगतान करें", "Proceed to pay", "பணம் செலுத்து", "টাকা পাঠান", "చెల్లించండి")) assertTrue(label, Guard.isPayButton(label))
        for (label in listOf("Send", "Display", "Payment history", "Rahul\nPlease pay me back", "Play")) assertFalse(label, Guard.isPayButton(label))
    }
}

class SameScreenTest {
    private val sound = listOf("Navigate up", "Ring", "Vibrate", "Ringtone", "Alarm")

    @Test fun `a screen that moved or updated is the same one`() {
        assertTrue(mostlySame(sound, listOf("Navigate up", "Ringtone", "Alarm", "More sounds")))
        assertTrue(mostlySame(sound, sound))
    }

    @Test fun `a new screen is not`() {
        assertFalse(mostlySame(sound, listOf("Navigate up", "Marimba", "Chimes", "Bells")))
        assertFalse(mostlySame(sound, emptyList()))
        assertFalse(mostlySame(emptyList(), sound))
    }
}

class ConversationTest {
    private val chat = Conversation()

    @Test fun `steps go to the running task only`() {
        chat.said("dark mode on karo")
        chat.startTask()
        chat.step("Display")
        chat.step("Display") // the same step again is not news
        chat.step("")
        chat.reply("Which one?", "en-IN")
        chat.step("Dark theme")
        chat.endTask(Entry.Status.Done)
        chat.step("too late")
        chat.endTask(Entry.Status.Stopped)
        val task = chat.now.value.entries[1] as Entry.Task
        assertEquals(listOf("Display", "Dark theme"), task.steps)
        assertEquals(Entry.Status.Done, task.status)
    }

    @Test fun `every entry has its own id, also after a new chat`() {
        chat.said("one")
        chat.reply("two", "en-IN")
        val before = chat.now.value.entries.map { it.id }
        chat.open()
        assertTrue(chat.now.value.entries.isEmpty())
        chat.said("three")
        assertEquals(3, (before + chat.now.value.entries.map { it.id }).toSet().size)
    }
}

class NamesTest {
    @Test fun `a second spelling must be the same name`() {
        // What Android makes of these names in English letters.
        val latin = mapOf("राहुल" to "rahula", "रवि" to "ravi", "दीपक" to "dipaka", "सीता" to "sita", "विजय" to "vijaya", "शीतल" to "sitala")
        fun same(a: String, b: String) = Names.sameSound(a, b) { latin[it] ?: it }
        for ((a, b) in listOf("राहुल" to "Rahul", "Deepak" to "दीपक", "सीता" to "Seeta", "Vijay" to "विजय", "Sheetal" to "शीतल")) assertTrue(a, same(a, b))
        for ((a, b) in listOf("राहुल" to "Ravi", "राहुल" to "रवि", "Rahul" to "", "Sita" to "राहुल")) assertFalse(a, same(a, b))
    }

    @Test fun `only the chat with oneself is marked as one's own`() {
        for (own in listOf("Asha Devi (You)", "Asha (you)", "\u200eAsha\u200e (You)", "आशा (आप)", "ஆஷா (நீங்கள்)")) assertTrue(own, Names.isOwnChat(own))
        for (other in listOf("Asha Devi", "You", "Your Dentist", "You Mobile Shop", "Asha (Youth club)", "Asha (You) Office", "")) assertFalse(other, Names.isOwnChat(other))
    }

    private val plain: (String) -> String = { it }
    private fun match(a: String, b: String) = Names.compare(a, b, plain)

    @Test fun `spelling differences still match`() {
        assertEquals(Names.Match.Exact, match("Rahul", "Raahul"))
        assertEquals(Names.Match.Exact, match("rahul", "RAHULA"))
    }

    @Test fun `a first name only partly matches a full name`() {
        assertEquals(Names.Match.Partial, match("Rahul", "Rahul Sharma"))
        assertEquals(Names.Match.None, match("Rahul Sharma", "Rahul"))
    }

    @Test fun `different people do not match`() {
        assertEquals(Names.Match.None, match("Rahul", "Rohit"))
        assertEquals(Names.Match.None, match("Rahul", ""))
        assertNotEquals(Names.Match.Exact, match("Ram", "Ramesh"))
    }

    @Test fun `the same contact is chosen whichever spelling was heard`() {
        val sharma = Found("Rahul Sharma", "Rahul", Names.Match.Partial)
        val office = Found("Rahul Office", "Rahul", Names.Match.Partial)
        val hindi = Found("राहुल", "राहुल", Names.Match.Exact)
        assertEquals(listOf(hindi), bestMatches(listOf(sharma, office, hindi)))
        assertEquals(listOf(hindi), bestMatches(listOf(hindi, sharma, office)))
        assertEquals(listOf(sharma, office), bestMatches(listOf(sharma, office, sharma)))
        assertTrue(bestMatches(emptyList()).isEmpty())
    }
}

class PhoneTest {
    private val apps = listOf(
        "WhatsApp Business" to "com.whatsapp.w4b", "WhatsApp" to "com.whatsapp", "सेटिंग" to "com.android.settings",
        "Photos" to "com.google.android.apps.photos", "YouTube Music" to "com.google.android.apps.youtube.music", "Phone" to "com.android.dialer",
    )

    @Test fun `finds the app that was meant`() {
        assertEquals(1, bestApp("whatsapp", apps))
        assertEquals(2, bestApp("Settings", apps))
        assertEquals(3, bestApp("photos", apps))
        assertEquals(5, bestApp("Phone", apps))
    }

    @Test fun `does not open something else instead`() {
        assertNull(bestApp("PhonePe", apps))
        assertNull(bestApp("Telegram", apps))
        assertNull(bestApp("", apps))
    }

    @Test fun `text size moves by a step you can see and stops at the end`() {
        assertEquals(1.15f, nextTextSize(1f, "larger", 2f))
        assertEquals(1.3f, nextTextSize(1.15f, "larger", 2f))
        assertEquals(2f, nextTextSize(2f, "larger", 2f))
        assertEquals(1.5f, nextTextSize(1.5f, "larger", 1.5f))
        assertEquals(1f, nextTextSize(1.15f, "smaller", 2f))
        assertEquals(0.85f, nextTextSize(0.85f, "smaller", 2f))
        assertEquals(1f, nextTextSize(1.8f, "default", 2f))
    }
}

class SpeechDetectorTest {
    private fun feed(d: SpeechDetector, ms: Int, loudness: Float): Boolean = (1..ms / 40).any { d.hear(loudness) }

    @Test fun `stops after the speaker does`() {
        val d = SpeechDetector(40)
        assertFalse(feed(d, 600, 80f))
        assertFalse(feed(d, 1500, 3000f))
        assertFalse("a short pause is not the end", feed(d, 800, 80f))
        assertFalse(feed(d, 800, 3000f))
        assertTrue(feed(d, 1400, 80f))
        assertTrue(d.spoke)
    }

    @Test fun `noise behind the user does not keep it listening`() {
        val tv = SpeechDetector(40)
        feed(tv, 600, 80f)
        repeat(6) { feed(tv, 240, 5000f); feed(tv, 80, 300f) }
        assertTrue("people talking far away", (1..12).any { feed(tv, 160, 600f) || feed(tv, 80, 100f) })
        assertTrue(tv.spoke)

        val fan = SpeechDetector(40)
        feed(fan, 400, 80f)
        repeat(5) { feed(fan, 240, 5000f); feed(fan, 80, 300f) }
        assertTrue("a fan that was turned on while they spoke", feed(fan, 4000, 1500f))
    }

    @Test fun `someone who starts softly is still heard to the end`() {
        val d = SpeechDetector(40)
        feed(d, 600, 80f)
        assertFalse((1..8).any { feed(d, 240, 900f) || feed(d, 80, 200f) || feed(d, 200, 2500f) || feed(d, 120, 150f) })
    }

    @Test fun `gives up when nobody speaks`() {
        val d = SpeechDetector(40)
        assertTrue(feed(d, 7000, 80f))
        assertFalse(d.spoke)
    }

    @Test fun `with the mic on by itself it waits longer, and a short bang is nothing`() {
        fun quiet() = SpeechDetector(40, patienceMs = 30_000, endMs = 900, leastMs = 320)
        val nobody = quiet()
        assertFalse(feed(nobody, 29_000, 80f))
        assertTrue(feed(nobody, 1_000, 80f))
        assertFalse(nobody.spoke)
        val door = quiet()
        feed(door, 2_000, 80f)
        feed(door, 240, 6000f)
        feed(door, 2_000, 80f)
        assertFalse(door.spoke)
        val late = quiet()
        feed(late, 20_000, 80f)
        assertFalse("still speaking", feed(late, 1_000, 3000f))
        assertTrue(late.spoke)
        assertTrue(feed(late, 1_000, 80f))
    }

    @Test fun `steady noise and a single click are not speech`() {
        val fan = SpeechDetector(40)
        feed(fan, 7000, 900f)
        assertFalse(fan.spoke)
        val click = SpeechDetector(40)
        feed(click, 400, 80f)
        feed(click, 80, 9000f)
        feed(click, 6600, 80f)
        assertFalse(click.spoke)
    }
}

class PracticeTest {
    @Test fun `only the practice PIN works`() {
        assertEquals(Lesson.Paid, Lesson.Pin.typed("1234"))
        assertEquals(Lesson.PinWrong, Lesson.Pin.typed("9876"))
        assertEquals(Lesson.Paid, Lesson.PinWrong.typed("1234"))
    }

    @Test fun `only the right amount moves on`() {
        assertEquals(Lesson.CheckName, Lesson.Amount.typed("120"))
        assertEquals(Lesson.AmountWrong, Lesson.Amount.typed("1200"))
    }
}

class ClockTest {
    private val two = listOf("com.oneplus.deskclock", "com.google.android.deskclock")

    @Test fun `with two clocks it uses the one the user already uses`() {
        // Android names itself as the default when the user has not chosen one.
        assertEquals(two[1], pickClock(two, "android", two[1], null))
        assertEquals(two[1], pickClock(two, "android", null, two[1]))
        assertEquals(two[0], pickClock(two, two[0], two[1], two[1]))
    }

    @Test fun `it lets the user choose when it cannot tell`() {
        assertNull(pickClock(two, "android", null, null))
        assertNull(pickClock(two, "android", "com.example.calendar", "com.example.removed"))
    }

    @Test fun `a single clock needs no choice`() = assertEquals(two[0], pickClock(two.take(1), "android", null, null))
}


class ScreenSettlingTest {
    @Test fun `settling waits for two equal fresh trees`() = kotlinx.coroutines.runBlocking {
        val snapshots = ArrayDeque(listOf("loading", "ready", "ready"))
        var pauses = 0
        val result = app.karyaai.screen.awaitStableTree("start", { snapshots.removeFirstOrNull() }, { it }, { pauses++ })
        assertEquals("ready", result)
        assertEquals(3, pauses)
    }

    @Test fun `missing capture does not count as a stable comparison`() = kotlinx.coroutines.runBlocking {
        val snapshots = mutableListOf<String?>(null, "start", "ready")
        val result = app.karyaai.screen.awaitStableTree("start", { snapshots.removeAt(0) }, { it }, {})
        assertEquals("ready", result)
    }

    @Test fun `settling returns the last capture after bounded retries`() = kotlinx.coroutines.runBlocking {
        val snapshots = ArrayDeque(listOf("a", "b", "c"))
        val result = app.karyaai.screen.awaitStableTree("start", { snapshots.removeFirstOrNull() }, { it }, {})
        assertEquals("c", result)
    }
}


class ScreenBudgetTest {
    @Test fun `budget keeps actions before descriptive text`() {
        val text = app.karyaai.net.ScreenElement(-1, "x".repeat(100), "text")
        val action = app.karyaai.net.ScreenElement(1, "Send", "button")
        val kept = app.karyaai.screen.budgetScreen(listOf(text, action), maxTokens = 40)
        assertEquals(listOf(action), kept)
    }

    @Test fun `budget drops elements that do not fit`() {
        val action = app.karyaai.net.ScreenElement(1, "x".repeat(100), "button")
        assertTrue(app.karyaai.screen.budgetScreen(listOf(action), maxTokens = 10).isEmpty())
    }
}


class LoopDetectorTest {
    @Test
    fun `an answer from the user is progress, even on the same screen`() {
        val detector = app.karyaai.screen.LoopDetector()
        repeat(6) {
            assertFalse(detector.observe(7))
            assertFalse(detector.observe(7))
            detector.progressed()
        }
    }

    @Test fun `a verified form edit restarts the count on the same screen`() {
        val detector = app.karyaai.screen.LoopDetector()
        assertFalse(detector.observe(7))
        assertFalse(detector.observe(7))
        detector.progressed()
        assertFalse(detector.observe(7))
        assertFalse(detector.observe(7))
        assertTrue(detector.observe(7))
    }

    @Test fun `three successive identical signatures stop`() {
        val detector = app.karyaai.screen.LoopDetector()
        assertFalse(detector.observe(7))
        assertFalse(detector.observe(7))
        assertTrue(detector.observe(7))
    }

    @Test fun `a different signature restarts the count`() {
        val detector = app.karyaai.screen.LoopDetector()
        detector.observe(7)
        detector.observe(7)
        assertFalse(detector.observe(8))
        assertFalse(detector.observe(7))
    }
}

class FormFieldLabelTest {
    @Test fun aHiddenToolbarIsAllowedButASwitchedTabIsNot() {
        val page = FormPage("browser", "Form", 1, "example.test/one")
        assertTrue(page.matches(FormPage("browser", "Form", 1, null)))
        assertFalse(page.matches(FormPage("browser", "Form", 1, "example.test/two")))
        assertFalse(page.matches(FormPage("browser", "Form", 2, null)))
    }

    @Test fun handlesRequiredMarkersAndExplicitLabelLinks() {
        assertEquals("Last name * — Your answer", contextualFieldLabel("Your answer", "*", "Last name"))
        assertEquals("गाँव * — आपका जवाब", contextualFieldLabel("आपका जवाब", "अनिवार्य", "गाँव"))
        assertEquals("Town *", contextualFieldLabel("Your answer", "Other question", linked = "Town *"))
        assertEquals("City *", contextualFieldLabel("City", "Section 1", requiredByApp = true))
        assertEquals("City * — Enter your answer", contextualFieldLabel("Enter your answer", "City", requiredByApp = true))
    }

    @Test fun formOnlyUsesTheMatchingBoxAndNeverSubmits() {
        val edit = ActStep("type", formField = "Last name", text = "Bob", language = "en-IN")
        val label = "Last name Required question — Your answer"
        assertTrue(safeFormStep(edit, "field", label, ""))
        assertFalse(safeFormStep(edit, "field", "First name *", ""))
        assertFalse(safeFormStep(edit, "field", "Last name at birth *", ""))
        assertFalse(safeFormStep(edit, "field", label, "Smith"))
        assertTrue(safeFormStep(edit.copy(confirm = true), "field", label, "Smith"))
        assertFalse(safeFormStep(edit.copy(enter = true), "field", label, ""))
        assertFalse(safeFormStep(edit.copy(status = "tap"), "button", "Submit", ""))
    }

    @Test fun aCorrectionCountsOnceAndClearsThePendingAnswer() {
        val original = FormProgress(filled = listOf("First"), skipped = listOf("Last"), field = "City", answer = "Change Last to Bob")
        val corrected = original.advance("Last").advance("Last")
        assertEquals(FormProgress(filled = listOf("First", "Last")), corrected)
    }

    @Test fun nullSuccessRunsExactlyOnceWithOrWithoutTheFloatingPanel() = kotlinx.coroutines.runBlocking {
        for (overlay in listOf(OverlayState(), null)) {
            var calls = 0
            val result = overlay.performOnce<String?> { calls++; null }
            assertNull(result)
            assertEquals(1, calls)
            assertFalse(overlay?.aside?.value == true)
        }
    }

    @Test fun `generic answer hint retains the preceding question`() {
        assertEquals("Last name Required question — This is a required question", app.karyaai.screen.contextualFieldLabel("This is a required question", "Last name Required question"))
        assertEquals("Search", app.karyaai.screen.contextualFieldLabel("Search", "Last name"))
        assertEquals("Your answer", app.karyaai.screen.contextualFieldLabel("Your answer", null))
        assertEquals("Text box", app.karyaai.screen.fieldHint("", " "))
        assertEquals("Last name Required question — Text box", app.karyaai.screen.contextualFieldLabel("Text box", "Last name Required question"))
        assertEquals("Question", app.karyaai.screen.fieldHint("", "Question"))
    }
}


class ScreenSignatureTest {
    @Test fun `moving the same visible controls changes only the full signature`() {
        val one = app.karyaai.screen.ControlStamp("id/row", "Sound", "Row", "[0,0][100,50]", "off")
        val two = one.copy(bounds = "[0,40][100,90]")
        assertEquals(app.karyaai.screen.contentSignature(listOf(one)), app.karyaai.screen.contentSignature(listOf(two)))
        assertNotEquals(app.karyaai.screen.fullSignature(listOf(one), listOf("Sound"), "settings"),
            app.karyaai.screen.fullSignature(listOf(two), listOf("Sound"), "settings"))
    }
}


class GestureEligibilityTest {
    @Test fun `gesture retry excludes confirmed consequential and protected screens`() {
        assertTrue(app.karyaai.screen.mayOfferGesture("tap", false, false, false, "Display"))
        assertFalse(app.karyaai.screen.mayOfferGesture("tap", true, false, false, "Display"))
        assertFalse(app.karyaai.screen.mayOfferGesture("tap", false, true, false, "Allow"))
        assertFalse(app.karyaai.screen.mayOfferGesture("tap", false, false, true, "Display"))
        assertFalse(app.karyaai.screen.mayOfferGesture("tap", false, false, false, "Send"))
        assertFalse(app.karyaai.screen.mayOfferGesture("tap", false, false, false, "Pay now"))
        assertFalse(app.karyaai.screen.mayOfferGesture("type", false, false, false, "Display"))
        assertTrue(app.karyaai.screen.isSystemDialogPackage("com.google.android.permissioncontroller"))
        assertTrue(app.karyaai.screen.isSystemDialogPackage("com.lbe.security.miui"))
        assertFalse(app.karyaai.screen.isSystemDialogPackage("com.android.settings"))
    }
}


class DisplayBoundsTest {
    @Test fun `offscreen and empty nodes do not overlap display`() {
        assertFalse(app.karyaai.screen.overlapsDisplay(100, 10, 120, 30, 0, 0, 100, 100))
        assertFalse(app.karyaai.screen.overlapsDisplay(20, 20, 20, 30, 0, 0, 100, 100))
        assertTrue(app.karyaai.screen.overlapsDisplay(90, 10, 120, 30, 0, 0, 100, 100))
    }
}

class LaptopLinkTest {
    private val token = "0123456789abcdef0123456789abcdef"

    @Test fun `the code on the laptop is read`() =
        assertEquals(app.karyaai.net.LaptopLink("https://a-b-c.trycloudflare.com", token), app.karyaai.net.laptopLink("karyaai\nhttps://a-b-c.trycloudflare.com\n$token"))

    @Test fun `other codes are not`() {
        for (code in listOf("", "upi://pay?pa=x@upi", "https://a-b-c.trycloudflare.com", "karyaai\nhttp://a.example.com\n$token", "karyaai\nhttps://a.example.com@evil.top\n$token", "karyaai\nhttps://a.example.com\nshort"))
            assertNull(code, app.karyaai.net.laptopLink(code))
    }
}

/** A page that is opening leaves nothing to read for a moment. That once counted as "nothing happened". */
class AwaitChangeTest {
    private fun look(vararg seen: String?, timeout: Long = 200) = kotlinx.coroutines.runBlocking {
        val screens = ArrayDeque(seen.toList())
        app.karyaai.screen.awaitChange({ if (screens.size > 1) screens.removeFirst() else screens.first() }, { it != "before" }, timeout, grace = 1000, everyMs = 1)
    }

    @Test fun `an empty moment is not an answer`() = assertEquals("after", look("before", null, null, "after"))
    @Test fun `a page that opens slowly is waited for`() = assertEquals("after", look(null, null, null, "after", timeout = 1))
    @Test fun `no change is still no change`() = assertEquals("before", look("before", timeout = 20))
    @Test fun `nothing to read at all is told apart`() = assertEquals(null, look(null, timeout = 20))

    @Test fun `a picture and its frame are one thing`() {
        val frame = intArrayOf(0, 100, 200, 300)
        assertTrue(app.karyaai.screen.sameSpot(frame, intArrayOf(10, 110, 190, 290)))
        assertFalse(app.karyaai.screen.sameSpot(frame, intArrayOf(0, 300, 200, 500)))
        assertFalse(app.karyaai.screen.sameSpot(frame, intArrayOf(0, 0, 0, 0)))
    }
}

class HiddenRowTest {
    private fun hides(end: Int?, top: Int) = app.karyaai.screen.hidesRow(end, top, screenWidth = 1080)

    @Test fun `a gap as high as a row means that a row is missing`() {
        // Developer options on a OnePlus: USB debugging is on the screen from 580 to 733, and Android leaves it out.
        assertTrue(hides(end = 580, top = 733))
        assertFalse(hides(end = 733, top = 733))
        assertFalse(hides(end = 480, top = 528)) // the space between two groups
        assertFalse(hides(end = null, top = 900)) // the first row
    }

    @Test fun `a slider is called by its name and not by its value`() {
        assertEquals("Brightness", app.karyaai.screen.sliderName("722,Brightness"))
        assertEquals("Ring volume", app.karyaai.screen.sliderName("Ring volume"))
        assertEquals("12, 34", app.karyaai.screen.sliderName("12, 34")) // no name to be found here
    }

    @Test fun `the server knows the words for a hidden row`() {
        val words = Regex("HIDDEN = \"(.+)\"").find(java.io.File("../../server/karya/operate.py").readText())!!.groupValues[1]
        assertTrue(app.karyaai.screen.HIDDEN_ROW.startsWith(words))
    }
}

class SettingsPagesTest {
    private fun page(start: String) = app.karyaai.phone.SettingsPages.pageOf(start)

    @Test fun `a page of settings is told from settings as a whole and from other apps`() {
        assertEquals("storage", page("Settings: Storage"))
        assertEquals("", page("settings"))
        assertEquals(null, page("WhatsApp"))
        assertEquals(null, page("Camera settings"))
    }

    @Test fun `every page that the server names is known here`() {
        val list = java.io.File("../../server/karya/tools.py").readText().substringAfter("SETTINGS_PAGES = (").substringBefore(")")
        val names = Regex("\"([^\"]+)\"").findAll(list).map { it.groupValues[1] }.toList()
        assertTrue(names.size > 15)
        assertEquals(emptyList<String>(), names.filterNot(app.karyaai.phone.SettingsPages::knows))
    }
}
