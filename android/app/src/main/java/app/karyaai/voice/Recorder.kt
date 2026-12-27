package app.karyaai.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.PowerManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Records one request and stops by itself when the speaker does. */
class Recorder(private val context: Context) {
    private val _level = MutableStateFlow(0f)

    /** Loudness right now, 0 to 1, for the voice line on screen. */
    val level: StateFlow<Float> = _level

    private val _quiet = MutableStateFlow(false)

    /** The mic is on by itself, in case the user says something: see [overhear]. */
    val quiet: StateFlow<Boolean> = _quiet

    /** Set only by the debug build, whose tests speak into what the mic picks up. */
    @Volatile var overdub: ((ShortArray, Int) -> Unit)? = null

    /** There is one mic. What the user started themselves comes before [overhear]. */
    private val mic = Mutex()
    @Volatile private var giveWay = false
    private val sound = context.getSystemService(AudioManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)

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
        giveWay = true
        return mic.withLock {
            giveWay = false
            finishRequested = false
            dropped = false
            withContext(Dispatchers.IO) { capture() }
        }
    }

    /**
     * Listen without being asked to, for up to [patienceMs], and return what was said. It gives the mic up at once, with null, when
     * the user starts to talk to us another way, when [enough] says so, and whenever the phone itself makes or takes sound:
     * music, a video, a call, or another app that records. [onSpeech] is called as soon as somebody speaks.
     */
    suspend fun overhear(patienceMs: Int, endMs: Int, enough: () -> Boolean, onSpeech: () -> Unit): ByteArray? = mic.withLock {
        if (giveWay || enough() || !undisturbed(null)) return@withLock null
        try {
            withContext(Dispatchers.IO) { capture(Quiet(patienceMs, endMs, enough, onSpeech)) }
        } finally {
            _quiet.value = false
        }
    }

    private class Quiet(val patienceMs: Int, val endMs: Int, val enough: () -> Boolean, val onSpeech: () -> Unit)

    private fun undisturbed(session: Int?): Boolean =
        power.isInteractive && sound.mode == AudioManager.MODE_NORMAL && !sound.isMusicActive &&
            sound.activeRecordingConfigurations.none { it.clientAudioSessionId != session }

    @SuppressLint("MissingPermission") // Callers check `allowed` first.
    private suspend fun capture(quiet: Quiet? = null): ByteArray? {
        val minBuffer = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val mic = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, FRAME * 8),
        )
        if (mic.state != AudioRecord.STATE_INITIALIZED) {
            mic.release()
            error("microphone is not available")
        }
        val pcm = ByteArrayOutputStream()
        val frameMs = FRAME * 1000 / RATE
        // A door or a cough is not worth sending when nobody asked us to listen.
        val ear = if (quiet == null) SpeechDetector(frameMs) else SpeechDetector(frameMs, quiet.patienceMs, quiet.endMs, leastMs = 320)
        val before = ArrayDeque<ByteArray>() // the last moments before somebody spoke
        var frames = 0
        try {
            mic.startRecording()
            val frame = ShortArray(FRAME)
            _quiet.value = quiet != null
            while (currentCoroutineContext().isActive && (quiet != null || !finishRequested)) {
                if (quiet != null && (giveWay || quiet.enough() || (frames++ % 8 == 0 && !undisturbed(mic.audioSessionId)))) return null
                val n = mic.read(frame, 0, FRAME)
                check(n >= 0) { "microphone stopped" }
                overdub?.invoke(frame, n)
                val bytes = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until n) bytes.putShort(frame[i])
                val loudness = rms(frame, n)
                val spokeBefore = ear.spoke
                val over = ear.hear(loudness)
                if (quiet == null) {
                    pcm.write(bytes.array())
                    _level.value = (loudness / 6000f).coerceIn(0f, 1f)
                } else if (ear.spoke) {
                    if (!spokeBefore) {
                        quiet.onSpeech()
                        before.forEach { pcm.write(it) }
                    }
                    pcm.write(bytes.array())
                } else {
                    before.addLast(bytes.array())
                    if (before.size > 1000 / frameMs) before.removeFirst()
                }
                if (over || pcm.size() >= RATE * 2 * (if (quiet == null) MAX_SECONDS else QUIET_SECONDS)) break
            }
        } finally {
            _level.value = 0f
            mic.release()
        }
        return if (ear.spoke && (quiet != null || !dropped)) wav(pcm.toByteArray()) else null
    }

    private companion object {
        const val RATE = 16_000
        const val FRAME = 640 // 40 ms
        const val MAX_SECONDS = 28 // Saaras takes up to 30 s per request
        const val QUIET_SECONDS = 15 // longer than that is a television, not a request
    }
}

/** Decides when someone has started and finished speaking, from loudness alone. */
class SpeechDetector(
    private val frameMs: Int,
    /** How long to wait for somebody to speak. */
    private val patienceMs: Int = 7000,
    /** How long they are quiet when they have finished. */
    private val endMs: Int = 1300,
    /** What is shorter than this is not speech. */
    private val leastMs: Int = 160,
) {
    var spoke = false
        private set
    private val recent = ArrayDeque<Float>()
    private var voice = 0f
    private var elapsed = 0
    private var loudMs = 0
    private var quietMs = 0

    /** Feed one frame's loudness. Returns true when it is time to stop. */
    fun hear(loudness: Float): Boolean {
        elapsed += frameMs
        // Speech has a gap every second or so, however short. What never gets quieter is a fan, traffic or a pressure cooker.
        recent.addLast(maxOf(loudness, 40f))
        if (recent.size > 2000 / frameMs) recent.removeFirst()
        // The user holds the phone, so a television or people behind them are much quieter than their own voice was.
        if (loudness > maxOf(recent.min() * 3f, 350f, voice * 0.18f)) {
            loudMs += frameMs
            if (loudMs >= 160) voice = maxOf(voice, minOf(loudness, voice * 1.5f + 350f))
            quietMs = 0
            if (loudMs >= leastMs) spoke = true
        } else {
            quietMs += frameMs
            if (!spoke && quietMs > 200) loudMs = 0
        }
        return if (spoke) quietMs >= endMs else elapsed >= patienceMs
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
