package app.karyaai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import app.karyaai.net.Action
import app.karyaai.net.ApiException
import app.karyaai.net.KaryaApi
import app.karyaai.net.Outcome
import app.karyaai.net.Turn
import app.karyaai.phone.PhoneActions
import app.karyaai.phone.WhatsAppSender
import app.karyaai.screen.Guide
import app.karyaai.screen.KaryaService
import app.karyaai.ui.text
import app.karyaai.voice.Recorder
import app.karyaai.voice.Speaker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

enum class Phase { Idle, Listening, Thinking, Acting, Speaking, Guiding }

/** Problems we explain ourselves, because the server may be the thing that is missing. */
enum class Notice { Offline, NotAllowed, Busy, Server, Mic, NotHeard }

/** A question with Haan and Nahi buttons. */
data class Card(val question: String, val photo: Uri? = null, val photoConsent: Boolean = false)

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

    private var job: Job? = null
    private var waiting: Action? = null
    private var waitingPhoto: Uri? = null
    private var localAnswer: CompletableDeferred<Boolean>? = null

    // -- what the user can do ----------------------------------------------

    /** The one button: talk, finish talking, or stop whatever is happening. */
    fun tapMic() {
        when (_state.value.phase) {
            Phase.Listening -> recorder.finish()
            Phase.Thinking, Phase.Acting, Phase.Guiding -> stop()
            Phase.Idle, Phase.Speaking -> begin { listenAndAnswer() }
        }
    }

    /** Typed, or picked from the examples. */
    fun submit(text: String) = begin {
        _state.update { it.copy(heard = text) }
        follow(ask { api.turn(null, text, prefs.language.value.speech, canGuide) })
    }

    fun answer(yes: Boolean) {
        localAnswer?.let {
            it.complete(yes)
            return
        }
        val action = waiting ?: return
        begin(keepWaiting = true) {
            _state.update { it.copy(card = null) }
            waiting = null
            follow(ask { api.confirm(action.id, yes) })
        }
    }

    fun stop() {
        job?.cancel()
        forgetQuestion()
        _state.value = AssistantState()
    }

    // -- one exchange --------------------------------------------------------

    private val canGuide get() = KaryaService.running.value != null

    private fun begin(keepWaiting: Boolean = false, block: suspend () -> Unit) {
        job?.cancel()
        localAnswer = null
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
        // Someone who cannot read well needs to hear this too. The server may be what is missing,
        // so the phone's own voice says it.
        val language = prefs.language.value
        job = scope.launch { speaker.phoneVoice(app.localized(language).getString(notice.text()), language.speech) }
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
            _state.update { it.copy(notice = Notice.NotHeard) }
            return
        }
        follow(ask { api.turn(speech, null, prefs.language.value.speech, canGuide) })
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
            if (turn.heard.isNotBlank()) _state.update { it.copy(heard = turn.heard) }
            val action = turn.action
            val confirm = turn.confirm
            when {
                confirm != null -> {
                    val problem = prepare(confirm, turn.reply)
                    if (problem != null) {
                        turn = ask { api.result(confirm.id, problem) }
                        continue
                    }
                    speak(turn)
                    // Listen once for a spoken yes or no. The buttons stay until there is an answer.
                    val speech = if (recorder.allowed) listen() else null
                    if (speech == null) return
                    val answer = ask { api.turn(speech, null, turn.language, canGuide) }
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
                        if (turn.heard.isBlank()) _state.update { it.copy(notice = Notice.NotHeard) }
                        return
                    }
                    speak(turn)
                    if (!turn.reply.trimEnd().endsWith("?") || !recorder.allowed) return
                    // KaryaAI asked something, so listen for the answer without another tap.
                    val speech = listen() ?: return
                    turn = ask { api.turn(speech, null, turn.language, canGuide) }
                }
            }
        }
    }

    private suspend fun speak(turn: Turn) {
        _state.update { it.copy(phase = Phase.Speaking, reply = turn.reply) }
        speaker.play(turn.speech, turn.reply, turn.language)
    }

    // -- actions ---------------------------------------------------------------

    /** Get an action ready to show with its question. Returns a problem if it cannot be done at all. */
    private suspend fun prepare(action: Action, question: String): Outcome? {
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
        _state.update { it.copy(card = Card(question, waitingPhoto), reply = question) }
        return null
    }

    private suspend fun run(action: Action): Outcome = when (action.tool) {
        "set_text_size" -> actions.setTextSize(action.text("level"))
        "set_alarm" -> actions.setAlarm(action.number("hour") ?: -1, action.number("minute") ?: -1, action.text("label"))
        "open_app" -> actions.openApp(action.text("app_name"))
        "send_whatsapp_photo" -> {
            val service = KaryaService.running.value
            val photo = waitingPhoto
            if (service == null || photo == null) Outcome.failed("screen access is off") else whatsApp.send(service, photo, action.text("contact_name"))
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
        else -> Outcome.failed("this version of the app cannot do that")
    }

    private suspend fun teach(goal: String, start: String): Outcome {
        val service = KaryaService.running.value ?: return Outcome.failed("screen access is off")
        if (start.equals("Settings", ignoreCase = true)) {
            // Start from the first page, wherever the user last left Settings.
            actions.launch(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
        } else if (start.isNotEmpty()) {
            actions.openApp(start).let { if (it.status == "error") return it }
        } else {
            actions.launch(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        }
        return Guide(service, api) { step ->
            _state.update { it.copy(phase = Phase.Guiding, reply = step.say) }
            speaker.play(step.speech, step.say, step.language)
        }.run(goal, start)
    }

    private suspend fun photoProblem(needsDescriptions: Boolean): Outcome? {
        if (!app.photos.allowed) {
            app.navigator.open(app, Route.Setup)
            return Outcome.failed("the user must first allow photos, on the screen now open")
        }
        if (needsDescriptions && !prefs.photosAllowed) {
            if (!askLocally(Card(app.localized(prefs.language.value).getString(R.string.photo_consent), photoConsent = true))) {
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
        val voice = scope.launch { speaker.say(card.question, prefs.language.value.speech) }
        try {
            return answer.await()
        } finally {
            voice.cancel()
            localAnswer = null
            _state.update { it.copy(phase = phase, card = null, reply = "") }
        }
    }
}

/** This context, with text in the chosen language. */
fun Context.localized(language: AppLanguage): Context {
    val config = android.content.res.Configuration(resources.configuration)
    config.setLocale(java.util.Locale.forLanguageTag(language.tag))
    return createConfigurationContext(config)
}
