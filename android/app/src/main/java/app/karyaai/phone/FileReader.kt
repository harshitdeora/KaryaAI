package app.karyaai.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** As many characters as the server reads. */
const val MOST_WORDS = 12_000

/**
 * A picture or a file that goes with the next message. [name] is empty for a picture. [preview] is a small copy to show in the chat.
 * [cut]: it is long, and only its first part was read.
 */
data class Added(val name: String, val preview: File? = null, val words: String = "", val step: Step = Step.Reading, val cut: Boolean = false) {
    enum class Step { Reading, Read, NoWords, Failed }
}

/** Reads the words off a picture or a file, on this phone. Only the words ever go to the server, and only once the user asks something. */
class FileReader(private val context: Context, private val previews: File) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _added = MutableStateFlow<Added?>(null)
    val added: StateFlow<Added?> = _added
    private var job: Job? = null

    /** [done] is called when the original is no longer needed. */
    fun add(uri: Uri, done: () -> Unit = {}) {
        drop()
        job = scope.launch {
            try {
                val type = context.contentResolver.getType(uri).orEmpty()
                _added.value = Added(if (type.startsWith("image/")) "" else nameOf(uri))
                val read = withContext(Dispatchers.IO) { read(uri, type) }
                _added.update { it?.copy(words = read.words.take(MOST_WORDS), cut = read.cut || read.words.length > MOST_WORDS, step = if (read.words.isBlank()) Added.Step.NoWords else Added.Step.Read) }
            } catch (e: IOException) {
                failed()
            } catch (e: SecurityException) { // locked with a password, or no longer ours to read
                failed()
            } catch (e: IllegalStateException) {
                failed()
            } catch (e: IllegalArgumentException) {
                failed()
            } finally {
                done()
            }
        }
    }

    private fun failed() = _added.update { (it ?: Added("")).copy(step = Added.Step.Failed) }

    /** The user took it out again. */
    fun drop() {
        job?.cancel()
        _added.value?.preview?.delete()
        _added.value = null
    }

    /** It goes with a message now, and belongs to the chat. Null if there is none. */
    suspend fun take(): Added? = _added.first { it?.step != Added.Step.Reading }.also { _added.value = null }

    /** The message did not get through, so keep it for the next try. */
    fun putBack(file: Added) {
        if (_added.value == null) _added.value = file.copy(preview = null)
    }

    private class Words(val words: String, val cut: Boolean = false)

    private suspend fun read(uri: Uri, type: String): Words = when {
        type.startsWith("image/") -> {
            show(picture(uri))
            Words(wordsIn(InputImage.fromFilePath(context, uri)))
        }
        type == "application/pdf" -> pdf(uri)
        type == DOCX -> open(uri) { zip -> docxWords(zip) }
        type.startsWith("text/") || type == "application/json" -> open(uri) { Words(it.bufferedReader().readAtMost(MOST_WORDS + 1)) }
        else -> throw IOException("cannot read $type")
    }

    private fun <T> open(uri: Uri, use: (java.io.InputStream) -> T): T = (context.contentResolver.openInputStream(uri) ?: throw IOException("gone")).use(use)

    private fun show(picture: Bitmap) {
        val file = File(previews.apply { mkdirs() }, "${UUID.randomUUID()}.jpg")
        val scale = PREVIEW.toFloat() / maxOf(picture.width, picture.height)
        val small = if (scale < 1) Bitmap.createScaledBitmap(picture, (picture.width * scale).toInt().coerceAtLeast(1), (picture.height * scale).toInt().coerceAtLeast(1), true) else picture
        file.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        // It may have been taken out meanwhile.
        if (_added.value == null) file.delete() else _added.update { it?.copy(preview = file) }
    }

    private fun picture(uri: Uri): Bitmap = if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize((maxOf(info.size.width, info.size.height) / PREVIEW).coerceAtLeast(1))
        }
    } else {
        open(uri) { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 4 }) } ?: throw IOException("not a picture")
    }

    private suspend fun pdf(uri: Uri): Words {
        // It has to be a real file, and some apps only hand over a stream.
        val copy = File.createTempFile("added", ".pdf", context.cacheDir)
        try {
            open(uri) { from -> copy.outputStream().use { from.copyTo(it) } }
            PdfRenderer(ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
                val words = StringBuilder()
                val pages = minOf(pdf.pageCount, MOST_PAGES)
                for (i in 0 until pages) {
                    coroutineContext.ensureActive()
                    pdf.openPage(i).use { page ->
                        val scale = PAGE_WIDTH.toFloat() / page.width
                        val sheet = Bitmap.createBitmap(PAGE_WIDTH, (page.height * scale).toInt().coerceIn(1, PAGE_WIDTH * 3), Bitmap.Config.ARGB_8888)
                        sheet.eraseColor(Color.WHITE)
                        page.render(sheet, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        if (i == 0) show(sheet)
                        // The text inside the file is only better for scripts that cannot be read off the picture. Old Hindi fonts store nonsense there.
                        val inside = if (Build.VERSION.SDK_INT >= 35) page.textContents.joinToString("\n") { it.text } else ""
                        words.append(if (inside.any(::otherScript)) inside else wordsIn(InputImage.fromBitmap(sheet, 0))).append("\n\n")
                    }
                    if (words.length > MOST_WORDS) return Words(words.toString().trim(), cut = true)
                }
                return Words(words.toString().trim(), cut = pdf.pageCount > pages)
            }
        } finally {
            copy.delete()
        }
    }

    private fun docxWords(from: java.io.InputStream): Words {
        ZipInputStream(from).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: throw IOException("no text in it")
                if (entry.name == "word/document.xml") return Words(plainText(zip.bufferedReader().readAtMost(2_000_000)))
            }
        }
    }

    private fun nameOf(uri: Uri): String {
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        return name?.ifBlank { null } ?: uri.lastPathSegment ?: "file"
    }

    private companion object {
        const val PREVIEW = 1000
        const val PAGE_WIDTH = 1500
        const val MOST_PAGES = 10
        const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    }
}

/** What the file picker may offer. */
val FILE_TYPES = arrayOf("application/pdf", "image/*", "text/*", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")

/** A letter of an Indian script other than Devanagari, which cannot be read off a picture yet. */
internal fun otherScript(c: Char) = c in '\u0980'..'\u0D7F'

/** The words of a Word document, one paragraph per line. */
internal fun plainText(xml: String): String = xml.replace(Regex("</w:p>|<w:br/>"), "\n").replace(Regex("<w:tab/>"), "\t").replace(Regex("<[^>]*>"), "")
    .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&").trim()

private fun java.io.Reader.readAtMost(most: Int): String {
    val all = StringBuilder()
    val part = CharArray(8192)
    while (all.length < most) {
        val n = read(part, 0, minOf(part.size, most - all.length))
        if (n < 0) break
        all.append(part, 0, n)
    }
    return all.toString()
}

/** The printed words in a picture, in Latin letters and Devanagari. The picture stays on this phone. */
suspend fun wordsIn(image: InputImage): String {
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
