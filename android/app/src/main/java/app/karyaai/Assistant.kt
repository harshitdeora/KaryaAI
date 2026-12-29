package app.karyaai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import app.karyaai.care.FocusService
import app.karyaai.care.Plan
import app.karyaai.net.ActStep
import app.karyaai.net.Action
import app.karyaai.net.ApiException
import app.karyaai.net.Interruption
import app.karyaai.net.KaryaApi
import app.karyaai.net.Outcome
import app.karyaai.net.PagePart
import app.karyaai.net.Turn
import app.karyaai.phone.Added
import app.karyaai.phone.PhoneActions
import app.karyaai.phone.PhotoQuery
import app.karyaai.phone.Names
import app.karyaai.phone.WhatsAppSender
import app.karyaai.screen.Guard
import app.karyaai.phone.SettingsPages
import app.karyaai.screen.HERE
import app.karyaai.screen.Answer
import app.karyaai.screen.KaryaService
import app.karyaai.screen.Operator
import app.karyaai.screen.Switcher
import app.karyaai.ui.openAccessSettings
import app.karyaai.ui.text
import app.karyaai.ui.working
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** Auto goes by what the user says. The other two are for someone who wants to decide it themselves. */

enum class Phase { Idle, Listening, Thinking, Acting, Speaking, Waiting }

/** Problems we explain ourselves, because the server may be the thing that is missing. */
enum class Notice { Offline, NotAllowed, Busy, Server, Mic, NotHeard }

/** Something Android lets us do only if the user allows it. It is asked for when a task needs it, and never before. */
enum class Need { Mic, Photos, Access, Settings }

/** A question with Haan and Nahi buttons, or with the choices from the screen. */
data class Card(
    val question: String,
    val photo: Uri? = null,
    val yesNo: Boolean = true,
    val options: List<String> = emptyList(),
    val formAnswer: Boolean = false,
)

data class AssistantState(
    val phase: Phase = Phase.Idle,
    val heard: String = "",
    val reply: String = "",
    val card: Card? = null,
    val notice: Notice? = null,
    /** The user interrupted a task. It waits until they have said what they want. */
    val held: Boolean = false,
    /** A task or an answer is finished, and KaryaAI stays for a moment in case there is a next step. */
    val staying: Boolean = false,
    /** While staying, it heard something and is working out whether that was meant for it. */
    val wondering: Boolean = false,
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

    /** The mic is on without a tap, while a task runs or just after it. */
    val overhearing: StateFlow<Boolean> = recorder.quiet

    /** The saved chats, and the open one. */
    val chats = Chats(File(app.filesDir, "chats")).apply { adopt(File(app.filesDir, "chat.json")) }
    val chat = Conversation(chats.recent(within = SAME_CHAT_MS) ?: Chat())
    private val filing = Dispatchers.IO.limitedParallelism(1) // one change after the other

    private val _reading = MutableStateFlow<Long?>(null)

    /** The reply being read aloud because the user asked for it. */
    val reading: StateFlow<Long?> = _reading

    val canHear: Boolean get() = recorder.allowed

    /** The user typed last, so there is nothing that could have been misheard. */
    val typed: Boolean get() = prefs.types.value

    private var job: Job? = null
    private var interruption: Job? = null

    /** The task waits at the next [gate] while this is true. */
    private val holding = MutableStateFlow(false)
    private var heldPhase = Phase.Thinking
    private var waiting: Action? = null
    private var waitingPhoto: Uri? = null

    private val _draft = MutableStateFlow<String?>(null)

    /** Something the user said that they want to correct. The text box takes it from here. */
    val draft: StateFlow<String?> = _draft

    /** What the user asked for in the task that runs now, to compare with what they say meanwhile. */
    private var doing = ""

    /** More steps that they asked for while a task ran. They come after it, in this order. */
    private val next = ArrayDeque<String>()
    private var noted: Job? = null

    /** Somebody is saying something while a task runs. */
    private val speaking = MutableStateFlow(false)

    /** Whether the mic may be on without a tap. Android lets us hear only while the app is open or screen access is on. */
    private val ears: Boolean
        get() = spoken && recorder.allowed && prefs.keepListening.value && (app.inFront.value || KaryaService.running.value != null)

    /** What the user typed, until the server has it. */
    private var unsent: String? = null

    /** The user is talking, so talk back and listen for the answers. Someone who types gets text, and no mic. */
    private var spoken = true
    private val aloud get() = spoken || prefs.speakAll.value

    /** A task has stopped to ask the user something. */
    private class Question(val text: String, val confirm: Boolean, var typing: Boolean, val formAnswer: Boolean) {
        val answer = CompletableDeferred<Answer>()
        val listen = Channel<Unit>(Channel.CONFLATED)
    }
    private var question: Question? = null

    init {
        speaker.onSilent = { tellProblem(R.string.notice_silent) }
        // Steps come quickly, so wait for a pause before writing.
        @OptIn(FlowPreview::class)
        scope.launch(filing) { chat.now.drop(1).debounce(400).collect { runCatching { chats.write(it) } } }
        scope.launch(filing) { chats.load() }
    }

    // -- what the user can do ----------------------------------------------

    /** The one button: talk, finish talking, or stop whatever is happening. */
    fun tapMic() {
        when (_state.value.phase) {
            Phase.Listening -> recorder.finish()
            Phase.Thinking, Phase.Acting, Phase.Waiting -> stop()
            Phase.Idle, Phase.Speaking -> {
                prefs.setTypes(false)
                if (_state.value.held) return hearInterruption()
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
            asked?.formAnswer == true -> pick(words)
            asked != null -> typedAnswer(words, asked.text) { asked.answer.complete(it) }
            fileHere -> begin {
                spoken = false
                app.files.take()?.let { askAbout(it, words, wav = null) }
            }
            _state.value.held || _state.value.phase.working -> {
                hold()
                interruption?.cancel()
                interruption = scope.launch { decide(words, wav = null) }
            }
            else -> request(words, voice = false)
        }
    }

    /** A picture or file waits for its question. It was added on our own screen, so what they say over other apps is not about it. */
    private val fileHere get() = app.files.added.value != null && app.inFront.value

    /** A question about a picture or a file. If it does not get through, the file stays for the next try. */
    private suspend fun askAbout(file: Added, text: String?, wav: ByteArray?) {
        if (text != null) chat.said(text, file.name, file.preview?.path)
        if (file.words.isBlank()) {
            tellProblem(if (file.step == Added.Step.Failed) R.string.add_failed else R.string.page_no_words)
            return
        }
        _state.update { it.copy(phase = Phase.Thinking, heard = text.orEmpty()) }
        val answer = try {
            api.ask(file.words, prefs.language.value.speech, text, wav, chat.now.value.entries.asked())
        } catch (e: IOException) {
            app.files.putBack(file)
            unsent = text
            throw e
        }
        if (answer.heard.isBlank()) {
            app.files.putBack(file)
            return notHeard()
        }
        if (text == null) chat.said(answer.heard, file.name, file.preview?.path)
        AppLanguage.entries.firstOrNull { it.speech == answer.language }?.let { tongue = prefs.language.value to it }
        val speech = try {
            if (aloud) api.speak(answer.say, answer.language) else null
        } catch (e: IOException) {
            null // the phone's own voice says it
        }
        follow(Turn(reply = answer.say, language = answer.language, speech = speech))
    }

    // -- interrupting --------------------------------------------------------

    /** The user has something to say while a task runs. It waits, and goes on by itself if it was nothing. */
    fun interrupt(byVoice: Boolean) {
        if (!_state.value.phase.working || holding.value) return
        hold()
        if (byVoice && recorder.allowed) hearInterruption()
    }

    fun goOn() {
        if (!holding.value) return
        _state.update { it.copy(phase = if (job?.isActive == true) heldPhase else Phase.Idle, held = false) }
        holding.value = false
    }

    private fun hold() {
        if (holding.value) return
        heldPhase = _state.value.phase
        holding.value = true
        _state.update { it.copy(phase = Phase.Idle, held = true, reply = "", heard = "") }
    }

    /** What a running task shows. While the user is interrupting, that has to wait until it goes on. */
    private fun show(change: (AssistantState) -> AssistantState) = _state.update {
        val next = change(it)
        if (!it.held) next else it.also { heldPhase = next.phase }
    }

    private fun hearInterruption() {
        interruption = scope.launch {
            val wav = try {
                listen()
            } catch (e: IllegalStateException) {
                if (e is CancellationException) throw e // otherwise the mic is taken
                null
            }
            when {
                // They would rather type it. Keep waiting for that.
                wav == null && recorder.dropped -> _state.update { it.copy(phase = Phase.Idle) }
                wav == null -> goOn()
                else -> decide("", wav)
            }
        }
    }

    /** Stop, go on, or do something else instead. Noise, and people talking to each other, change nothing. */
    private suspend fun decide(words: String, wav: ByteArray?) {
        _state.update { it.copy(phase = Phase.Thinking) }
        val answer = try {
            api.interruption(doing, words, wav)
        } catch (e: IOException) {
            // What was typed is never noise.
            Interruption(words, if (words.isEmpty()) "go_on" else "new")
        }
        when (answer.wants) {
            "new" -> request(answer.heard, voice = wav != null)
            "stop" -> {
                chat.said(answer.heard)
                stop()
            }
            "then" -> if (job?.isActive == true) {
                goOn()
                addStep(answer.heard)
            } else request(answer.heard, voice = wav != null)
            else -> goOn()
        }
    }

    // -- listening without a tap ---------------------------------------------

    /** Do this once the running task is finished. */
    private fun addStep(words: String) {
        next += words
        chat.step(words().getString(R.string.step_next, words))
        if (!aloud || !_state.value.phase.working) return
        noted = scope.launch { speaker.say(words().getString(R.string.next_noted), talking.speech) }
    }

    /** Listen while [work] goes on. Only words that are clearly for KaryaAI change anything; the task does not even wait for them. */
    private suspend fun <T> listeningMeanwhile(work: suspend () -> T): T = coroutineScope {
        val ear = launch { hearMeanwhile() }
        try {
            work().also {
                // Let them finish their sentence before talking back.
                withTimeoutOrNull(5_000) { speaking.first { !it } }
            }
        } finally {
            ear.cancel()
            speaking.value = false
        }
    }

    private suspend fun hearMeanwhile() {
        val task = job
        val ignored = AtomicInteger()
        while (ignored.get() < TOO_NOISY) {
            _state.first { (it.phase == Phase.Acting || it.phase == Phase.Thinking) && !it.held && it.card == null }
            val said = if (!ears || question != null || speaker.talking) null else overhear(10 * 60_000, endMs = 900) { speaking.value = true }
            speaking.value = false
            if (said == null) delay(400) else scope.launch { if (!heed(said, task)) ignored.incrementAndGet() }
        }
    }

    /** Null if nobody spoke, or if it had to stop listening for some reason. */
    private suspend fun overhear(patienceMs: Int, endMs: Int, onSpeech: () -> Unit = {}): ByteArray? = try {
        recorder.overhear(patienceMs, endMs, enough = { speaker.talking || !ears }, onSpeech)
    } catch (e: IllegalStateException) {
        if (e is CancellationException) throw e // otherwise the mic is taken, and nobody asked for it
        null
    }

    /** Something was said while [task] ran. Returns whether it was for us. */
    private suspend fun heed(wav: ByteArray, task: Job?): Boolean {
        val answer = try {
            api.interruption(doing, "", wav, byItself = true)
        } catch (e: IOException) {
            return false
        }
        // By now they may have tapped, or started something else.
        if (answer.wants == "go_on" || job !== task || task?.isActive != true || holding.value) return answer.wants != "go_on"
        when (answer.wants) {
            "new" -> request(answer.heard, voice = true)
            "stop" -> {
                chat.said(answer.heard)
                stop()
            }
            "then" -> if (_state.value.staying) request(answer.heard, voice = true) else addStep(answer.heard)
        }
        return true
    }

    /**
     * The task is finished. Stay for a while, so that the user can say the next step without a tap, or type it.
     * Noise and other people are ignored. Null if there is nothing more to do.
     */
    private suspend fun nextStep(language: String): Turn? {
        val until = SystemClock.elapsedRealtime() + STAY_MS
        var ignored = 0
        _state.update { it.copy(phase = Phase.Idle, staying = true) }
        try {
            while (true) {
                val left = (until - SystemClock.elapsedRealtime()).toInt()
                if (left <= 0) return null
                val said = if (ears && ignored < TOO_NOISY && !speaker.talking) overhear(left, endMs = 1300) else null
                if (said == null) {
                    delay(minOf(left, 400).toLong())
                    continue
                }
                _state.update { it.copy(wondering = true) }
                val turn = turn(said, null, language, followUp = true)
                _state.update { it.copy(wondering = false) }
                if (turn.ended) return null
                if (turn.heard.isBlank()) {
                    ignored++
                    continue
                }
                doing = ""
                _state.update { it.copy(phase = Phase.Thinking, reply = "", notice = null, card = null) }
                return turn
            }
        } finally {
            _state.update { it.copy(staying = false, wondering = false) }
        }
    }

    /** Nothing more now: the phone was locked, or a payment app was opened. */
    fun leave() {
        if (!_state.value.staying) return
        job?.cancel()
        _state.update { it.copy(phase = Phase.Idle, staying = false, wondering = false) }
    }

    /** Every task passes through here between its steps. */
    private suspend fun gate() {
        holding.first { !it }
    }

    /** Something to do, in words we already have. */
    private fun request(words: String, voice: Boolean, shown: Boolean = false) = begin {
        spoken = voice
        follow(tell(words, shown))
    }

    private suspend fun tell(words: String, shown: Boolean = false): Turn {
        if (!shown) chat.said(words)
        doing = words
        unsent = words
        _state.update { it.copy(heard = words) }
        val turn = ask { turn(null, words, prefs.language.value.speech) }
        unsent = null
        return turn.copy(heard = "") // it is in the chat already
    }

    private fun typedAnswer(words: String, asked: String, done: (Answer) -> Unit) {
        chat.said(words)
        _state.update { it.copy(heard = words) }
        scope.launch {
            // Only a clear yes counts, and the server decides what is clear. If it can't, the question is asked again.
            val answer = try {
                api.heard(asked, text = words).answer
            } catch (e: IOException) {
                "other"
            }
            // They have gone on to something else, so the old task ends here.
            if (answer == "new") request(words, voice = false, shown = true) else done(Answer(words, YES_NO[answer]))
        }
    }

    /** The user would rather type. Turn the mic off, and don't turn it on again by itself. */
    fun preferTyping() {
        prefs.setTypes(true)
        spoken = false
        question?.let {
            it.typing = true
            it.listen.trySend(Unit)
        }
        if (_state.value.phase == Phase.Listening) recorder.drop()
    }

    /** It misheard. Stop working on the wrong thing, and put the words in the text box to be put right. */
    fun correct(text: String) {
        if (_state.value.phase != Phase.Idle || question != null) stop()
        preferTyping()
        _draft.value = text
    }

    fun takeDraft(): String? = _draft.value.also { _draft.value = null }

    /** Read one reply aloud, or stop reading it. */
    fun read(reply: Entry.Reply) {
        val current = _reading.value
        if (question != null || (current == null && _state.value.phase != Phase.Idle)) return
        _reading.value = null
        job?.cancel()
        _state.update { it.copy(phase = Phase.Idle, staying = false, wondering = false) }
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

    /** Start again. The server forgets this conversation, and the phone keeps it in the list. */
    fun newChat() = openChat(Chat())

    /** Go on with an earlier chat. */
    fun open(info: ChatInfo) {
        if (info.id == chat.now.value.id) return
        scope.launch { openChat(withContext(filing) { chats.read(info.id) }) }
    }

    private fun openChat(other: Chat) {
        stop()
        app.files.drop()
        val left = chat.now.value
        chat.open(other)
        prefs.newSession()
        scope.launch(filing) { runCatching { chats.write(left) } }
    }

    fun delete(info: ChatInfo) {
        if (info.id == chat.now.value.id) newChat()
        scope.launch(filing) { chats.delete(info.id) }
    }

    fun deleteChats() {
        newChat()
        scope.launch(filing) { chats.deleteAll() }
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
        val asked = _state.value.card?.question.orEmpty()
        chat.said(word)
        begin(keepWaiting = true) {
            doing = asked
            _state.update { it.copy(card = null) }
            waiting = null
            follow(ask { api.confirm(action.id, yes) })
        }
    }

    fun stop() {
        holding.value = false
        next.clear()
        noted?.cancel()
        _reading.value = null
        job?.cancel()
        forgetQuestion()
        chat.endTask(Entry.Status.Stopped)
        _state.value = AssistantState()
        interruption?.cancel() // last, because it may be the one that calls this
    }

    // -- one exchange --------------------------------------------------------

    private val _need = MutableStateFlow<Need?>(null)

    /** The permission that the task is waiting for. */
    val need: StateFlow<Need?> = _need

    /** The user would rather not allow it now. */
    fun refuse() {
        _need.value = null
    }

    private suspend fun has(need: Need) = when (need) {
        Need.Mic -> recorder.allowed
        Need.Photos -> app.photos.allowed
        Need.Access -> KaryaService.running.value?.works() == true
        Need.Settings -> actions.canChangeSettings
    }

    /** Ask for a permission on our own screen, and go on as soon as it is there. False if the user would rather not. */
    private suspend fun allowed(need: Need): Boolean {
        if (has(need)) return true.also { willing = false }
        if (!app.inFront.value) app.navigator.open(app, Route.Home)
        _need.value = need
        val before = _state.value.phase
        show { it.copy(phase = Phase.Waiting) }
        val given = try {
            withTimeoutOrNull(180_000) {
                while (!has(need) && _need.value == need) delay(300)
                has(need)
            } ?: false
        } finally {
            _need.value = null
            willing = false
        }
        // They are still on Android's page with the switch.
        if (given && !app.inFront.value) app.navigator.open(app, Route.Home)
        show { it.copy(phase = before) }
        return given
    }

    private class NotAllowed : Exception()

    /** A task cannot go on without this. */
    private suspend fun must(need: Need) {
        if (!allowed(need)) throw NotAllowed()
    }

    /** They did not allow it now. The button under this asks for it again and then does what they wanted. */
    private suspend fun tellNotAllowed() {
        val yesNo = listOf(R.string.yes, R.string.no).map { words().getString(it) }
        val wish = chat.now.value.entries.filterIsInstance<Entry.Said>().lastOrNull { it.text !in yesNo }?.text
        val text = words().getString(R.string.ask_needed)
        forgetQuestion()
        next.clear()
        _state.update { it.copy(phase = Phase.Idle, card = null) }
        chat.endTask(Entry.Status.Stopped)
        chat.problem(text, talking.speech, retry = wish, allow = true)
        if (aloud) speaker.say(text, talking.speech)
    }

    /** What did not work, once more. The words are in the chat already if only a permission was missing. */
    fun again(reply: Entry.Reply) {
        val words = reply.retry ?: return
        willing = reply.allow
        if (reply.allow) request(words, voice = spoken, shown = true) else submit(words)
    }

    /** They tapped to allow it in the chat a moment ago, so asking once more would only be in the way. */
    private var willing = false

    fun takeWilling() = willing.also { willing = false }

    /** Screen access for a task. If it is off, ask for it, and go on as soon as it is on. */
    private suspend fun access(): KaryaService {
        KaryaService.running.value?.let { if (it.works()) return it }
        val stuck = KaryaService.isEnabled(app)
        // Someone who never had it on first reads what it is for. The others go straight to the switch.
        if (prefs.pausedFor.value == null && !stuck) {
            must(Need.Access)
            return KaryaService.running.value ?: throw NotAllowed()
        }
        openAccessSettings(app, stuck)
        show { it.copy(phase = Phase.Waiting) }
        // Ask whether it works, not whether it is a new one: after an update Android can bring the same one back.
        val service = withTimeoutOrNull(180_000) {
            var live: KaryaService? = null
            while (live == null) {
                delay(300)
                live = KaryaService.running.value?.takeIf { it.works() }
            }
            live
        }
        show { it.copy(phase = Phase.Acting) }
        return service ?: throw NotAllowed()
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
        doing = ""
        noted?.cancel()
        holding.value = false
        chat.endTask(Entry.Status.Stopped)
        _state.update { it.copy(phase = Phase.Thinking, held = false, staying = false, wondering = false, notice = null, reply = "", heard = "", card = if (keepWaiting) it.card else null) }
        job = scope.launch {
            try {
                block()
                _state.update { it.copy(phase = Phase.Idle) }
            } catch (e: CancellationException) {
                throw e // whoever cancelled us has already set the new state
            } catch (e: NotAllowed) {
                tellNotAllowed()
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
        next.clear()
        holding.value = false
        _state.update { AssistantState(heard = it.heard, notice = notice) }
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
        if (!allowed(Need.Mic)) return
        val speech = listen()
        if (speech == null) {
            notHeard()
            return
        }
        if (fileHere) {
            app.files.take()?.let { askAbout(it, text = null, wav = speech) }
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

    private suspend fun turn(wav: ByteArray?, text: String?, language: String, byItself: Boolean = false, followUp: Boolean = false): Turn =
        api.turn(wav, text, language, aloud, chat.now.value.entries.asked(), byItself, followUp, actions.nameOf(KaryaService.running.value?.appRoot()?.packageName?.toString()))
            .also { turn -> AppLanguage.entries.firstOrNull { it.speech == turn.language }?.let { tongue = prefs.language.value to it } }

    private suspend fun ask(call: suspend () -> Turn): Turn {
        gate()
        _state.update { it.copy(phase = Phase.Thinking) }
        return call().also { gate() }
    }

    /**
     * KaryaAI asked something, so listen for the answer without another tap. A television or other people can be heard instead of the user.
     * That is not an answer, so listen once more. Null if there was none.
     */
    private suspend fun answered(language: String): Turn? {
        repeat(2) {
            val speech = listen() ?: return null
            val turn = ask { turn(speech, null, language, byItself = true) }
            if (turn.heard.isNotBlank()) return turn
        }
        return null
    }

    /** Carry a conversation through its actions until it needs the user again. */
    private suspend fun follow(first: Turn) {
        var turn = first
        var acted = false
        var failed = false
        while (true) {
            if (turn.heard.isNotBlank()) {
                chat.said(turn.heard)
                doing = listOf(doing, turn.heard).filter { it.isNotEmpty() }.joinToString(". ")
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
                    // The buttons stay until there is an answer.
                    turn = (if (spoken && recorder.allowed) answered(turn.language) else null) ?: return
                    // The server has now either accepted, cancelled or replaced the question.
                    waiting = null
                    _state.update { it.copy(card = null) }
                }
                action != null -> {
                    _state.update { it.copy(phase = Phase.Acting, reply = "", card = null) }
                    acted = true
                    turn = listeningMeanwhile {
                        val outcome = run(action)
                        failed = outcome.status == "error"
                        ask { api.result(action.id, outcome) }
                    }
                }
                else -> {
                    if (turn.reply.isNotBlank()) {
                        chat.reply(turn.reply, turn.language, failed = failed)
                        speak(turn)
                    } else if (turn.heard.isBlank() && !acted) {
                        notHeard()
                        return
                    } // else something was read out, and there is nothing to add
                    failed = false
                    val asks = turn.asks || turn.reply.trimEnd().endsWith("?")
                    val answer = if (asks && spoken && recorder.allowed) answered(turn.language) else null
                    val step = if (answer == null) next.removeFirstOrNull() else null
                    turn = answer ?: step?.let { tell(it) } ?: nextStep(turn.language) ?: return
                }
            }
        }
    }

    private suspend fun speak(turn: Turn) {
        noted?.join()
        _state.update { it.copy(phase = if (aloud) Phase.Speaking else it.phase, reply = turn.reply) }
        if (aloud) speaker.play(turn.speech, turn.reply, turn.language)
    }

    // -- actions ---------------------------------------------------------------

    /** Get an action ready to show with its question. Returns a problem if it cannot be done at all. */
    private suspend fun prepare(action: Action, turn: Turn): Outcome? {
        waitingPhoto = null
        if (action.tool == "send_whatsapp_photo") {
            access()
            must(Need.Photos)
            val photo = app.photos.find(action.photoQuery(), patienceMs = 15_000).firstOrNull() // only one can be sent, so look longer
            waitingPhoto = (photo ?: return noPhoto()).uri
        }
        waiting = action
        chat.reply(turn.reply, turn.language, waitingPhoto)
        _state.update { it.copy(card = Card(turn.reply, waitingPhoto), reply = turn.reply) }
        return null
    }

    private suspend fun run(action: Action): Outcome = when (action.tool) {
        "set_text_size" -> { must(Need.Settings); actions.setTextSize(action.text("level")) }
        "set_alarm" -> actions.setAlarm(action.number("hour") ?: -1, action.number("minute") ?: -1, action.text("label"))
        "set_timer" -> actions.setTimer(action.number("seconds") ?: -1)
        "open_system_setting" -> switch(action.text("setting"), action.text("direction"))
        "set_brightness" -> { must(Need.Settings); actions.setBrightness(action.number("percent") ?: -1) }
        "open_app" -> {
            val name = action.text("app_name")
            val service = KaryaService.running.value
            // "Shorts kholo" in YouTube, "downloads kholo" in a browser: no app has that very name, but perhaps something on their screen has.
            val elsewhere = service?.appRoot()?.packageName.let { it != null && it != app.packageName } && !actions.hasApp(name)
            val here = suspend { operate("Open \"$name\" on the screen that is open now", HERE) }
            if (elsewhere && service?.screen()?.items.orEmpty().any { it.name.equals(name, ignoreCase = true) }) here()
            else actions.openApp(name).let { if (it.status == "error" && elsewhere) here() else it }
        }
        "send_whatsapp_photo" -> {
            val service = access()
            val photo = waitingPhoto
            if (service == null || photo == null) Outcome.failed("screen access is off") else {
                val name = action.text("contact_name")
                val other = action.text("other_spelling").takeIf { Names.sameSound(name, it) }
                whatsApp.send(service, photo, listOfNotNull(name, other).distinct())
            }
        }
        "find_photo" -> run {
            must(Need.Photos)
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
        "use_phone" -> operate(action.text("goal"), action.text("app"), action.text("form") == "true")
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
    private suspend fun inChat(task: suspend () -> Outcome): Outcome {
        chat.startTask()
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

    /** Read out or explain what is on the screen, a few screens long if it goes on. */
    private suspend fun readScreen(explain: Boolean): Outcome {
        val service = access()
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
            gate()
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
            gate()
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

    /** A step as the user sees it. */
    private fun ActStep.inWords(name: String): String = when (status) {
        "tap" -> words().getString(R.string.step_tap, name)
        "hold" -> words().getString(R.string.step_hold, name)
        "drag" -> words().getString(R.string.step_drag, name)
        "swipe_left", "swipe_right" -> words().getString(R.string.step_swipe)
        "type" -> words().getString(R.string.step_type, formField.ifBlank { text })
        "slide" -> words().getString(R.string.step_slide, name, percent)
        "scroll_down", "scroll_up" -> words().getString(R.string.step_scroll)
        "back" -> words().getString(R.string.step_back)
        else -> words().getString(R.string.step_open, text)
    }


    /** Do the task on the screen, one step at a time. */
    private suspend fun operate(goal: String, start: String, guidedForm: Boolean = false): Outcome {
        val service = access()
        // If the app is not there, start from the home screen and let the task find another way.
        // An app that is open already stays on the page it is on.
        val foreground = service.appRoot()?.packageName?.toString().orEmpty()
        val alreadyOpen = start != HERE && SettingsPages.pageOf(start) == null && foreground != service.packageName && actions.isAppOpen(start, foreground)
        val unopened = if (alreadyOpen) null else openFor(start)
        if (unopened != null && start == HERE) return unopened
        val problem = unopened?.also { openFor("") }?.reason
        val operator = Operator(
            service, api,
            hold = ::gate,
            open = { name -> openFor(name) ?: Outcome.done() },
            onStep = { step, name ->
                val text = step.inWords(name)
                chat.step(text)
                show { it.copy(phase = Phase.Acting, reply = text) }
            },
            ask = ::askUser,
            again = { name -> words().getString(R.string.tap_again, name) },
            onPermission = { asked ->
                val text = if (asked.isEmpty()) words().getString(R.string.permission_hidden) else words().getString(R.string.permission_yours, asked)
                show { it.copy(phase = Phase.Waiting, reply = text) }
                val voice = scope.launch { if (aloud) speaker.say(text, talking.speech) }
                return@Operator {
                    voice.cancel()
                    show { it.copy(phase = Phase.Acting, reply = "") }
                }
            },
        )
        return inChat {
            val first = if (start == HERE || alreadyOpen) "started on the screen the user has open" else if (problem == null) "opened $start".takeIf { start.isNotEmpty() } else "tried to open $start: $problem"
            operator.run(goal, first, guidedForm)
        }
    }

    /**
     * Ask during a task, and wait for a button, or a spoken or typed answer. If the user is talking, the mic listens once
     * by itself; after that they tap it to speak. Null if there is no answer in two minutes.
     */
    private suspend fun askUser(step: ActStep): Answer? = coroutineScope {
        gate()
        val asked = Question(step.say, step.confirm, typing = !spoken, formAnswer = step.formField.isNotBlank() && !step.confirm)
        question = asked
        chat.reply(step.say, step.language)
        _state.update {
            it.copy(phase = if (aloud) Phase.Speaking else Phase.Idle, heard = "", reply = step.say,
                card = Card(step.say, yesNo = step.confirm, options = step.options, formAnswer = asked.formAnswer))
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
            var listens = 2 // once more by itself, if the first time it only heard noise
            while (true) {
                try {
                    val speech = if (!asked.typing && recorder.allowed) listen() else null
                    if (speech != null) {
                        _state.update { it.copy(phase = Phase.Thinking) }
                        val said = api.heard(step.say, speech, formAnswer = asked.formAnswer)
                        if (said.answer == "new" && !asked.answer.isCompleted) {
                            request(said.heard, voice = true)
                            return@launch
                        }
                        if (said.heard.isNotBlank()) {
                            _state.update { it.copy(heard = said.heard) }
                            if (asked.answer.complete(Answer(said.heard, YES_NO[said.answer]))) chat.said(said.heard)
                        } else if (--listens > 0) continue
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
        } else if (SettingsPages.pageOf(start) != null) {
            if (SettingsPages.open(app, SettingsPages.pageOf(start).orEmpty())) return null
            // Start from the first page, wherever the user last left Settings.
            actions.launch(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
        } else if (start.isNotEmpty() && !Regex("home( ?screen)?|launcher", RegexOption.IGNORE_CASE).matches(start)) {
            return actions.openApp(start).takeIf { it.status == "error" }
        } else {
            actions.launch(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        }
        return null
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

/** How long it stays after a task for the next step. */
private const val STAY_MS = 30_000L

/** Someone who comes back after this long starts with a new chat. The old one is in the list. */
private const val SAME_CHAT_MS = 60 * 60_000L

/** After hearing this many things that were not for us, it stops listening by itself until the next task. */
private const val TOO_NOISY = 4

private val YES_NO = mapOf("yes" to true, "no" to false)

/** "22:30" as minutes after midnight, or null. */
internal fun minuteOfDay(time: String): Int? {
    val (hour, minute) = Regex("(\\d{1,2}):(\\d{2})").matchEntire(time.trim())?.destructured ?: return null
    return (hour.toInt() * 60 + minute.toInt()).takeIf { hour.toInt() < 24 && minute.toInt() < 60 }
}

/** This context, with text in the chosen language. */
fun Context.localized(language: AppLanguage): Context {
    val config = android.content.res.Configuration(resources.configuration)
    // The texts for a man are kept under a made-up region, XM, and hold only what is different.
    val man = (applicationContext as? KaryaApp)?.prefs?.man?.value == true
    config.setLocale(java.util.Locale.forLanguageTag(if (man) language.tag + "-XM" else language.tag))
    return createConfigurationContext(config)
}
