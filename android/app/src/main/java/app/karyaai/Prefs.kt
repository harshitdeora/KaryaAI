package app.karyaai

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/** The languages of the app's own text, the same ones that can be spoken. */
enum class AppLanguage(val tag: String, val speech: String, val label: String) {
    Hindi("hi", "hi-IN", "हिन्दी"),
    English("en", "en-IN", "English"),
    Bengali("bn", "bn-IN", "বাংলা"),
    Gujarati("gu", "gu-IN", "ગુજરાતી"),
    Kannada("kn", "kn-IN", "ಕನ್ನಡ"),
    Malayalam("ml", "ml-IN", "മലയാളം"),
    Marathi("mr", "mr-IN", "मराठी"),
    Odia("or", "od-IN", "ଓଡ଼ିଆ"),
    Punjabi("pa", "pa-IN", "ਪੰਜਾਬੀ"),
    Tamil("ta", "ta-IN", "தமிழ்"),
    Telugu("te", "te-IN", "తెలుగు"),
}

enum class PausedFor { Payment, NotInUse }

class Prefs(context: Context) {
    private val store = context.getSharedPreferences("karya", Context.MODE_PRIVATE)

    private val _language = MutableStateFlow(
        AppLanguage.entries.firstOrNull { it.tag == store.getString("language", null) } ?: AppLanguage.Hindi,
    )
    val language: StateFlow<AppLanguage> = _language

    private val _floatingMic = MutableStateFlow(store.getBoolean("floating_mic", true))
    val floatingMic: StateFlow<Boolean> = _floatingMic

    private val _types = MutableStateFlow(store.getBoolean("types", false))

    /** The user typed last, rather than spoke. The floating character opens the same way next time. */
    val types: StateFlow<Boolean> = _types

    private val _speakAll = MutableStateFlow(store.getBoolean("speak_all", false))

    /** Speak replies even to someone who typed. */
    val speakAll: StateFlow<Boolean> = _speakAll

    private val _man = MutableStateFlow(store.getBoolean("man", false))

    /** KaryaAI speaks as a man, or else as a woman. In some languages its verbs change with it. */
    val man: StateFlow<Boolean> = _man

    private val _keepListening = MutableStateFlow(store.getBoolean("keep_listening", true))

    /** Keep the mic on while a task runs and for a short time after it, for someone who talks. */
    val keepListening: StateFlow<Boolean> = _keepListening

    private val _payPause = MutableStateFlow(store.getBoolean("pay_pause", true))

    /** Switch screen access off when a payment app opens. */
    val payPause: StateFlow<Boolean> = _payPause

    private val _onlyInUse = MutableStateFlow(store.getBoolean("only_in_use", false))

    /**
     * Do nothing while the user is not using KaryaAI: no screen access and no photo work.
     * Off unless they choose it: each time, they would have to go to Android's settings to turn the access on again.
     */
    val onlyInUse: StateFlow<Boolean> = _onlyInUse

    private val _pausedFor = MutableStateFlow(PausedFor.entries.firstOrNull { it.name == store.getString("paused_for", null) })

    /** Why we switched screen access off, if we did and it has not been turned on since. */
    val pausedFor: StateFlow<PausedFor?> = _pausedFor

    /** A random ID for this conversation. It says nothing about the user or the phone. */
    @Volatile var session: String = UUID.randomUUID().toString()
        private set

    /** The server forgets a conversation we stop using. */
    fun newSession() {
        session = UUID.randomUUID().toString()
    }

    var welcomed: Boolean
        get() = store.getBoolean("welcomed", false)
        set(value) = store.edit { putBoolean("welcomed", value) }

    /** The clock app that last took an alarm from us. */
    var clockApp: String?
        get() = store.getString("clock_app", null)
        set(value) = store.edit { putString("clock_app", value) }

    /** An app built with its server's password connects by itself, and nothing about the server is asked or shown. */
    val connected = BuildConfig.TOKEN.isNotEmpty()

    var server: String
        get() = store.getString("server", null).takeUnless { connected } ?: BuildConfig.SERVER
        set(value) = store.edit { putString("server", value.trim().trimEnd('/').ifEmpty { null }) }

    var token: String
        get() = store.getString("token", null).takeUnless { connected } ?: BuildConfig.TOKEN
        set(value) = store.edit { putString("token", value.trim().ifEmpty { null }) }

    fun setLanguage(value: AppLanguage) {
        store.edit { putString("language", value.tag) }
        _language.value = value
    }

    fun setSpeakAll(value: Boolean) {
        store.edit { putBoolean("speak_all", value) }
        _speakAll.value = value
    }

    fun setMan(value: Boolean) {
        store.edit { putBoolean("man", value) }
        _man.value = value
    }

    fun setKeepListening(value: Boolean) {
        store.edit { putBoolean("keep_listening", value) }
        _keepListening.value = value
    }

    fun setPayPause(value: Boolean) {
        store.edit { putBoolean("pay_pause", value) }
        _payPause.value = value
    }

    fun setOnlyInUse(value: Boolean) {
        store.edit { putBoolean("only_in_use", value) }
        _onlyInUse.value = value
    }

    fun setPausedFor(value: PausedFor?) {
        store.edit { putString("paused_for", value?.name) }
        _pausedFor.value = value
    }

    fun setTypes(value: Boolean) {
        if (_types.value == value) return
        store.edit { putBoolean("types", value) }
        _types.value = value
    }

    fun setFloatingMic(value: Boolean) {
        store.edit { putBoolean("floating_mic", value) }
        _floatingMic.value = value
    }
}
