package app.karyaai

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/** The app's own two interface languages. Speech works in many more. */
enum class AppLanguage(val tag: String, val speech: String, val label: String) {
    Hindi("hi", "hi-IN", "हिन्दी"),
    English("en", "en-IN", "English"),
}

class Prefs(context: Context) {
    private val store = context.getSharedPreferences("karya", Context.MODE_PRIVATE)

    private val _language = MutableStateFlow(
        AppLanguage.entries.firstOrNull { it.tag == store.getString("language", null) } ?: AppLanguage.Hindi,
    )
    val language: StateFlow<AppLanguage> = _language

    private val _floatingMic = MutableStateFlow(store.getBoolean("floating_mic", true))
    val floatingMic: StateFlow<Boolean> = _floatingMic

    private val _speakAll = MutableStateFlow(store.getBoolean("speak_all", false))

    /** Speak replies even to someone who typed. */
    val speakAll: StateFlow<Boolean> = _speakAll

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

    var photosAllowed: Boolean
        get() = store.getBoolean("photos_allowed", false)
        set(value) = store.edit { putBoolean("photos_allowed", value) }

    /** The clock app that last took an alarm from us. */
    var clockApp: String?
        get() = store.getString("clock_app", null)
        set(value) = store.edit { putString("clock_app", value) }

    var server: String
        get() = store.getString("server", null) ?: BuildConfig.SERVER
        set(value) = store.edit { putString("server", value.trim().trimEnd('/').ifEmpty { null }) }

    var token: String
        get() = store.getString("token", null) ?: BuildConfig.TOKEN
        set(value) = store.edit { putString("token", value.trim().ifEmpty { null }) }

    fun setLanguage(value: AppLanguage) {
        store.edit { putString("language", value.tag) }
        _language.value = value
    }

    fun setSpeakAll(value: Boolean) {
        store.edit { putBoolean("speak_all", value) }
        _speakAll.value = value
    }

    fun setFloatingMic(value: Boolean) {
        store.edit { putBoolean("floating_mic", value) }
        _floatingMic.value = value
    }
}
