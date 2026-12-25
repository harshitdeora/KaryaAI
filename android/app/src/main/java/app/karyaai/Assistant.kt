package app.karyaai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import app.karyaai.net.ActStep
import app.karyaai.net.Action
import app.karyaai.net.ApiException
import app.karyaai.net.KaryaApi
import app.karyaai.net.Outcome
import app.karyaai.net.Turn
import app.karyaai.phone.PhoneActions
import app.karyaai.phone.WhatsAppSender
import app.karyaai.screen.Guide
import app.karyaai.screen.Answer
import app.karyaai.screen.KaryaService
import app.karyaai.screen.Operator
import app.karyaai.ui.text
import app.karyaai.voice.Recorder
import app.karyaai.voice.Speaker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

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
    private val whatsApp = WhatsAppSender(app, actions)

    private val _state = MutableStateFlow(AssistantState())
    val state: StateFlow<AssistantState> = _state
    val level: StateFlow<Float> = recorder.level
    val chat = Conversation()

    private val _reading = MutableStateFlow<Long?>(null)

    /** The reply being read aloud because the user asked for it. */
    val reading: StateFlow<Long?> = _reading

    val canHear: Boolean get() = recorder.allowed

    private var job: Job? = null
    private var waiting: Action? = null
    private var waitingPhoto: Uri? = null
    private var localAnswer: CompletableDeferred<Boolean>? = null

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
    }

    // -- what the user can do ----------------------------------------------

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
        val local = localAnswer
        when {
            asked != null -> typedAnswer(words, asked.text, asked.confirm) { asked.answer.complete(it) }
            local != null -> typedAnswer(words, _state.value.reply, confirm = true) { local.complete(it.yes == true) }
            else -> begin {
                spoken = false
                chat.said(words)
                unsent = words
                _state.update { it.copy(heard = words) }
                val turn = ask { api.turn(null, words, prefs.language.value.speech, canGuide, aloud) }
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
                speaker.say(reply.text, reply.language)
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
        val word = words().getString(if (yes) R.string.yes else R.string.no)
        question?.let {
            if (it.answer.complete(Answer(if (yes) "yes" else "no", yes))) chat.said(word)
            return
        }
        localAnswer?.let {
            if (it.complete(yes)) chat.said(word)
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
        _reading.value = null
        job?.cancel()
        forgetQuestion()
        chat.endTask(Entry.Status.Stopped)
        _state.value = AssistantState()
    }

    // -- one exchange --------------------------------------------------------

    private val canGuide get() = KaryaService.running.value != null

    /** This app's text, in the chosen language. */
    private fun words() = app.localized(prefs.language.value)

    private fun begin(keepWaiting: Boolean = false, block: suspend () -> Unit) {
        _reading.value = null
        job?.cancel()
        localAnswer = null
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
        _state.update { AssistantState(heard = it.heard, notice = notice) }
        chat.endTask(Entry.Status.Unfinished)
        tellProblem(notice.text(), retry = unsent)
        if (!aloud) return
        // Someone who cannot read well needs to hear this too. The server may be what is missing,
        // so the phone's own voice says it.
        val language = prefs.language.value
        job = scope.launch { speaker.phoneVoice(app.localized(language).getString(notice.text()), language.speech) }
    }

    private fun tellProblem(text: Int, retry: String? = null) = chat.problem(words().getString(text), prefs.language.value.speech, retry)

    private fun notHeard() {
        if (recorder.dropped) return // They turned the mic off themselves.
        _state.update { it.copy(notice = Notice.NotHeard) }
        tellProblem(Notice.NotHeard.text())
    }

    private fun forgetQuestion() {
        waiting = null
        waitingPhoto = null
        localAnswer = null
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
        val turn = ask { api.turn(speech, null, prefs.language.value.speech, canGuide, aloud) }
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

    private suspend fun ask(call: suspend () -> Turn): Turn {
        _state.update { it.copy(phase = Phase.Thinking) }
        return call()
    }

    /** Carry a conversation through its actions until it needs the user again. */
    private suspend fun follow(first: Turn) {
        var turn = first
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
                        turn = ask { api.result(confirm.id, problem) }
                        continue
                    }
                    speak(turn)
                    // Listen once for a spoken yes or no. The buttons stay until there is an answer.
                    val speech = if (spoken && recorder.allowed) listen() else null
                    if (speech == null) return
                    val answer = ask { api.turn(speech, null, turn.language, canGuide, aloud) }
                    if (answer.heard.isBlank()) return // only noise, so the question still stands
                    turn = answer
                    // The server has now either accepted, cancelled or replaced the question.
                    waiting = null
                    _state.update { it.copy(card = null) }
                }
                action != null -> {
                    _state.update { it.copy(phase = if (action.tool == "guide") Phase.Guiding else Phase.Acting, reply = "", card = null) }
                    val outcome = run(action)
                    turn = ask { api.result(action.id, outcome) }
                }
                else -> {
                    if (turn.reply.isBlank()) {
                        if (turn.heard.isBlank()) notHeard()
                        return
                    }
                    chat.reply(turn.reply, turn.language)
                    speak(turn)
                    if (!(turn.asks || turn.reply.trimEnd().endsWith("?")) || !spoken || !recorder.allowed) return
                    // KaryaAI asked something, so listen for the answer without another tap.
                    val speech = listen() ?: return
                    turn = ask { api.turn(speech, null, turn.language, canGuide, aloud) }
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
            if (!canGuide) {
                app.navigator.open(app, Route.Setup)
                return Outcome.failed("the user must first turn on screen access for KaryaAI, on the screen now open")
            }
            val wanted = action.text("photo")
            photoProblem(needsDescriptions = wanted != "latest")?.let { return it }
            val photo = if (wanted == "latest") app.photos.latest() else app.photos.find(wanted).firstOrNull()
            waitingPhoto = (photo ?: return Outcome.failed("no matching photo was found in the camera folder")).uri
        }
        waiting = action
        chat.reply(turn.reply, turn.language, waitingPhoto)
        _state.update { it.copy(card = Card(turn.reply, waitingPhoto), reply = turn.reply) }
        return null
    }

    private suspend fun run(action: Action): Outcome = when (action.tool) {
        "set_text_size" -> actions.setTextSize(action.text("level"))
        "set_alarm" -> actions.setAlarm(action.number("hour") ?: -1, action.number("minute") ?: -1, action.text("label"))
        "open_app" -> actions.openApp(action.text("app_name"))
        "send_whatsapp_photo" -> {
            val service = KaryaService.running.value
            val photo = waitingPhoto
            if (service == null || photo == null) Outcome.failed("screen access is off") else {
                whatsApp.send(service, photo, listOf(action.text("contact_name"), action.text("other_spelling")).filter { it.isNotBlank() }.distinct())
            }
        }
        "find_photo" -> photoProblem(needsDescriptions = true) ?: run {
            app.navigator.open(app, Route.Photos)
            val found = app.photos.find(action.text("description"))
            if (found.isEmpty()) Outcome.failed("no matching photo was found in the camera folder") else Outcome.shown("${found.size} matching photos")
        }
        "practice_upi" -> {
            app.navigator.open(app, Route.Practice)
            Outcome.shown("the UPI practice screen, with pretend money")
        }
        "check_message" -> {
            app.navigator.open(app, Route.Check())
            Outcome.shown("the message check screen; the user should paste the message there")
        }
        "guide" -> teach(action.text("goal"), action.text("app"))
        "use_phone" -> operate(action.text("goal"), action.text("app"))
        else -> Outcome.failed("this version of the app cannot do that")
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

    private suspend fun teach(goal: String, start: String): Outcome {
        val service = KaryaService.running.value ?: return Outcome.failed("screen access is off")
        openFor(start)?.let { return it }
        // The last instruction is out of date as soon as the user has followed it.
        val think = { _state.update { it.copy(phase = Phase.Thinking, reply = "") } }
        val guide = Guide(service, api, think) { step ->
            chat.step(step.say)
            _state.update { it.copy(phase = Phase.Guiding, reply = step.say) }
            if (aloud) speaker.play(step.speech, step.say, step.language)
        }
        return inChat(teaching = true) { guide.run(goal, start) }
    }

    /** Do the task on the screen, one step at a time. */
    private suspend fun operate(goal: String, start: String): Outcome {
        val service = KaryaService.running.value
        if (service == null) {
            app.navigator.open(app, Route.Setup)
            return Outcome.failed("the user must first turn on screen access for KaryaAI, on the screen now open")
        }
        // If the app is not there, start from the home screen and let the task find another way.
        val problem = openFor(start)?.also { openFor("") }?.reason
        val operator = Operator(
            service, api,
            open = { name -> openFor(name) ?: Outcome.done() },
            onStep = { name ->
                chat.step(name)
                _state.update { it.copy(phase = Phase.Acting, reply = if (name.isBlank()) "" else "“$name”") }
            },
            ask = ::askUser,
            onPermission = { asked ->
                val text = if (asked.isEmpty()) words().getString(R.string.permission_hidden) else words().getString(R.string.permission_yours, asked)
                _state.update { it.copy(phase = Phase.Waiting, reply = text) }
                val voice = scope.launch { if (aloud) speaker.say(text, prefs.language.value.speech) }
                return@Operator {
                    voice.cancel()
                    _state.update { it.copy(phase = Phase.Acting, reply = "") }
                }
            },
        )
        return inChat(teaching = false) {
            operator.run(goal, if (problem == null) "opened $start".takeIf { start.isNotEmpty() } else "tried to open $start: $problem")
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
        if (start.equals("Settings", ignoreCase = true)) {
            // Start from the first page, wherever the user last left Settings.
            actions.launch(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
        } else if (start.isNotEmpty()) {
            return actions.openApp(start).takeIf { it.status == "error" }
        } else {
            actions.launch(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        }
        return null
    }

    private suspend fun photoProblem(needsDescriptions: Boolean): Outcome? {
        if (!app.photos.allowed) {
            app.navigator.open(app, Route.Setup)
            return Outcome.failed("the user must first allow photos, on the screen now open")
        }
        if (needsDescriptions && !prefs.photosAllowed) {
            if (!askLocally(Card(words().getString(R.string.photo_consent)))) {
                return Outcome.failed("the user did not want their photos looked at")
            }
            prefs.photosAllowed = true
        }
        return null
    }

    /** Ask something that is only between the app and the user. */
    private suspend fun askLocally(card: Card): Boolean {
        val answer = CompletableDeferred<Boolean>()
        localAnswer = answer
        val phase = _state.value.phase
        _state.update { it.copy(phase = Phase.Speaking, card = card, reply = card.question) }
        chat.reply(card.question, prefs.language.value.speech)
        val voice = scope.launch { if (aloud) speaker.say(card.question, prefs.language.value.speech) }
        try {
            return answer.await()
        } finally {
            voice.cancel()
            localAnswer = null
            _state.update { it.copy(phase = phase, card = null, reply = "") }
        }
    }
}

private val YES_NO = mapOf("yes" to true, "no" to false)

/** This context, with text in the chosen language. */
fun Context.localized(language: AppLanguage): Context {
    val config = android.content.res.Configuration(resources.configuration)
    config.setLocale(java.util.Locale.forLanguageTag(language.tag))
    return createConfigurationContext(config)
}
