package app.karyaai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import app.karyaai.care.FocusService
import app.karyaai.care.Plan
import app.karyaai.net.ActStep
import app.karyaai.net.Action
import app.karyaai.net.ApiException
import app.karyaai.net.KaryaApi
import app.karyaai.net.Outcome
import app.karyaai.net.PagePart
import app.karyaai.net.Turn
import app.karyaai.phone.PhoneActions
import app.karyaai.phone.PhotoQuery
import app.karyaai.phone.Names
import app.karyaai.phone.WhatsAppSender
import app.karyaai.screen.Guard
import app.karyaai.screen.Guide
import app.karyaai.screen.HERE
import app.karyaai.screen.Answer
import app.karyaai.screen.KaryaService
import app.karyaai.screen.Operator
import app.karyaai.screen.Switcher
import app.karyaai.ui.openAccessSettings
import app.karyaai.ui.text
import app.karyaai.voice.Recorder
import app.karyaai.voice.Speaker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

/** Auto goes by what the user says. The other two are for someone who wants to decide it themselves. */
enum class TaskMode(val wire: String) { Auto("auto"), Do("do"), Teach("teach") }

enum class Phase { Idle, Listening, Thinking, Acting, Speaking, Guiding, Waiting }

/** Problems we explain ourselves, because the server may be the thing that is missing. */
enum class Notice { Offline, NotAllowed, Busy, Server, Mic, NotHeard }

/** A question with Haan and Nahi buttons, or with the choices from the screen. */
data class Card(
    val question: String,
    val photo: Uri? = null,
    val yesNo: Boolean = true,
    val options: List<String> = emptyList(),
)

data class AssistantState(
    val phase: Phase = Phase.Idle,
    val heard: String = "",
    val reply: String = "",
    val card: Card? = null,
    val notice: Notice? = null,
    val mode: TaskMode = TaskMode.Auto,
    val guideQuestions: Boolean = false,
)

/** One conversation, shared by the app's own screen and the floating mic. */
class Assistant(
    private val app: KaryaApp,
    private val prefs: Prefs,
    private val api: KaryaApi,
    private val recorder: Recorder,
    private val speaker: Speaker,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val actions = PhoneActions(app, app.prefs)
    private val whatsApp = WhatsAppSender(app, actions, ::whichContact)

    private val _state = MutableStateFlow(AssistantState())
    val state: StateFlow<AssistantState> = _state
    val level: StateFlow<Float> = recorder.level
    private val saved = ChatFile(File(app.filesDir, "chat.json"))
    val chat = Conversation(saved.read())

    private val _reading = MutableStateFlow<Long?>(null)

    /** The reply being read aloud because the user asked for it. */
    val reading: StateFlow<Long?> = _reading

    val canHear: Boolean get() = recorder.allowed

    private var job: Job? = null
    private var guideQuestionJob: Job? = null
    private var guidePaused = false
    private var guideGoal = ""
    private var guideInstruction = ""
    private var waiting: Action? = null
    private var waitingPhoto: Uri? = null

    /** What the user typed, until the server has it. */
    private var unsent: String? = null

    /** The user is talking, so talk back and listen for the answers. Someone who types gets text, and no mic. */
    private var spoken = true
    private val aloud get() = spoken || prefs.speakAll.value

    /** A task has stopped to ask the user something. */
    private class Question(val text: String, val confirm: Boolean, var typing: Boolean) {
        val answer = CompletableDeferred<Answer>()
        val listen = Channel<Unit>(Channel.CONFLATED)
    }
    private var question: Question? = null

    init {
        speaker.onSilent = { tellProblem(R.string.notice_silent) }
        // Steps come quickly, so wait for a pause before writing.
        @OptIn(FlowPreview::class)
        scope.launch(Dispatchers.IO) { chat.entries.drop(1).debounce(400).collect { runCatching { saved.write(it) } } }
    }

    // -- what the user can do ----------------------------------------------

    /** Choosing the same one again goes back to Auto. */
    fun selectMode(mode: TaskMode) {
        if (_state.value.phase == Phase.Idle || _state.value.phase == Phase.Speaking) _state.update { it.copy(mode = if (it.mode == mode) TaskMode.Auto else mode) }
    }

    /** The one button: talk, finish talking, or stop whatever is happening. */
    fun tapMic() {
        when (_state.value.phase) {
            Phase.Listening -> recorder.finish()
            Phase.Thinking, Phase.Acting, Phase.Guiding, Phase.Waiting -> stop()
            Phase.Idle, Phase.Speaking -> {
                val asked = question
                if (asked == null) {
                    begin(keepWaiting = true) {
                        spoken = true
                        listenAndAnswer()
                    }
                } else {
                    spoken = true
                    asked.typing = false
                    asked.listen.trySend(Unit)
                }
            }
        }
    }

    /** Typed, or picked from the examples. Also answers a question that is waiting. */
    fun submit(text: String) {
        val words = text.trim().ifEmpty { return }
        val asked = question
        when {
            _state.value.guideQuestions -> askGuide(words, voice = false)
            asked != null -> typedAnswer(words, asked.text, asked.confirm) { asked.answer.complete(it) }
            else -> begin {
                spoken = false
                chat.said(words)
                unsent = words
                _state.update { it.copy(heard = words) }
                val turn = ask { turn(null, words, prefs.language.value.speech) }
                unsent = null
                follow(turn.copy(heard = "")) // it is in the chat already
            }
        }
    }

    private fun typedAnswer(words: String, asked: String, confirm: Boolean, done: (Answer) -> Unit) {
        chat.said(words)
        _state.update { it.copy(heard = words) }
        scope.launch {
            // Only a clear yes counts, and the server decides what is clear. If it can't, the question is asked again.
            val yes = if (!confirm) null else try {
                YES_NO[api.heard(asked, text = words).answer]
            } catch (e: IOException) {
                null
            }
            done(Answer(words, yes))
        }
    }

    /** The user would rather type. Turn the mic off, and don't turn it on again by itself. */
    fun preferTyping() {
        spoken = false
        question?.let {
            it.typing = true
            it.listen.trySend(Unit)
        }
        if (_state.value.phase == Phase.Listening) recorder.drop()
    }

    /** Read one reply aloud, or stop reading it. */
    fun read(reply: Entry.Reply) {
        val current = _reading.value
        if (question != null || (current == null && _state.value.phase != Phase.Idle)) return
        _reading.value = null
        job?.cancel()
        _state.update { it.copy(phase = Phase.Idle) }
        if (current == reply.id) return
        _reading.value = reply.id
        _state.update { it.copy(phase = Phase.Speaking) }
        job = scope.launch {
            try {
                if (reply.kept) speaker.phoneVoice(reply.text, reply.language) else speaker.say(reply.text, reply.language)
            } finally {
                if (_reading.value == reply.id) {
                    _reading.value = null
                    _state.update { it.copy(phase = Phase.Idle) }
                }
            }
        }
    }

    /** Forget this conversation, here and on the server. */
    fun newChat() {
        stop()
        chat.clear()
        prefs.newSession()
    }

    /** One of the choices a task offered. */
    fun pick(option: String) {
        val asked = question ?: return
        if (asked.answer.complete(Answer(option))) chat.said(option)
    }

    fun answer(yes: Boolean) {
        val word = app.localized(prefs.language.value).getString(if (yes) R.string.yes else R.string.no)
        question?.let {
            if (it.answer.complete(Answer(if (yes) "yes" else "no", yes))) chat.said(word)
            return
        }
        val action = waiting ?: return
        chat.said(word)
        begin(keepWaiting = true) {
            _state.update { it.copy(card = null) }
            waiting = null
            follow(ask { api.confirm(action.id, yes) })
        }
    }

    fun stop() {
        guideQuestionJob?.cancel()
        guidePaused = false
        _reading.value = null
        job?.cancel()
        forgetQuestion()
        chat.endTask(Entry.Status.Stopped)
        _state.update { AssistantState(mode = it.mode) }
    }

    // -- one exchange --------------------------------------------------------

    /** We can see the screen, or the user can let us again when a task needs it. */
    private val canGuide get() = KaryaService.running.value != null || prefs.pausedFor.value != null || KaryaService.isEnabled(app)

    /** Screen access for a task. If it is off, open the page to turn it on, and go on as soon as it is. */
    private suspend fun access(): KaryaService? {
        KaryaService.running.value?.let { if (it.works()) return it }
        val stuck = KaryaService.isEnabled(app)
        // Someone who never had it on needs our own page first, which explains it.
        if (prefs.pausedFor.value == null && !stuck) app.navigator.open(app, Route.Setup) else openAccessSettings(app, stuck)
        _state.update { it.copy(phase = Phase.Waiting) }
        // Ask whether it works, not whether it is a new one: after an update Android can bring the same one back.
        val service = withTimeoutOrNull(180_000) {
            var live: KaryaService? = null
            while (live == null) {
                delay(300)
                live = KaryaService.running.value?.takeIf { it.works() }
            }
            live
        }
        _state.update { it.copy(phase = Phase.Acting) }
        return service
    }

    /** The language they last spoke or typed in, with the app's language at that time. */
    private var tongue: Pair<AppLanguage, AppLanguage>? = null

    /** Someone who talks to us in Hindi is asked in Hindi, even if the app's own text is in English. */
    private val talking: AppLanguage
        get() = prefs.language.value.let { chosen -> tongue?.takeIf { it.first == chosen }?.second ?: chosen }

    /** This app's text, in the language of the conversation. */
    private fun words() = app.localized(talking)

    private fun begin(keepWaiting: Boolean = false, block: suspend () -> Unit) {
        _reading.value = null
        job?.cancel()
        unsent = null
        chat.endTask(Entry.Status.Stopped)
        _state.update { it.copy(phase = Phase.Thinking, notice = null, reply = "", heard = "", card = if (keepWaiting) it.card else null) }
        job = scope.launch {
            try {
                block()
                _state.update { it.copy(phase = Phase.Idle) }
            } catch (e: CancellationException) {
                throw e // whoever cancelled us has already set the new state
            } catch (e: ApiException) {
                fail(
                    when (e.kind) {
                        ApiException.Kind.Offline -> Notice.Offline
                        ApiException.Kind.NotAllowed -> Notice.NotAllowed
                        ApiException.Kind.Busy -> Notice.Busy
                        ApiException.Kind.Server -> Notice.Server
                    },
                )
            } catch (e: IOException) {
                fail(Notice.Server)
            } catch (e: IllegalStateException) {
                fail(Notice.Mic)
            }
        }
    }

    private fun fail(notice: Notice) {
        forgetQuestion()
        _state.update { AssistantState(heard = it.heard, notice = notice, mode = it.mode) }
        chat.endTask(Entry.Status.Unfinished)
        tellProblem(notice.text(), retry = unsent)
        if (!aloud) return
        // Someone who cannot read well needs to hear this too. The server may be what is missing,
        // so the phone's own voice says it.
        val language = talking
        job = scope.launch { speaker.phoneVoice(app.localized(language).getString(notice.text()), language.speech) }
    }

    private fun tellProblem(text: Int, retry: String? = null) = chat.problem(words().getString(text), talking.speech, retry)

    private fun notHeard() {
        if (recorder.dropped) return // They turned the mic off themselves.
        _state.update { it.copy(notice = Notice.NotHeard) }
        tellProblem(Notice.NotHeard.text())
    }

    private fun forgetQuestion() {
        waiting = null
        waitingPhoto = null
    }

    private suspend fun listenAndAnswer() {
        if (!recorder.allowed) {
            app.navigator.open(app, Route.Setup)
            return
        }
        val speech = listen()
        if (speech == null) {
            notHeard()
            return
        }
        val turn = ask { turn(speech, null, prefs.language.value.speech) }
        if (turn.heard.isNotBlank()) {
            // It may have been the answer to a question whose buttons are still showing.
            waiting = null
            _state.update { it.copy(card = null) }
        }
        follow(turn)
    }

    private suspend fun listen(): ByteArray? {
        _state.update { it.copy(phase = Phase.Listening) }
        return recorder.record()
    }

    private suspend fun turn(wav: ByteArray?, text: String?, language: String): Turn =
        api.turn(wav, text, language, canGuide, aloud, _state.value.mode.wire, chat.entries.value.asked())
            .also { turn -> AppLanguage.entries.firstOrNull { it.speech == turn.language }?.let { tongue = prefs.language.value to it } }

    private suspend fun ask(call: suspend () -> Turn): Turn {
        _state.update { it.copy(phase = Phase.Thinking) }
        return call()
    }

    /** Carry a conversation through its actions until it needs the user again. */
    private suspend fun follow(first: Turn) {
        var turn = first
        var acted = false
        var failed = false
        while (true) {
            if (turn.heard.isNotBlank()) {
                chat.said(turn.heard)
                _state.update { it.copy(heard = turn.heard) }
            }
            val action = turn.action
            val confirm = turn.confirm
            when {
                confirm != null -> {
                    val problem = prepare(confirm, turn)
                    if (problem != null) {
                        failed = problem.status == "error"
                        turn = ask { api.result(confirm.id, problem) }
                        continue
                    }
                    speak(turn)
                    // Listen once for a spoken yes or no. The buttons stay until there is an answer.
                    val speech = if (spoken && recorder.allowed) listen() else null
                    if (speech == null) return
                    val answer = ask { turn(speech, null, turn.language) }
                    if (answer.heard.isBlank()) return // only noise, so the question still stands
                    turn = answer
                    // The server has now either accepted, cancelled or replaced the question.
                    waiting = null
                    _state.update { it.copy(card = null) }
                }
                action != null -> {
                    _state.update { it.copy(phase = if (action.tool == "guide") Phase.Guiding else Phase.Acting, reply = "", card = null) }
                    val outcome = run(action)
                    acted = true
                    failed = outcome.status == "error"
                    turn = ask { api.result(action.id, outcome) }
                }
                else -> {
                    if (turn.reply.isBlank()) {
                        if (turn.heard.isBlank() && !acted) notHeard() // after something was read out, there is nothing to add
                        return
                    }
                    chat.reply(turn.reply, turn.language, failed = failed)
                    failed = false
                    speak(turn)
                    if (!(turn.asks || turn.reply.trimEnd().endsWith("?")) || !spoken || !recorder.allowed) return
                    // KaryaAI asked something, so listen for the answer without another tap.
                    val speech = listen() ?: return
                    turn = ask { turn(speech, null, turn.language) }
                }
            }
        }
    }

    private suspend fun speak(turn: Turn) {
        _state.update { it.copy(phase = if (aloud) Phase.Speaking else it.phase, reply = turn.reply) }
        if (aloud) speaker.play(turn.speech, turn.reply, turn.language)
    }

    // -- actions ---------------------------------------------------------------

    /** Get an action ready to show with its question. Returns a problem if it cannot be done at all. */
    private suspend fun prepare(action: Action, turn: Turn): Outcome? {
        waitingPhoto = null
        if (action.tool == "send_whatsapp_photo") {
            access() ?: return noAccess()
            photoProblem()?.let { return it }
            val photo = app.photos.find(action.photoQuery(), patienceMs = 15_000).firstOrNull() // only one can be sent, so look longer
            waitingPhoto = (photo ?: return noPhoto()).uri
        }
        waiting = action
        chat.reply(turn.reply, turn.language, waitingPhoto)
        _state.update { it.copy(card = Card(turn.reply, waitingPhoto), reply = turn.reply) }
        return null
    }

    private suspend fun run(action: Action): Outcome = when (action.tool) {
        "set_text_size" -> actions.setTextSize(action.text("level"))
        "set_alarm" -> actions.setAlarm(action.number("hour") ?: -1, action.number("minute") ?: -1, action.text("label"))
        "set_timer" -> actions.setTimer(action.number("seconds") ?: -1)
        "open_system_setting" -> switch(action.text("setting"), action.text("direction"))
        "set_brightness" -> actions.setBrightness(action.number("percent") ?: -1)
        "open_app" -> actions.openApp(action.text("app_name"))
        "send_whatsapp_photo" -> {
            val service = access()
            val photo = waitingPhoto
            if (service == null || photo == null) Outcome.failed("screen access is off") else {
                val name = action.text("contact_name")
                val other = action.text("other_spelling").takeIf { Names.sameSound(name, it) }
                whatsApp.send(service, photo, listOfNotNull(name, other).distinct())
            }
        }
        "find_photo" -> photoProblem() ?: run {
            app.navigator.open(app, Route.Photos)
            val found = app.photos.find(action.photoQuery(), patienceMs = 5_000)
            val more = if (app.photos.state.value.searching) " so far. Older photos are still being looked at, and more may appear on the screen" else ""
            if (found.isEmpty()) noPhoto() else Outcome.shown("${found.size} matching photos$more")
        }
        "practice_upi" -> {
            app.navigator.open(app, Route.Practice)
            Outcome.shown("the UPI practice screen, with pretend money")
        }
        "check_message" -> {
            app.navigator.open(app, Route.Check())
            Outcome.shown("the message check screen; the user should paste the message there")
        }
        "read_screen" -> readScreen(explain = action.text("how") == "explain")
        "read_page" -> {
            app.navigator.open(app, Route.Page)
            Outcome.shown("the screen where the user takes a picture of a page, or pastes text, to have it read aloud, explained, or be asked questions about it")
        }
        "care_reminder" -> remind(action.text("kind"), action.text("turn") == "on", action.number("every_minutes") ?: 0, action.text("bedtime"))
        "limit_app" -> limit(action.text("app_name"), action.number("minutes_a_day") ?: -1)
        "start_focus" -> focus(action.number("minutes") ?: -1)
        "my_day" -> myDay(action.text("what"))
        "open_site" -> if (actions.openSite(action.text("url"))) Outcome("opened_site", detail = "the official website of ${action.text("name")}") else Outcome.failed("no browser opened the website")
        "guide" -> teach(action.text("goal"), action.text("app"))
        "use_phone" -> operate(action.text("goal"), action.text("app"))
        else -> Outcome.failed("this version of the app cannot do that")
    }

    // -- looking after the user ---------------------------------------------

    private fun remind(kind: String, on: Boolean, every: Int, bedtime: String): Outcome {
        app.care.change { p: Plan ->
            when (kind) {
                "water" -> p.copy(water = on, waterEvery = if (every > 0) every.coerceAtLeast(15) else p.waterEvery)
                "break" -> p.copy(breaks = on, breakAfter = if (every > 0) every.coerceAtLeast(10) else p.breakAfter)
                else -> p.copy(sleep = on, bedtime = minuteOfDay(bedtime) ?: p.bedtime)
            }
        }
        if (!on) return Outcome.done("turned the $kind reminders off")
        val now = app.care.plan.value
        val what = when (kind) {
            "water" -> "a reminder to drink water every ${now.waterEvery} minutes, from 8 in the morning to 10 at night"
            "break" -> "a reminder to rest after ${now.breakAfter} minutes on the phone without a break"
            else -> "a reminder to put the phone away if it is used after ${"%02d:%02d".format(now.bedtime / 60, now.bedtime % 60)}"
        }
        return careProblem(watching = kind != "water") ?: Outcome.done("turned on $what")
    }

    private fun limit(name: String, minutes: Int): Outcome {
        if (minutes < 0) return Outcome.failed("the number of minutes is missing")
        val found = actions.appNamed(name) ?: return Outcome.failed("there is no app called $name on this phone")
        app.care.setLimit(found, minutes)
        if (minutes == 0) return Outcome.done("took the time limit off ${found.label}")
        return careProblem(watching = true)
            ?: Outcome.done("set $minutes minutes a day for ${found.label}. You will tell them when the time is up, but you do not block the app")
    }

    private suspend fun focus(minutes: Int): Outcome {
        if (minutes == 0) {
            if (app.care.focusUntil.value == 0L) return Outcome.done("no focus session was running")
            FocusService.stop(app)
            return Outcome.done("ended the focus session; say only that it has ended")
        }
        if (minutes < 0) return Outcome.failed("the number of minutes is missing")
        careProblem(watching = false)?.let { return it }
        // Without this it is only a countdown. That is still worth starting.
        val watching = app.care.usage.allowed
        if (!watching) app.navigator.open(app, Route.Care)
        if (!FocusService.start(app, minutes)) {
            app.navigator.open(app, Route.Care) // Android starts it only while a screen of ours is open
            delay(1200)
            if (!FocusService.start(app, minutes)) return Outcome.failed("the phone did not let the focus session start")
        }
        return Outcome.done(
            if (watching) "started $minutes minutes of focus. If they open a distracting app, you will call them back"
            else "started a countdown of $minutes minutes. To be called back from distracting apps, they must turn on usage access, on the page now open",
        )
    }

    /** What is still missing for a reminder to come. The plan itself is already saved. */
    private fun careProblem(watching: Boolean): Outcome? {
        val missing = listOfNotNull("notifications".takeIf { !app.care.canNotify }, "usage access".takeIf { watching && !app.care.usage.allowed })
        if (missing.isEmpty()) return null
        app.navigator.open(app, Route.Care)
        return Outcome.failed("the user must first turn on ${missing.joinToString(" and ")}, with the buttons on the page now open. What they asked for is saved, and starts by itself after that")
    }

    private suspend fun myDay(what: String): Outcome {
        app.care.refresh()
        when (what) {
            "drank_water" -> {
                app.care.drank()
                return Outcome.done("counted one glass of water; that makes ${app.care.day.value.glasses} today")
            }
            "water" -> return Outcome.done("${app.care.day.value.glasses} glasses of water counted today")
        }
        val text = withContext(Dispatchers.Default) { app.care.todayInWords(words()) }
        if (text == null) {
            app.navigator.open(app, Route.Care)
            return Outcome.failed("the user must first turn on usage access, with the button on the page now open")
        }
        // Which apps someone uses is nobody else's business: our own words, the phone's own voice, and nothing to the server.
        chat.reply(text, talking.speech, kept = true)
        _state.update { it.copy(reply = text, phase = if (aloud) Phase.Speaking else it.phase) }
        if (aloud) speaker.phoneVoice(text, talking.speech)
        return Outcome("told", detail = "I told them how long they used the phone today. The phone keeps the numbers to itself.")
    }

    /** Open the page, and press the switch too if we may already touch the screen. Not worth asking for that access. */
    private suspend fun switch(setting: String, direction: String): Outcome {
        // Without Wi-Fi we may not reach our own server any more, and then nothing could tell the user what happened.
        val service = if (setting == "wifi" && direction == "off") null else KaryaService.running.value?.takeIf { it.works() }
        // The small Wi-Fi panel comes up from the bottom, right where our own words would cover its switch.
        val opened = actions.openSystemSetting(setting, direction, wholePage = KaryaService.running.value != null)
        if (opened.status != "shown" || service == null) return opened
        val result = Switcher.set(service, setting, direction == "on") { actions.isOn(setting) }
        if (result == Switcher.Result.Done) return Outcome.done("turned $setting $direction")
        // Android keeps the switch from us. It is on the page that is open now, for the user to press.
        if (setting == "wifi" && result == Switcher.Result.NotThere) return opened
        // Some phones open a page above the one with the switch.
        val outcome = operate("Turn ${if (setting == "wifi") "Wi-Fi" else "Bluetooth"} $direction", HERE)
        return if (outcome.status != "cancelled" && actions.isOn(setting) == (direction == "on")) Outcome.done("turned $setting $direction") else outcome
    }

    /** Show a task in the chat while it runs, with how it ended. */
    private suspend fun inChat(teaching: Boolean, task: suspend () -> Outcome): Outcome {
        chat.startTask(teaching)
        val outcome = task()
        chat.endTask(
            when (outcome.status) {
                "done" -> Entry.Status.Done
                "stopped", "cancelled" -> Entry.Status.Stopped
                else -> Entry.Status.Unfinished
            },
        )
        return outcome
    }

    fun askGuideByVoice() {
        if (_state.value.guideQuestions && recorder.allowed) askGuide(null, voice = true)
    }

    private fun askGuide(text: String?, voice: Boolean) {
        if (guidePaused || !_state.value.guideQuestions) return
        val service = KaryaService.running.value ?: return
        val screen = service.screen() ?: return
        if (screen.isPrivate) return
        guidePaused = true
        guideQuestionJob = scope.launch {
            try {
                val wav = if (voice) listen() else null
                if (voice && wav == null) return@launch
                _state.update { it.copy(phase = Phase.Thinking, guideQuestions = false) }
                val answer = api.guideQuestion(guideGoal, guideInstruction, screen.title, screen.items.joinToString("; ") { it.name }.take(4000), text, wav)
                if (answer.heard.isNotBlank()) chat.said(answer.heard)
                if (answer.reply.isNotBlank()) {
                    chat.reply(answer.reply, talking.speech)
                    _state.update { it.copy(reply = answer.reply) }
                    if (voice || prefs.speakAll.value) speaker.say(answer.reply, talking.speech)
                }
            } catch (e: IOException) {
                val message = words().getString(R.string.guide_question_failed)
                chat.problem(message, talking.speech, null)
                _state.update { it.copy(reply = message) }
            } finally {
                guidePaused = false
                if (job?.isActive == true) _state.update { it.copy(phase = Phase.Guiding, guideQuestions = true) }
            }
        }
    }

    /** Read out or explain what is on the screen, a few screens long if it goes on. */
    private suspend fun readScreen(explain: Boolean): Outcome {
        val service = access() ?: return noAccess()
        if (service.appRoot()?.packageName == app.packageName) return onlyUs("what they want read")
        val seen = LinkedHashSet<String>()
        val told = StringBuilder()
        val language = talking.speech
        for (page in 1..if (explain) PAGES_EXPLAINED else PAGES_READ) {
            val screen = service.settledScreen() ?: break
            if (screen.isPrivate) {
                if (page == 1) return Outcome("stopped", reason = "this screen is for payment or private details, so you do not read it")
                break
            }
            val fresh = screen.parts.map { Guard.mask(it.text).replace('\n', ' ').trim().take(4000) }.filter { it.isNotEmpty() && seen.add(it) }
            if (fresh.isEmpty()) {
                if (page == 1) return Outcome.failed("there are no words on this screen that can be read")
                break
            }
            if (!explain) told.append(readOut(api.page(fresh.take(400), "aloud", screen = true).parts))
            if (!screen.moreBelow) break
            service.expectChange()
            if (screen.scroller(down = true)?.let { (list, way) -> list.performAction(way) } != true) break
        }
        if (explain) {
            val answer = api.page(seen.toList().takeLast(400), "explain", screen = true)
            val text = answer.parts.joinToString(" ") { it.text }
            chat.reply(text, answer.language)
            _state.update { it.copy(reply = text, phase = if (aloud) Phase.Speaking else it.phase) }
            if (aloud) speaker.say(text, answer.language)
            told.append(text)
        } else if (told.isEmpty()) return Outcome.failed("there are no words on this screen that can be read")
        return Outcome("told", detail = told.take(1000).toString().ifBlank { "read it out in $language" })
    }

    /** Speak a page piece by piece. The next piece is made while this one plays, so there is no gap. */
    private suspend fun readOut(parts: List<PagePart>): String = coroutineScope {
        var next = parts.firstOrNull()?.let { async { clip(it) } }
        for ((i, part) in parts.withIndex()) {
            chat.reply(part.text, part.language)
            _state.update { it.copy(phase = Phase.Speaking, reply = part.text) }
            val sound = next?.await()
            next = parts.getOrNull(i + 1)?.let { async { clip(it) } }
            speaker.play(sound, part.text, part.language)
        }
        parts.joinToString("\n", postfix = "\n") { it.text }
    }

    private suspend fun clip(part: PagePart): String? = try {
        api.speak(part.text, part.language)
    } catch (e: IOException) {
        null // the phone's own voice reads it
    }

    /** Asked from inside KaryaAI about "this screen". We cannot know which app they mean. */
    private fun onlyUs(what: String) =
        Outcome.failed("only KaryaAI itself is on the screen; the user should open $what, then tap the floating mic there and ask again")

    /** Two contacts called Rahul. Nothing is sent until the user has said which one. */
    private suspend fun whichContact(names: List<String>): String? {
        val language = talking.speech
        repeat(2) {
            val answer = askUser(ActStep(status = "ask", say = words().getString(R.string.which_contact), options = names, language = language)) ?: return null
            Names.choose(answer.words, names)?.let { return it }
            if (answer.yes == false) return null
        }
        return null
    }

    private suspend fun teach(goal: String, start: String): Outcome {
        val service = access() ?: return noAccess()
        openFor(start)?.let { return it }
        // The last instruction is out of date as soon as the user has followed it.
        val think = { _state.update { it.copy(phase = Phase.Thinking, reply = "", guideQuestions = false) } }
        guideGoal = goal
        val guide = Guide(service, api, think, paused = { guidePaused }, warn = { risk ->
            val message = words().getString(when (risk) {
                "delete" -> R.string.guide_warning_delete
                "install" -> R.string.guide_warning_install
                else -> R.string.guide_warning_security
            })
            val proceed = words().getString(R.string.guide_warning_continue)
            val explain = words().getString(R.string.guide_warning_explain)
            val stop = words().getString(R.string.guide_warning_stop)
            var approved = false
            var warningText = message
            while (true) {
                val answer = askUser(ActStep(status = "ask", say = warningText, options = listOf(proceed, explain, stop), language = talking.speech)) ?: break
                if (answer.words == proceed) { approved = true; break }
                if (answer.words != explain) break
                val screen = service.screen()
                if (screen == null || screen.isPrivate) break
                val response = api.guideQuestion(goal, message, screen.title, screen.items.joinToString("; ") { it.name }.take(4000),
                    "Explain this warning and the possible consequences simply. Do not claim the file is safe.", null)
                if (response.reply.isNotBlank()) {
                    warningText = response.reply + "\n\n" + message
                }
            }
            approved
        }) { step ->
            guideInstruction = step.say
            chat.step(step.say)
            _state.update { it.copy(phase = Phase.Guiding, reply = step.say, guideQuestions = true) }
            if (aloud) speaker.play(step.speech, step.say, step.language)
        }
        return try {
            inChat(teaching = true) { guide.run(goal, start) }
        } finally {
            guideQuestionJob?.cancel()
            guidePaused = false
            _state.update { it.copy(guideQuestions = false) }
        }
    }

    /** A step as the user sees it. */
    private fun ActStep.inWords(name: String): String = when (status) {
        "tap" -> words().getString(R.string.step_tap, name)
        "hold" -> words().getString(R.string.step_hold, name)
        "drag" -> words().getString(R.string.step_drag, name)
        "swipe_left", "swipe_right" -> words().getString(R.string.step_swipe)
        "type" -> words().getString(R.string.step_type, text)
        "slide" -> words().getString(R.string.step_slide, name, percent)
        "scroll_down", "scroll_up" -> words().getString(R.string.step_scroll)
        "back" -> words().getString(R.string.step_back)
        else -> words().getString(R.string.step_open, text)
    }

    private fun noAccess() = Outcome.failed("the user must first turn on screen access for KaryaAI, on the screen now open")

    /** Do the task on the screen, one step at a time. */
    private suspend fun operate(goal: String, start: String): Outcome {
        val service = access() ?: return noAccess()
        // If the app is not there, start from the home screen and let the task find another way.
        // An app that is open already stays on the page it is on.
        val foreground = service.appRoot()?.packageName?.toString().orEmpty()
        val alreadyOpen = start != HERE && !start.equals("Settings", ignoreCase = true) && foreground != service.packageName && actions.isAppOpen(start, foreground)
        val unopened = if (alreadyOpen) null else openFor(start)
        if (unopened != null && start == HERE) return unopened
        val problem = unopened?.also { openFor("") }?.reason
        val operator = Operator(
            service, api,
            open = { name -> openFor(name) ?: Outcome.done() },
            onStep = { step, name ->
                val text = step.inWords(name)
                chat.step(text)
                _state.update { it.copy(phase = Phase.Acting, reply = text) }
            },
            ask = ::askUser,
            again = { name -> words().getString(R.string.tap_again, name) },
            onPermission = { asked ->
                val text = if (asked.isEmpty()) words().getString(R.string.permission_hidden) else words().getString(R.string.permission_yours, asked)
                _state.update { it.copy(phase = Phase.Waiting, reply = text) }
                val voice = scope.launch { if (aloud) speaker.say(text, talking.speech) }
                return@Operator {
                    voice.cancel()
                    _state.update { it.copy(phase = Phase.Acting, reply = "") }
                }
            },
        )
        return inChat(teaching = false) {
            operator.run(goal, if (start == HERE || alreadyOpen) "started on the screen the user has open" else if (problem == null) "opened $start".takeIf { start.isNotEmpty() } else "tried to open $start: $problem")
        }
    }

    /**
     * Ask during a task, and wait for a button, or a spoken or typed answer. If the user is talking, the mic listens once
     * by itself; after that they tap it to speak. Null if there is no answer in two minutes.
     */
    private suspend fun askUser(step: ActStep): Answer? = coroutineScope {
        val asked = Question(step.say, step.confirm, typing = !spoken)
        question = asked
        chat.reply(step.say, step.language)
        _state.update {
            it.copy(phase = if (aloud) Phase.Speaking else Phase.Idle, heard = "", reply = step.say, card = Card(step.say, yesNo = step.confirm, options = step.options))
        }
        val voice = launch {
            // Tapping the mic cuts the question short.
            val talk = launch { if (aloud) speaker.play(step.speech, step.say, step.language) }
            val skip = launch {
                asked.listen.receive()
                talk.cancel()
            }
            talk.join()
            skip.cancel()
            while (true) {
                try {
                    val speech = if (!asked.typing && recorder.allowed) listen() else null
                    if (speech != null) {
                        _state.update { it.copy(phase = Phase.Thinking) }
                        val said = api.heard(step.say, speech)
                        if (said.heard.isNotBlank()) {
                            _state.update { it.copy(heard = said.heard) }
                            if (asked.answer.complete(Answer(said.heard, YES_NO[said.answer]))) chat.said(said.heard)
                        }
                    }
                } catch (e: IOException) {
                    // The buttons still work.
                } catch (e: IllegalStateException) {
                    if (e is CancellationException) throw e // otherwise the mic is taken, and the buttons still work
                }
                _state.update { it.copy(phase = Phase.Idle) } // quiet until they tap, type or press a button
                asked.listen.receive()
            }
        }
        try {
            withTimeoutOrNull(120_000) { asked.answer.await() }
        } finally {
            voice.cancel()
            question = null
            _state.update { it.copy(phase = Phase.Acting, card = null, reply = "") }
        }
    }

    /** Open an app for a task. Returns a problem if it did not open. */
    private fun openFor(start: String): Outcome? {
        if (start == HERE) {
            if (KaryaService.running.value?.appRoot()?.packageName == app.packageName) return onlyUs("the app or page they mean")
        } else if (start.startsWith("https://")) {
            return if (actions.openSite(start)) null else Outcome.failed("no browser opened the website")
        } else if (start.equals("Settings", ignoreCase = true)) {
            // Start from the first page, wherever the user last left Settings.
            actions.launch(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
        } else if (start.isNotEmpty() && !Regex("home( ?screen)?|launcher", RegexOption.IGNORE_CASE).matches(start)) {
            return actions.openApp(start).takeIf { it.status == "error" }
        } else {
            actions.launch(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        }
        return null
    }

    private fun photoProblem(): Outcome? {
        if (app.photos.allowed) return null
        app.navigator.open(app, Route.Setup)
        return Outcome.failed("the user must first allow photos, on the screen now open")
    }

    private fun Action.photoQuery() = PhotoQuery.of(text("photo_in_english"), text("taken_from"), text("taken_to"), text("order"))

    private fun noPhoto() = Outcome.failed(
        if (app.photos.onlySome) "nothing matched among the few photos the user has allowed; they can allow all photos in KaryaAI's settings, under permissions"
        else "no matching photo was found on this phone",
    )
}

/** How many screens of a long article are read out, or looked at before explaining it. */
private const val PAGES_READ = 8
private const val PAGES_EXPLAINED = 3

private val YES_NO = mapOf("yes" to true, "no" to false)

/** "22:30" as minutes after midnight, or null. */
internal fun minuteOfDay(time: String): Int? {
    val (hour, minute) = Regex("(\\d{1,2}):(\\d{2})").matchEntire(time.trim())?.destructured ?: return null
    return (hour.toInt() * 60 + minute.toInt()).takeIf { hour.toInt() < 24 && minute.toInt() < 60 }
}

/** This context, with text in the chosen language. */
fun Context.localized(language: AppLanguage): Context {
    val config = android.content.res.Configuration(resources.configuration)
    config.setLocale(java.util.Locale.forLanguageTag(language.tag))
    return createConfigurationContext(config)
}
