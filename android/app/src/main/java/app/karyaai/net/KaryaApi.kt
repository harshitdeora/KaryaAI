package app.karyaai.net

import android.content.Context
import android.content.Intent
import app.karyaai.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Serializable
data class Action(val id: String, val tool: String, val args: JsonObject = JsonObject(emptyMap()), val mode: String = "do") {
    fun text(key: String): String = (args[key] as? JsonPrimitive)?.content.orEmpty()
    fun number(key: String): Int? = text(key).toIntOrNull()
}

@Serializable
data class Turn(
    val heard: String = "",
    val reply: String = "",
    val language: String,
    val speech: String? = null,
    val action: Action? = null,
    val confirm: Action? = null,
    /** The reply needs an answer. */
    val asks: Boolean = false,
)

/** What the phone reports after an action. `reason` and `detail` are for the model, so they are in English. */
data class Outcome(val status: String, val reason: String = "", val detail: String = "") {
    companion object {
        fun done(detail: String = "") = Outcome("done", detail = detail)
        fun shown(detail: String = "") = Outcome("shown", detail = detail)
        fun failed(reason: String) = Outcome("error", reason = reason)
    }
}

@Serializable
data class ScreenBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

@Serializable
data class ScreenElement(
    val id: Int, val label: String, val kind: String, val on: Boolean? = null,
    val viewIdResourceName: String = "", val className: String = "", val isClickable: Boolean = false,
    val bounds: ScreenBounds? = null,
)

@Serializable
data class GuideStep(
    val status: String, val say: String, val element: Int? = null, val detail: String = "", val language: String, val speech: String? = null,
)

/** One step of a task that KaryaAI does on the screen itself. */
@Serializable
data class ActStep(
    val status: String,
    val say: String = "",
    val item: Int? = null,
    /** Where to drop it, for a drag. */
    val onto: Int? = null,
    val text: String = "",
    val percent: Int = 0,
    val enter: Boolean = false,
    val options: List<String> = emptyList(),
    val confirm: Boolean = false,
    val detail: String = "",
    val language: String,
    val speech: String? = null,
)

@Serializable
data class GuideAnswer(val heard: String = "", val reply: String = "")

@Serializable
data class Heard(val heard: String, val answer: String = "other")

@Serializable
data class CheckResult(val verdict: String, val reasons: List<String>, val say: String, val speech: String? = null)

@Serializable
private data class ConfirmBody(val session: String, val actionId: String, val yes: Boolean)

@Serializable
private data class ResultBody(val session: String, val actionId: String, val status: String, val reason: String, val detail: String)

@Serializable
private data class GuideBody(
    val session: String,
    val goal: String,
    val app: String,
    val screen: String,
    val title: String,
    val elements: List<ScreenElement>,
    val taken: List<String>,
    val canScroll: Boolean,
    val canScrollUp: Boolean,
)

@Serializable
data class TaskStep(
    val step: Int, val screenSig: String, val action: String, val nodeId: Int?, val outcome: String, val afterSig: String = "",
)

@Serializable
private data class ActBody(
    val session: String,
    val goal: String,
    val screen: String,
    val title: String,
    val lines: List<ScreenElement>,
    val taken: List<String>,
    val seen: List<String>,
    val history: List<TaskStep>,
    val screenSig: String,
    val canScrollDown: Boolean,
    val canScrollUp: Boolean,
)

@Serializable
private data class CheckBody(val session: String, val text: String, val language: String)

/** A piece of a page to read aloud, in the language it is written in. */
@Serializable
data class PagePart(val text: String, val language: String)

@Serializable
data class PageResult(val parts: List<PagePart>, val language: String)

@Serializable
private data class PageBody(val session: String, val lines: List<String>, val how: String, val screen: Boolean, val language: String?)

@Serializable
data class StudyQuestion(val question: String, val answer: String)

@Serializable
private data class StudyBody(val session: String, val text: String, val language: String)

@Serializable
data class StudyQuestions(val questions: List<StudyQuestion>, val language: String? = null)

/** [verdict] is "right", "partly" or "wrong", or empty if nothing was heard. */
@Serializable
data class StudyVerdict(val heard: String = "", val verdict: String = "", val say: String = "")

@Serializable
private data class SpeakBody(val session: String, val text: String, val language: String)

@Serializable
private data class Speech(val speech: String? = null)

class ApiException(val kind: Kind, message: String) : IOException(message) {
    enum class Kind { Offline, NotAllowed, Busy, Server }
}

@OptIn(ExperimentalSerializationApi::class)
class KaryaApi(private val prefs: Prefs, private val context: Context) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        namingStrategy = JsonNamingStrategy.SnakeCase
    }
    private val http = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** [voice] is false if the reply will only be read, so that no speech is made for nothing. */
    suspend fun turn(wav: ByteArray?, text: String?, language: String, canGuide: Boolean, voice: Boolean, mode: String = "auto", earlier: List<Pair<String, String>> = emptyList()): Turn {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("session", prefs.session)
            .addFormDataPart("language", language)
            .addFormDataPart("now", SimpleDateFormat("EEE d MMM yyyy HH:mm", Locale.ENGLISH).format(Date()))
            .addFormDataPart("can_guide", canGuide.toString())
            .addFormDataPart("requested_mode", mode)
            .addFormDataPart("voice", voice.toString())
        // The server forgets a conversation when it restarts or after half an hour. The chat on the phone does not.
        if (earlier.isNotEmpty()) body.addFormDataPart("earlier", json.encodeToString(earlier.map { listOf(it.first.take(500), it.second.take(500)) }))
        if (text != null) body.addFormDataPart("text", text)
        if (wav != null) {
            body.addFormDataPart("audio", "speech.wav", wav.toRequestBody("audio/wav".toMediaType()))
            // Sync a bounded list of launchable app names for speech recognition, not their contents.
            val labels = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(intent, 0).map { it.loadLabel(pm).toString().trim().take(64) }
                    .filter { it.isNotBlank() }.distinct().take(41)
            }
            labels.forEach { body.addFormDataPart("app_label", it) }
        }
        return decode(post("/v1/turn", body.build()))
    }

    suspend fun guideQuestion(goal: String, instruction: String, title: String, labels: String, text: String?, wav: ByteArray?): GuideAnswer {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("session", prefs.session)
            .addFormDataPart("goal", goal.take(300))
            .addFormDataPart("instruction", instruction.take(500))
            .addFormDataPart("title", title.take(200))
            .addFormDataPart("labels", labels.take(4000))
        if (text != null) body.addFormDataPart("text", text.take(1000))
        if (wav != null) body.addFormDataPart("audio", "speech.wav", wav.toRequestBody("audio/wav".toMediaType()))
        return decode(post("/v1/guide/question", body.build()))
    }

    suspend fun confirm(actionId: String, yes: Boolean): Turn =
        decode(post("/v1/confirm", encode(ConfirmBody(prefs.session, actionId, yes))))

    suspend fun result(actionId: String, outcome: Outcome): Turn = decode(
        post(
            "/v1/result",
            encode(ResultBody(prefs.session, actionId, outcome.status, outcome.reason.take(200), outcome.detail.take(1000))),
        ),
    )

    suspend fun guide(
        goal: String, app: String, screen: String, title: String, elements: List<ScreenElement>, taken: List<String>,
        canScroll: Boolean, canScrollUp: Boolean,
    ): GuideStep = decode(post("/v1/guide", encode(GuideBody(prefs.session, goal, app, screen, title, elements, taken, canScroll, canScrollUp))))

    suspend fun act(
        goal: String, screen: String, title: String, lines: List<ScreenElement>, taken: List<String>, seen: List<String>,
        history: List<TaskStep>, screenSig: String, down: Boolean, up: Boolean,
    ): ActStep = decode(post("/v1/act", encode(ActBody(prefs.session, goal, screen, title, lines, taken, seen, history, screenSig, down, up))))

    /** What the user said or typed when a task asked them something. */
    suspend fun heard(question: String, wav: ByteArray? = null, text: String = ""): Heard {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("session", prefs.session)
            .addFormDataPart("question", question.take(400))
        if (wav != null) body.addFormDataPart("audio", "speech.wav", wav.toRequestBody("audio/wav".toMediaType())) else body.addFormDataPart("text", text)
        return decode(post("/v1/answer", body.build()))
    }

    suspend fun check(text: String, language: String): CheckResult =
        decode(post("/v1/check", encode(CheckBody(prefs.session, text, language))))

    /** The lines of a screen or page, ready to be read aloud, or explained. Without a [language], the conversation's own is used. */
    suspend fun page(lines: List<String>, how: String, screen: Boolean, language: String? = null): PageResult =
        decode(post("/v1/page", encode(PageBody(prefs.session, lines, how, screen, language))))

    suspend fun study(text: String, language: String): StudyQuestions =
        decode(post("/v1/study", encode(StudyBody(prefs.session, text, language))))

    suspend fun studyAnswer(question: StudyQuestion, language: String, text: String?, wav: ByteArray?): StudyVerdict {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("session", prefs.session).addFormDataPart("language", language)
            .addFormDataPart("question", question.question).addFormDataPart("right_answer", question.answer)
        if (wav != null) body.addFormDataPart("audio", "speech.wav", wav.toRequestBody("audio/wav".toMediaType())) else body.addFormDataPart("text", text.orEmpty().take(1000))
        return decode(post("/v1/study/answer", body.build()))
    }

    suspend fun speak(text: String, language: String): String? =
        decode<Speech>(post("/v1/speak", encode(SpeakBody(prefs.session, text.take(1000), language)))).speech

    suspend fun speech(clip: String): ByteArray = send(request("/v1/speech/$clip").build())

    private inline fun <reified T> encode(body: T): RequestBody =
        json.encodeToString(body).toRequestBody("application/json".toMediaType())

    private inline fun <reified T> decode(bytes: ByteArray): T = json.decodeFromString(bytes.decodeToString())

    private suspend fun post(path: String, body: RequestBody) = send(request(path).post(body).build())

    private fun request(path: String): Request.Builder = try {
        Request.Builder().url(prefs.server + path).header("X-Karya-Token", prefs.token)
    } catch (e: IllegalArgumentException) {
        throw ApiException(ApiException.Kind.Offline, "bad server address")
    }

    private suspend fun send(request: Request): ByteArray = withContext(Dispatchers.IO) {
        val response = try {
            http.newCall(request).await()
        } catch (e: IOException) {
            throw ApiException(ApiException.Kind.Offline, e.message.orEmpty())
        }
        response.use {
            when (it.code) {
                in 200..299 -> it.body.bytes()
                401, 403 -> throw ApiException(ApiException.Kind.NotAllowed, "HTTP ${it.code}")
                429 -> throw ApiException(ApiException.Kind.Busy, "HTTP 429")
                else -> throw ApiException(ApiException.Kind.Server, "HTTP ${it.code}")
            }
        }
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) = cont.resume(response) { _, r, _ -> r.close() }
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
    })
}
