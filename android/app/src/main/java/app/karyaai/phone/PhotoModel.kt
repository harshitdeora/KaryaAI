package app.karyaai.phone

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.Closeable
import java.io.FileInputStream
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.channels.FileChannel
import kotlin.math.sqrt

/**
 * Says how well a photo fits some words, entirely on this phone: no photo and no result leaves it.
 * The model is Google's SigLIP (Apache 2.0), which is part of the app. See app/build.gradle.kts.
 */
class PhotoModel(private val context: Context) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val opened = mutableListOf<OrtSession>()
    private val eyes by lazy { open("vision_model_int8.onnx") }
    private val words by lazy { open("text_model_int8.onnx") }
    private val tokenizer by lazy { Tokenizer.fromJson(context.assets.open("tokenizer.json").use { it.readBytes().decodeToString() }) }

    /** The photo as a list of numbers. Photos and words that belong together get similar lists. */
    fun look(photo: Bitmap): FloatArray {
        // Two steps, so that small details are averaged and not skipped.
        val half = Bitmap.createScaledBitmap(photo, SIDE * 2, SIDE * 2, true)
        val small = Bitmap.createScaledBitmap(half, SIDE, SIDE, true)
        val pixels = IntArray(SIDE * SIDE)
        small.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
        val values = FloatBuffer.allocate(3 * pixels.size)
        for (shift in intArrayOf(16, 8, 0)) for (p in pixels) values.put((p shr shift and 0xFF) / 127.5f - 1f)
        values.rewind()
        return OnnxTensor.createTensor(env, values, longArrayOf(1, 3, SIDE.toLong(), SIDE.toLong())).use { run(eyes, "pixel_values", it) }
    }

    fun read(description: String): FloatArray {
        val ids = LongBuffer.wrap(tokenizer.ids("a photo of $description", LENGTH))
        return OnnxTensor.createTensor(env, ids, longArrayOf(1, LENGTH.toLong())).use { run(words, "input_ids", it) }
    }

    private fun run(session: OrtSession, input: String, tensor: OnnxTensor): FloatArray =
        session.run(mapOf(input to tensor), setOf("pooler_output")).use { result ->
            val values = (result[0] as OnnxTensor).floatBuffer
            val out = FloatArray(values.remaining()).also(values::get)
            val size = sqrt(out.fold(0f) { sum, v -> sum + v * v })
            FloatArray(out.size) { out[it] / size }
        }

    /** Read straight from the app's own file, without copying it to storage first. */
    private fun open(name: String): OrtSession = context.assets.openFd(name).use { file ->
        val bytes = FileInputStream(file.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, file.startOffset, file.declaredLength)
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(1) // PhotoFinder looks at several photos at the same time
            env.createSession(bytes, options).also(opened::add)
        }
    }

    override fun close() = opened.forEach { it.close() }

    private companion object {
        const val SIDE = 224
        const val LENGTH = 64
    }
}

/** Cuts words into the pieces the model knows, choosing the most likely cut (a SentencePiece unigram model). */
class Tokenizer(private val pieces: Map<String, Pair<Int, Double>>) {
    private val longest = pieces.keys.maxOf { it.length }
    private val worst = pieces.values.minOf { it.second } - 10

    fun ids(text: String, length: Int): LongArray {
        val clean = text.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}_\\s]"), "").trim().replace(Regex("\\s+"), " ")
        val found = (cut("▁" + clean.replace(' ', '▁')).take(length - 1) + END).map { it.toLong() }
        return LongArray(length) { found.getOrElse(it) { END.toLong() } }
    }

    private fun cut(text: String): List<Int> {
        val score = DoubleArray(text.length + 1) { if (it == 0) 0.0 else Double.NEGATIVE_INFINITY }
        val from = IntArray(text.length + 1)
        val id = IntArray(text.length + 1)
        for (start in text.indices) {
            for (end in start + 1..minOf(text.length, start + longest)) {
                val piece = pieces[text.substring(start, end)] ?: if (end == start + 1) UNKNOWN to worst else continue
                if (score[start] + piece.second > score[end]) {
                    score[end] = score[start] + piece.second
                    from[end] = start
                    id[end] = piece.first
                }
            }
        }
        val cut = generateSequence(text.length) { from[it] }.takeWhile { it > 0 }.map { id[it] }.toList().asReversed()
        return cut.filterIndexed { i, piece -> piece != UNKNOWN || i == 0 || cut[i - 1] != UNKNOWN }
    }

    companion object {
        private const val END = 1
        private const val UNKNOWN = 2

        fun fromJson(text: String): Tokenizer {
            val vocab = Json.parseToJsonElement(text).jsonObject.getValue("model").jsonObject.getValue("vocab").jsonArray
            val pieces = HashMap<String, Pair<Int, Double>>(vocab.size * 2)
            vocab.forEachIndexed { id, entry ->
                // The first ones are marks such as <pad>, not text.
                if (id > UNKNOWN) pieces[entry.jsonArray[0].jsonPrimitive.content] = id to entry.jsonArray[1].jsonPrimitive.double
            }
            return Tokenizer(pieces)
        }
    }
}
