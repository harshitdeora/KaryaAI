package app.karyaai.phone

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import app.karyaai.net.KaryaApi
import app.karyaai.net.PhotoNote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Photo(val id: Long, val takenAt: Long) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
}

data class PhotoSearch(val query: String = "", val done: Int = 0, val total: Int = 0, val results: List<Photo> = emptyList(), val searching: Boolean = false)

/**
 * Finds photos in the camera folder from a description. Each photo is described once by
 * the server, from a small copy; the descriptions stay on this phone.
 */
class PhotoFinder(private val context: Context, private val api: KaryaApi) {
    private val _state = MutableStateFlow(PhotoSearch())
    val state: StateFlow<PhotoSearch> = _state
    private val file = File(context.filesDir, "photo_notes.json")
    private val day = SimpleDateFormat("EEE d MMM yyyy", Locale.ENGLISH)

    val allowed: Boolean
        get() = permissions.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    suspend fun latest(): Photo? = cameraPhotos(1).firstOrNull()

    suspend fun find(query: String): List<Photo> {
        _state.value = PhotoSearch(query, searching = true)
        try {
            val photos = cameraPhotos(MAX_PHOTOS)
            val notes = describeNew(photos)
            val known = photos.filter { it.id.toString() in notes }
            val ids = if (known.isEmpty()) emptyList() else api.search(
                query, day.format(Date()),
                known.map { PhotoNote(it.id.toString(), notes.getValue(it.id.toString()), day.format(Date(it.takenAt))) },
            )
            val results = ids.mapNotNull { id -> known.firstOrNull { it.id.toString() == id } }
            _state.value = _state.value.copy(results = results)
            return results
        } finally {
            _state.value = _state.value.copy(searching = false)
        }
    }

    fun forget() {
        file.delete()
        _state.value = PhotoSearch()
    }

    private suspend fun describeNew(photos: List<Photo>): Map<String, String> = coroutineScope {
        val notes = load().filterKeys { id -> photos.any { it.id.toString() == id } }.toMutableMap()
        val missing = photos.filter { it.id.toString() !in notes }
        _state.value = _state.value.copy(done = 0, total = missing.size)
        var lastError: IOException? = null
        // Two requests at a time: quick enough, and well inside the rate limit.
        for (pair in missing.chunked(BATCH).chunked(2)) {
            val answers = pair.map { batch ->
                async {
                    val small = batch.mapNotNull { p -> thumbnail(p)?.let { p to it } }
                    try {
                        if (small.isEmpty()) emptyList() else small.map { it.first }.zip(api.describe(small.map { it.second }))
                    } catch (e: IOException) {
                        lastError = e
                        emptyList()
                    }
                }
            }.awaitAll()
            for ((photo, caption) in answers.flatten()) notes[photo.id.toString()] = caption
            save(notes)
            _state.value = _state.value.let { it.copy(done = minOf(it.done + pair.sumOf { b -> b.size }, it.total)) }
        }
        if (notes.isEmpty()) lastError?.let { throw it }
        notes
    }

    private suspend fun cameraPhotos(limit: Int): List<Photo> = withContext(Dispatchers.IO) {
        val columns = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED)
        val found = mutableListOf<Photo>()
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns,
            "${MediaStore.Images.Media.BUCKET_DISPLAY_NAME} = ?", arrayOf("Camera"),
            "${MediaStore.Images.Media.DATE_ADDED} DESC",
        )?.use { c ->
            while (c.moveToNext() && found.size < limit) {
                val taken = c.getLong(1).takeIf { it > 0 } ?: (c.getLong(2) * 1000)
                found += Photo(c.getLong(0), taken)
            }
        }
        found
    }

    private suspend fun thumbnail(photo: Photo): ByteArray? = withContext(Dispatchers.IO) {
        try {
            val bitmap = if (Build.VERSION.SDK_INT >= 29) {
                context.contentResolver.loadThumbnail(photo.uri, Size(512, 512), null)
            } else {
                @Suppress("DEPRECATION")
                MediaStore.Images.Thumbnails.getThumbnail(context.contentResolver, photo.id, MediaStore.Images.Thumbnails.MINI_KIND, null)
            } ?: return@withContext null
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 75, it) }.toByteArray()
        } catch (e: IOException) { // deleted, or not really an image
            null
        }
    }

    private suspend fun load(): Map<String, String> = withContext(Dispatchers.IO) {
        try {
            if (file.exists()) Json.decodeFromString<Map<String, String>>(file.readText()) else emptyMap()
        } catch (e: Exception) {
            emptyMap() // a damaged file only means describing the photos again
        }
    }

    private suspend fun save(notes: Map<String, String>) = withContext(Dispatchers.IO) { file.writeText(Json.encodeToString(notes)) }

    companion object {
        const val MAX_PHOTOS = 120
        private const val BATCH = 8

        val permissions: Array<String> = when {
            Build.VERSION.SDK_INT >= 34 ->
                arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }
}
