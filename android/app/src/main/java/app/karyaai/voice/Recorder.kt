package app.karyaai.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Records one request and stops by itself when the speaker does. */
class Recorder(private val context: Context) {
    private val _level = MutableStateFlow(0f)

    /** Loudness right now, 0 to 1, for the voice line on screen. */
    val level: StateFlow<Float> = _level

    @Volatile private var finishRequested = false

    /** The last recording was thrown away because the user turned the mic off. */
    @Volatile var dropped = false
        private set

    val allowed: Boolean
        get() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Stop now and use what was recorded so far. */
    fun finish() {
        finishRequested = true
    }

    /** Stop now and throw away what was recorded. */
    fun drop() {
        dropped = true
        finishRequested = true
    }

    /** Returns a WAV file, or null if nobody spoke. Throws IllegalStateException if the mic is not available. */
    suspend fun record(): ByteArray? {
        finishRequested = false
        dropped = false
        return withContext(Dispatchers.IO) { capture() }
    }

    @SuppressLint("MissingPermission") // Callers check `allowed` first.
    private suspend fun capture(): ByteArray? {
        val minBuffer = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, FRAME * 8),
        )
        check(mic.state == AudioRecord.STATE_INITIALIZED) { "microphone is not available" }
        val pcm = ByteArrayOutputStream()
        val ear = SpeechDetector(FRAME * 1000 / RATE)
        try {
            mic.startRecording()
            val frame = ShortArray(FRAME)
            while (currentCoroutineContext().isActive && !finishRequested) {
                val n = mic.read(frame, 0, FRAME)
                check(n >= 0) { "microphone stopped" }
                val bytes = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until n) bytes.putShort(frame[i])
                pcm.write(bytes.array())
                val loudness = rms(frame, n)
                _level.value = (loudness / 6000f).coerceIn(0f, 1f)
                if (ear.hear(loudness) || pcm.size() >= RATE * 2 * MAX_SECONDS) break
            }
        } finally {
            _level.value = 0f
            mic.release()
        }
        return if (ear.spoke && !dropped) wav(pcm.toByteArray()) else null
    }

    private companion object {
        const val RATE = 16_000
        const val FRAME = 640 // 40 ms
        const val MAX_SECONDS = 28 // Saaras takes up to 30 s per request
    }
}

/** Decides when someone has started and finished speaking, from loudness alone. */
class SpeechDetector(private val frameMs: Int) {
    var spoke = false
        private set
    private var floor = Float.MAX_VALUE
    private var elapsed = 0
    private var loudMs = 0
    private var quietMs = 0

    /** Feed one frame's loudness. Returns true when it is time to stop. */
    fun hear(loudness: Float): Boolean {
        elapsed += frameMs
        // The quietest sound so far, drifting up slowly so that a noisy shop does not count as speech.
        floor = minOf(floor * 1.005f, maxOf(loudness, 40f))
        if (loudness > maxOf(floor * 3f, 350f)) {
            loudMs += frameMs
            quietMs = 0
            if (loudMs >= 160) spoke = true
        } else {
            quietMs += frameMs
            if (!spoke && quietMs > 200) loudMs = 0
        }
        return if (spoke) quietMs >= 1300 else elapsed >= 7000
    }
}

private fun rms(frame: ShortArray, n: Int): Float {
    if (n == 0) return 0f
    var sum = 0.0
    for (i in 0 until n) sum += frame[i].toDouble() * frame[i]
    return kotlin.math.sqrt(sum / n).toFloat()
}

private fun wav(pcm: ByteArray, rate: Int = 16_000): ByteArray =
    ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
        putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        put("data".toByteArray()).putInt(pcm.size).put(pcm)
    }.array()
