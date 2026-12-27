package app.karyaai.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.karyaai.net.KaryaApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/** Speaks replies. Cancel the calling coroutine to stop. */
class Speaker(private val context: Context, private val api: KaryaApi) {
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val sound = context.getSystemService(AudioManager::class.java)
    private var toldSilent = false
    private val voices = AtomicInteger()

    /** KaryaAI is saying something right now, so a mic would only hear that. */
    val talking: Boolean get() = voices.get() > 0

    private suspend fun <T> aloud(say: suspend () -> T): T {
        voices.incrementAndGet()
        try {
            return say()
        } finally {
            voices.decrementAndGet()
        }
    }

    /** Called when we are about to speak and nobody would hear it, once each time the volume is found at zero. */
    var onSilent: () -> Unit = {}

    /** Also shows Android's own volume slider. How loud the phone is stays the user's choice. */
    private fun checkVolume() {
        val silent = sound.getStreamVolume(attributes.volumeControlStream) == 0
        if (silent && !toldSilent) {
            // Media is at zero too, so this lowers nothing. Android 16 does not show the slider for ADJUST_SAME.
            if (sound.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
                sound.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            }
            onSilent()
        }
        toldSilent = silent
    }

    /**
     * Play a clip the server is making. If it cannot be fetched, the phone's own voice reads the text,
     * so that someone who cannot read well is never left in silence.
     */
    suspend fun play(clip: String?, text: String, language: String) {
        if (text.isBlank()) return
        checkVolume()
        val audio = try {
            clip?.let { api.speech(it) }
        } catch (e: IOException) {
            null
        }
        if (audio == null || !playBytes(audio)) phoneVoice(text, language)
    }

    /** Speak one of the app's own lines. */
    suspend fun say(text: String, language: String) {
        val clip = try {
            api.speak(text, language)
        } catch (e: IOException) {
            null
        }
        play(clip, text, language)
    }

    private suspend fun playBytes(audio: ByteArray): Boolean = aloud {
        val file = withContext(Dispatchers.IO) {
            File.createTempFile("speech", null, context.cacheDir).apply { writeBytes(audio) }
        }
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(attributes)
            player.setDataSource(file.path)
            withContext(Dispatchers.IO) { player.prepare() }
            suspendCancellableCoroutine { cont ->
                player.setOnCompletionListener { if (cont.isActive) cont.resume(true) }
                player.setOnErrorListener { _, _, _ -> if (cont.isActive) cont.resume(false); true }
                player.start()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        } finally {
            player.release()
            file.delete()
        }
    }

    /** The voice built into the phone. Works without internet, but not in every language. */
    suspend fun phoneVoice(text: String, language: String) = aloud {
        var tts: TextToSpeech? = null
        try {
            val ready = suspendCancellableCoroutine { cont ->
                tts = TextToSpeech(context) { status -> if (cont.isActive) cont.resume(status == TextToSpeech.SUCCESS) }
            }
            val voice = tts ?: return@aloud
            if (!ready || voice.setLanguage(Locale.forLanguageTag(language)) < TextToSpeech.LANG_AVAILABLE) return@aloud
            suspendCancellableCoroutine { cont ->
                voice.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    private fun finished() {
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onStart(id: String?) = Unit
                    override fun onDone(id: String?) = finished()
                    override fun onStop(id: String?, interrupted: Boolean) = finished()

                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) = finished()
                    override fun onError(id: String?, code: Int) = finished()
                })
                if (voice.speak(text, TextToSpeech.QUEUE_FLUSH, null, "karya") != TextToSpeech.SUCCESS) cont.resume(Unit)
            }
        } finally {
            tts?.shutdown()
        }
    }
}
