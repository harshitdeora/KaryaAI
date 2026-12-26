package app.karyaai.phone

import android.net.Uri
import app.karyaai.KaryaApp
import app.karyaai.Notice
import app.karyaai.net.ApiException
import app.karyaai.net.StudyQuestion
import app.karyaai.net.StudyVerdict
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What the page screen is busy with. */
enum class PageWork { None, Looking, Reading, Explaining, Asking, Listening, Judging }

/** A short test about the page. [verdict] is for the question on the screen, once it has been answered. */
data class StudyTest(val questions: List<StudyQuestion>, val language: String = "hi-IN", val at: Int = 0, val points: Float = 0f, val verdict: StudyVerdict? = null) {
    val question: StudyQuestion? get() = questions.getOrNull(at)
    val finished get() = at >= questions.size

    fun answered(result: StudyVerdict) =
        copy(verdict = result, points = points + when (result.verdict) { "right" -> 1f; "partly" -> 0.5f; else -> 0f })

    fun next() = copy(at = at + 1, verdict = null)
}

data class PageState(
    val text: String = "",
    val work: PageWork = PageWork.None,
    val explained: String = "",
    val test: StudyTest? = null,
    val notice: Notice? = null,
    /** A picture was looked at, and there were no words in it that we can read. */
    val noWords: Boolean = false,
)

/**
 * Reads a page of paper aloud, explains it, and asks questions about it. The words are found in the picture on this phone,
 * and only they go to the server. The picture never does.
 */
class PageReader(private val app: KaryaApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(PageState())
    val state: StateFlow<PageState> = _state
    private var job: Job? = null
    private val language get() = app.prefs.language.value.speech

    fun edit(text: String) = _state.update { it.copy(text = text.take(MAX), explained = "", noWords = false, notice = null) }

    fun clear() {
        stop()
        _state.value = PageState()
    }

    fun stop() {
        job?.cancel()
        _state.update { it.copy(work = PageWork.None) }
    }

    /** [done] is called when the picture is no longer needed. */
    fun look(picture: Uri, done: () -> Unit = {}) = work(PageWork.Looking) {
        try {
            val words = wordsIn(picture)
            _state.update { it.copy(text = listOf(it.text, words).filter(String::isNotBlank).joinToString("\n\n").take(MAX), noWords = words.isBlank(), explained = "") }
        } catch (e: IOException) {
            _state.update { it.copy(noWords = true) }
        } finally {
            done()
        }
    }

    private suspend fun wordsIn(picture: Uri): String {
        val image = withContext(Dispatchers.IO) { InputImage.fromFilePath(app, picture) }
        val reader = TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
        try {
            val found = suspendCancellableCoroutine { cont ->
                reader.process(image).addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                    .addOnFailureListener { if (cont.isActive) cont.resumeWithException(IOException(it)) }
            }
            // A sentence goes on over several lines of a paragraph.
            return found.textBlocks.joinToString("\n") { block -> block.lines.joinToString(" ") { it.text } }.trim()
        } finally {
            reader.close()
        }
    }

    fun readAloud() = work(PageWork.Reading) {
        val parts = app.api.page(lines(), "aloud", screen = false, language).parts
        coroutineScope {
            var next = parts.firstOrNull()?.let { async { speech(it.text, it.language) } }
            for ((i, part) in parts.withIndex()) {
                val sound = next?.await()
                next = parts.getOrNull(i + 1)?.let { async { speech(it.text, it.language) } }
                app.speaker.play(sound, part.text, part.language)
            }
        }
    }

    fun explain() = work(PageWork.Explaining) {
        val text = app.api.page(lines(), "explain", screen = false, language).parts.joinToString(" ") { it.text }
        _state.update { it.copy(explained = text, work = PageWork.Reading) }
        app.speaker.say(text, language)
    }

    fun startTest() = work(PageWork.Asking) {
        val asked = app.api.study(_state.value.text, language)
        if (asked.questions.isEmpty()) throw ApiException(ApiException.Kind.Server, "no questions")
        // The page may be in another language than the app, and then so is its test.
        _state.update { it.copy(test = StudyTest(asked.questions, asked.language ?: language), work = PageWork.None) }
        app.speaker.say(asked.questions.first().question, asked.language ?: language)
    }

    fun answerByVoice() = work(PageWork.Listening) {
        val wav = app.recorder.record()
        if (wav == null) {
            if (!app.recorder.dropped) _state.update { it.copy(notice = Notice.NotHeard) }
        } else judge(null, wav)
    }

    fun answer(text: String) = work(PageWork.Judging) { judge(text, null) }

    private suspend fun judge(text: String?, wav: ByteArray?) {
        val test = _state.value.test ?: return
        val question = test.question ?: return
        _state.update { it.copy(work = PageWork.Judging) }
        val result = app.api.studyAnswer(question, test.language, text, wav)
        if (result.verdict.isEmpty()) {
            _state.update { it.copy(notice = Notice.NotHeard) }
            return
        }
        _state.update { it.copy(test = test.answered(result), work = PageWork.None) }
        app.speaker.say(result.say, test.language)
    }

    fun nextQuestion() = work(PageWork.None) {
        val test = _state.value.test?.next() ?: return@work
        _state.update { it.copy(test = test) }
        test.question?.let { app.speaker.say(it.question, test.language) }
    }

    fun endTest() {
        stop()
        _state.update { it.copy(test = null) }
    }

    private fun lines() = _state.value.text.lines().filter { it.isNotBlank() }.flatMap { it.chunked(4000) }.take(400)

    private suspend fun speech(text: String, language: String): String? = try {
        app.api.speak(text, language)
    } catch (e: IOException) {
        null
    }

    /** One thing at a time. A new one stops the last, and whatever is being said. */
    private fun work(what: PageWork, block: suspend () -> Unit) {
        job?.cancel()
        app.assistant.stop()
        _state.update { it.copy(work = what, notice = null) }
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e // whoever cancelled us has set the new state
            } catch (e: ApiException) {
                _state.update {
                    it.copy(notice = when (e.kind) {
                        ApiException.Kind.Offline -> Notice.Offline
                        ApiException.Kind.NotAllowed -> Notice.NotAllowed
                        ApiException.Kind.Busy -> Notice.Busy
                        ApiException.Kind.Server -> Notice.Server
                    })
                }
            } catch (e: IOException) {
                _state.update { it.copy(notice = Notice.Server) }
            } catch (e: IllegalStateException) {
                _state.update { it.copy(notice = Notice.Mic) }
            }
            _state.update { it.copy(work = PageWork.None) }
        }
    }

    private companion object {
        const val MAX = 12_000 // the server reads no more
    }
}
